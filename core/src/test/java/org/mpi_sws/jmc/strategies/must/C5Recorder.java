package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.mp.DeclaredState;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Stands between {@link RunControl} and the real engine, and builds the execution of each iteration from the events that
 * go in and the answers that come out, so without the engine's graph. It tests at each callback what DESIGN-A.md asks
 * for:
 *
 * <ul>
 *   <li>4.1: a free event is processed only when every process is held or ended and every guide is used up; then the
 *       least process whose request is enabled now is chosen; its first answer is the least source, ⊥, index 0; an
 *       iteration ends only when none is enabled; no event is added to the graph by {@code updateEvent};
 *   <li>4.8 (4), (10): the delivered object is the one raised in this iteration; the text of an event is not used;
 *   <li>4.8 (7): no callback but {@code teardown} after a latch;
 *   <li>4.8 (11): the engine does not advance the epoch;
 *   <li>O6.2: a queued item does not change; O6.5: an item in progress in every iteration;
 *   <li>O11: at each boundary the graph is an execution of the program (if the set of executions is given), equals what
 *       the processes were answered, and has no receive without an answer; 2.2, O7.1: the declarations in it are those
 *       made;
 *   <li>commit 6, if the statuses of the executions are given ({@link C6Oracle}): a cut process is never chosen, and the
 *       iteration ends when no other one can go on; no {@code Block} event in a cut iteration (4.3); the budget is
 *       tested before a free event and only then (4.8 (13)).
 * </ul>
 */
final class C5Recorder implements CutoffEngine {

    /** What a test changes or observes. */
    interface Hook {
        default void beforeInit(C5Recorder r, int iteration) {}

        /** After the recorder has looked at the worklist, before the engine takes an item. */
        default void beforePop(C5Recorder r) {}

        default void afterInit(C5Recorder r, int iteration) {}

        /** Before the engine is asked for the next step; {@code settled}: all are held or ended, all guides used up. */
        default void beforeNext(C5Recorder r, boolean settled) {}

        default void afterReset(C5Recorder r, int iteration) {}

        default void beforeConfirm(C5Recorder r, long process) {}

        default boolean confirm(C5Recorder r, BooleanSupplier real) {
            return real.getAsBoolean();
        }
    }

    static final Hook NO_HOOK = new Hook() {};

    /** An answered event; for a receive with a source, the process and the event it read. */
    private record Ev(String text, int src, int srcEvent) {}

    private static final Object NONE = new Object();

    private static final class Proc {
        Thread thread;
        boolean resumed;
        boolean held;
        boolean ended;
        final List<Ev> events = new ArrayList<>();
        final List<C5Oracle.Msg> sends = new ArrayList<>();
        /** The open request: S, R blocking, T non-blocking, N, or ~ for a failed assume. */
        char request;
        Predicate<MpMessage> guard;
        CommunicationModel model;
        int options;
        Object declared = NONE;
        /** Per complete segment its last declaration. */
        final List<Object> segments = new ArrayList<>();
    }

    /** An event whose text must not be used. */
    private static final class Hostile extends JmcRuntimeEvent {
        Hostile(JmcRuntimeEvent e) {
            super(e.getType(), e.getTaskId(), e.getParams());
        }

        @Override
        public String toString() {
            C5Probe.bad("the-text-of-an-event-was-used");
            return "";
        }
    }

    final RunControl control;
    final CutoffEngine real;
    private final Hook hook;
    /** All executions of the program, or null. */
    private final Set<String> reachable;
    /** For an execution the status of each process as in {@link C6Oracle}, or null: then no process is ever cut. */
    private final UnaryOperator<String> statuses;
    /** The largest number of events allowed. */
    private final long budget;

    private final TreeMap<Long, Proc> procs = new TreeMap<>();
    /** The queued items with their fingerprints. */
    private final Map<Object, String> queued = new IdentityHashMap<>();
    /** Each item seen: the graph that it stands for, made from its parts here and not by the engine. */
    private final Map<Object, String> meaning = new IdentityHashMap<>();
    /** Of all items: kind and graph, in the order in which they were pushed, or dropped. */
    final List<String> pushed = new ArrayList<>();
    final List<String> dropped = new ArrayList<>();
    /** For each item dropped the axiom that its graph violates. */
    final List<String> dropReasons = new ArrayList<>();
    /** The tasks whose START reached the engine. */
    final Set<Long> started = ConcurrentHashMap.newKeySet();
    /** The engine has declared exhaustion. */
    volatile boolean exhausted;
    /** An exception that left the engine, and whether it was thrown inside an evaluation. */
    volatile Throwable thrown;
    volatile boolean thrownInEvaluation;
    /** The callback that latched the verdict, if it was one of the scheduler or check thread. */
    volatile String latchedIn;
    volatile boolean thrownByValidate;
    private String end;

    /**
     * What an evaluation in the callback that runs must still find: taken at the entry of the callback, before the
     * engine does anything. {@code leaf} is the watched part of the value that the evaluation is about.
     */
    private record Entry(String what, String kind, Object leaf, long task, int size, int stamp, Object request,
                         List<Object> queue, Object running) {}

    private volatile Entry entry;

    /** The executions of the iterations that were counted. */
    final List<String> executions = new ArrayList<>();
    volatile int iterations;
    volatile int confirms;
    /** Of the last failure: the process, its own events, the prefix of its last event. */
    volatile long failing;
    volatile String failurePrefix;
    /** At the last failure: how many events each ended process had, and the segments of each process, in words. */
    volatile Map<Long, Integer> endedAtFailure = Map.of();
    volatile Map<Long, List<String>> segmentsAtFailure = Map.of();
    volatile boolean othersInGuide;
    volatile boolean readsFromPausedSender;
    /** {@link #state()} at the tear-down. */
    volatile String stateAtTeardown;

    C5Recorder(RunControl control, CutoffEngine real, Hook hook, Set<String> reachable) {
        this(control, real, hook, reachable, null, Long.MAX_VALUE);
    }

    C5Recorder(RunControl control, CutoffEngine real, Hook hook, Set<String> reachable,
               UnaryOperator<String> statuses, long budget) {
        this.statuses = statuses;
        this.budget = budget;
        this.control = control;
        this.real = real;
        this.hook = hook;
        this.reachable = reachable;
    }

    // ---------------------------------------------------------------- callbacks

    private void enter(String phase) {
        C5Probe.phase = phase;
        entry = null;
        Verdict v = control.verdict();
        // The caller of the run latches TIME at any moment, so also after RunControl's test.
        if (v != null && v.reason() != Verdict.Reason.TIME) {
            C5Probe.bad("engine-called-after-the-latch:" + phase);
        }
    }

    private void noteLatch(String callback) {
        if (latchedIn == null && control.latched()) {
            latchedIn = callback;
        }
    }

    private Entry entryOf(String what, String kind, Object value, long task) {
        Object leaf = C5Program.leaf(value);
        return leaf == null ? null : new Entry(what, kind, leaf, task, size(), graph().nextStamp(),
                C5Adapter.requests(real).get(task), queue(), C5Adapter.running(real).get(task));
    }

    /** 4.8 (9), helper 2: the key of the message of the free send that is selected now. */
    private Entry sendEntry(long selected) {
        Proc p = procs.get(selected);
        return p == null || p.request != 'S' ? null
                : entryOf("send-key", "hashCode", p.sends.get(p.sends.size() - 1).value, selected);
    }

    /** 4.8 (9), helper 3: the key of a declared state, or the comparison of the declaration of an ended segment. */
    private Entry declarationEntry(JmcRuntimeEvent e) {
        Proc p = procs.get(e.getTaskId());
        if (p == null) {
            return null;
        }
        return switch (e.getType()) {
            case MP_CHECKPOINT_EVENT -> entryOf("declaration-key", "hashCode", p.declared, e.getTaskId());
            case MP_SEND_EVENT, MP_RECV_REQUEST_EVENT, ND_EVENT, FINISH_EVENT -> entryOf("declaration-comparison",
                    "equals", p.segments.get(p.segments.size() - 1), e.getTaskId());
            default -> null;
        };
    }

    /**
     * 4.8 (9): compute and compare first, then test the latch, then consume and install. Called when program code
     * begins, and compares the present state with that at the entry of the callback, so that a change made before the
     * evaluation is seen, whether the evaluation then succeeds or not. A change after it and before the test of the
     * latch is seen by {@link #state()} at the tear-down.
     *
     * @return which evaluation this is, or {@code null} if it is none with an order
     */
    String atEvaluation(String kind, Object self, Object other) {
        Entry e = entry;
        if (e == null || !kind.equals(e.kind()) || self != e.leaf() && other != e.leaf()) {
            return null;
        }
        entry = null; // Only the first one: afterwards the engine may consume.
        if (e.what().equals("send-key")) {
            if (size() != e.size() || graph().nextStamp() != e.stamp()) {
                C5Probe.bad("the-send-was-appended-before-its-key-was-computed");
            }
            if (e.request() == null || C5Adapter.requests(real).get(e.task()) != e.request()) {
                C5Probe.bad("the-request-was-removed-before-the-key-of-its-message-was-computed");
            }
            // By identity: equals of an item could reach the program.
            List<Object> now = queue();
            boolean same = now.size() == e.queue().size();
            for (int i = 0; same && i < now.size(); i++) {
                same = now.get(i) == e.queue().get(i);
            }
            if (!same) {
                C5Probe.bad("the-worklist-was-changed-before-the-key-of-a-message-was-computed");
            }
        } else if (C5Adapter.running(real).get(e.task()) != e.running()) {
            C5Probe.bad("the-current-declaration-was-changed-before-the-" + e.what());
        } else if (e.what().equals("declaration-comparison") && e.running() == null) {
            C5Probe.bad("no-current-declaration-at-its-comparison");
        }
        return e.what();
    }

    private void leave() {
        entry = null;
        C5Probe.phase = "none";
        if (!control.latched()) {
            checkQueue(procs.size());
        }
    }

    @Override
    public void initIteration(int n, JmcModelCheckerReport report) {
        enter("init");
        int processes = procs.size();
        procs.clear();
        end = null;
        hook.beforeInit(this, n);
        checkQueue(processes);
        List<Object> before = queue();
        Map<Object, String> prints = new IdentityHashMap<>(queued);
        hook.beforePop(this);
        try {
            try {
                real.initIteration(n, report);
            } finally {
                noteLatch("init");
            }
        } catch (HaltCheckerException e) {
            if (e.isOkay() && !control.latched()) {
                exhausted = true;
                if (!queue().isEmpty()) {
                    C5Probe.bad("exhausted-with-queued-items");
                }
                checkDrops(before, prints);
            }
            throw e;
        }
        if (!control.latched()) {
            checkPop(before, prints, processes);
        }
        leave();
        iterations++;
        if (control.latched()) {
            return;
        }
        if (C5Adapter.itemInProgress(control) == null) {
            C5Probe.bad("iteration-without-an-item");
        }
        checkGraph("popped");
        hook.afterInit(this, n);
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event) {
        enter("event:" + event.getType());
        track(event);
        int before = size();
        entry = declarationEntry(event);
        real.updateEvent(new Hostile(event));
        leave();
        if (!control.latched() && size() != before) {
            C5Probe.bad("graph-changed-in-size-at-the-event-" + event.getType());
        }
    }

    @Override
    public SchedulingChoice<?> nextTask() {
        enter("next");
        boolean settled = settled();
        long expected = settled ? leastEnabled() : -1;
        int before = size();
        hook.beforeNext(this, settled);
        entry = sendEntry(expected);
        SchedulingChoice<?> c;
        try {
            try {
                c = real.nextTask();
            } finally {
                noteLatch("next");
            }
        } catch (RuntimeException | Error e) {
            thrown = e;
            thrownInEvaluation = Arrays.stream(e.getStackTrace()).anyMatch(f ->
                    f.getClassName().equals(RunControl.class.getName())
                            && (f.getMethodName().equals("evaluate") || f.getMethodName().equals("holds")));
            thrownByValidate = Arrays.stream(e.getStackTrace()).anyMatch(f ->
                    f.getClassName().equals(PrefixKey.class.getName()) && f.getMethodName().equals("validate"));
            throw e;
        }
        leave();
        checkBudget(settled, expected, before);
        if (control.latched() || c == null) {
            return c;
        }
        if (c.isBlockTask()) {
            if (!settled) {
                C5Probe.bad("ended-before-settled");
            } else if (expected != 0) {
                C5Probe.bad("ended-although-process-" + expected + "-can-go-on");
            }
            end = terminal();
            checkGraph("end");
            checkBlocks();
            checkDeclarations();
            return c;
        }
        long id = c.getTaskId() == null ? -1 : c.getTaskId();
        Proc p = procs.get(id);
        if (p == null || p.ended || p.resumed && !p.held || p.request == '~' && p.held) {
            C5Probe.bad("chosen-although-it-cannot-go-on:" + id);
            return c;
        }
        if (!p.resumed) {
            p.resumed = true;
            if (c.getValue() != null || size() != before) {
                C5Probe.bad("answer-or-event-at-the-start-of-" + id);
            }
            return c;
        }
        if (settled && id != expected) {
            C5Probe.bad("selected-" + id + "-instead-of-" + expected);
        }
        if (size() != before + (settled ? 1 : 0)) {
            C5Probe.bad(settled ? "no-event-for-a-free-request" : "a-free-event-before-settled");
        }
        answer(id, p, c.getValue(), settled);
        checkGraph("answer");
        checkProduced(settled);
        return c;
    }

    @Override
    public boolean confirmFailure(long process) {
        enter("hook");
        Proc p = procs.get(process);
        confirms++;
        failing = process;
        if (p == null || p.thread != Thread.currentThread() || p.held || p.ended) {
            C5Probe.bad("confirmFailure-not-for-the-running-process-on-its-thread");
        } else {
            failurePrefix = prefix((int) process - 2, p);
            Map<Long, Integer> ended = new TreeMap<>();
            Map<Long, List<String>> segments = new TreeMap<>();
            procs.forEach((id, q) -> {
                if (q.ended) {
                    ended.put(id, q.events.size());
                }
                segments.put(id, q.segments.stream().map(d -> d == NONE ? "none" : "declared").toList());
            });
            endedAtFailure = ended;
            segmentsAtFailure = segments;
            othersInGuide = procs.entrySet().stream()
                    .anyMatch(e -> e.getKey() != process && e.getValue().events.size() < inGraph(e.getKey()));
        }
        hook.beforeConfirm(this, process);
        C5Probe.inHook = true;
        try {
            return hook.confirm(this, () -> real.confirmFailure(process));
        } finally {
            C5Probe.inHook = false;
            C5Probe.phase = "none";
        }
    }

    @Override
    public void resetIteration(int n) {
        enter("reset");
        long epoch = C5Adapter.epoch();
        real.resetIteration(n);
        if (C5Adapter.epoch() != epoch) {
            C5Probe.bad("the-engine-advanced-the-epoch");
        }
        leave();
        if (!control.latched() && end != null) {
            executions.add(end);
        }
        hook.afterReset(this, n);
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        C5Probe.phase = "teardown";
        stateAtTeardown = state();
        real.teardown(report);
        C5Probe.phase = "none";
    }

    // ---------------------------------------------------------------- the execution, from outside

    private void track(JmcRuntimeEvent e) {
        JmcRuntimeEvent.Type type = e.getType();
        if (type == JmcRuntimeEvent.Type.TASK_CREATED_EVENT) {
            procs.put(e.getParam("createdTask"), new Proc());
            return;
        }
        if (type == JmcRuntimeEvent.Type.START_EVENT) {
            started.add(e.getTaskId());
        }
        Proc p = procs.get(e.getTaskId());
        if (p == null) {
            return; // main
        }
        switch (type) {
            case START_EVENT -> p.thread = Thread.currentThread();
            case FINISH_EVENT -> {
                endSegment(p);
                p.ended = true;
            }
            case MP_CHECKPOINT_EVENT -> p.declared = ((DeclaredState) e.getParam("state")).state();
            case MP_SEND_EVENT -> {
                Tid dst = e.getParam("dst");
                C5Oracle.Msg m = new C5Oracle.Msg((int) dst.raw() - 2, e.getParam("value"), p.events.size());
                m.in = false;
                p.sends.add(m);
                request(p, 'S');
            }
            case MP_RECV_REQUEST_EVENT -> {
                Object assume = e.getParam("assume");
                boolean blocking = Boolean.TRUE.equals(e.getParam("blocking"));
                p.guard = e.getParam("guard");
                p.model = e.getParam("model");
                request(p, Boolean.TRUE.equals(assume) ? '~' : blocking ? 'R' : 'T');
            }
            case ND_EVENT -> {
                p.options = e.<Integer>getParam("optionCount");
                request(p, 'N');
            }
            default -> C5Probe.bad("unexpected-event-" + type);
        }
    }

    private static void request(Proc p, char kind) {
        endSegment(p);
        p.request = kind;
        p.held = true;
    }

    private static void endSegment(Proc p) {
        p.segments.add(p.declared);
        p.declared = NONE;
    }

    /** Every process stands at a request or has ended, and has got the answer of each of its events in the graph. */
    private boolean settled() {
        return procs.entrySet().stream().allMatch(e -> e.getValue().resumed
                && (e.getValue().held || e.getValue().ended) && e.getValue().events.size() == inGraph(e.getKey()));
    }

    private List<int[]> sources(long id, Proc p) {
        List<List<C5Oracle.Msg>> sends = new ArrayList<>();
        procs.values().forEach(q -> sends.add(q.sends));
        return C5Probe.quietly(() -> C5Oracle.sources(sends, (int) id - 2, p.guard, p.model));
    }

    /** The least process whose request is enabled at a settled state; 0 for none. */
    private long leastEnabled() {
        String status = cuts();
        for (Map.Entry<Long, Proc> e : procs.entrySet()) {
            Proc p = e.getValue();
            if (p.held && !isCut(status, e.getKey()) && p.request != '~'
                    && (p.request != 'R' || !sources(e.getKey(), p).isEmpty())) {
                return e.getKey();
            }
        }
        return 0;
    }

    /** The statuses of the present execution, or null. */
    private String cuts() {
        return statuses == null ? null : statuses.apply(eventsText());
    }

    private static boolean isCut(String status, long id) {
        return status != null && status.charAt((int) id - 2) == '#';
    }

    /** 4.8 (13): with the largest number of events the run ends iff a process that is not cut could add another one. */
    private void checkBudget(boolean settled, long expected, int before) {
        boolean ended = control.latched() && C6Adapter.isBudget(control.verdict());
        boolean due = settled && before >= budget && expected > 0;
        if (due && !control.latched()) {
            C5Probe.bad("the-budget-was-not-tested");
        } else if (ended && !due) {
            C5Probe.bad("the-budget-ended-the-run-with-" + before + "-events-" + (settled ? "settled" : "not-settled")
                    + "-and-next-" + expected);
        }
        if (ended && size() != before) {
            C5Probe.bad("an-event-was-added-over-the-budget");
        }
    }

    /** 4.3: no {@code Block} event if a process is cut; else, if there are any, one for each stuck process. */
    private void checkBlocks() {
        String status = cuts();
        if (statuses != null && status == null) {
            C5Probe.bad("the-end-is-no-execution-of-the-oracle:" + eventsText());
        }
        boolean cut = status != null && status.indexOf('#') >= 0;
        List<Long> blocked = procs.keySet().stream().filter(id -> graph().task(id).stream()
                .anyMatch(n -> n.label instanceof MpLabel.Block)).toList();
        List<Long> held = procs.entrySet().stream().filter(e -> e.getValue().held).map(Map.Entry::getKey).toList();
        if (cut ? !blocked.isEmpty() : !blocked.isEmpty() && !blocked.equals(held)) {
            C5Probe.bad("Block-events-of-" + blocked + "-at-the-end-" + end);
        }
    }

    private void answer(long id, Proc p, Object value, boolean free) {
        Ev ev;
        switch (p.request) {
            case 'S' -> {
                C5Oracle.Msg m = p.sends.get(p.sends.size() - 1);
                if (value != null) {
                    C5Probe.bad("a-send-got-an-answer");
                }
                m.in = true;
                ev = new Ev(C5Program.sendText(m.dst, m.value), -1, -1);
            }
            case 'N' -> {
                int chosen = value instanceof PrimitiveValue v ? v.asInteger() : -1;
                if (chosen < 0 || chosen >= p.options || free && chosen != 0) {
                    C5Probe.bad("choice-" + chosen + "-of-" + p.options + (free ? "-first" : ""));
                }
                ev = new Ev(C5Program.choiceText(p.options, chosen), -1, -1);
            }
            default -> ev = read(id, p, value, free);
        }
        p.events.add(ev);
        p.held = false;
        p.request = 0;
    }

    private Ev read(long id, Proc p, Object value, boolean free) {
        boolean blocking = p.request == 'R';
        if (!(value instanceof MpDeliveryValue d)) {
            C5Probe.bad("a-receive-got-no-delivery");
            return new Ev("?", -1, -1);
        }
        if (d.isBottom()) {
            if (blocking) {
                C5Probe.bad("a-blocking-receive-read-nothing");
            }
            return new Ev(C5Program.BOTTOM_TEXT, -1, -1);
        }
        int src = (int) d.src().raw() - 2;
        int index = (int) d.sendIndex();
        if (free) {
            List<int[]> options = blocking ? sources(id, p) : List.of();
            if (options.isEmpty() || options.get(0)[0] != src || options.get(0)[1] != index) {
                C5Probe.bad("first-source-of-" + id + "-is-" + src + "#" + index);
            }
        }
        Proc q = procs.get(d.src().raw());
        if (q == null || index >= q.sends.size()) {
            C5Probe.bad("read-from-a-send-not-raised-in-this-iteration");
            return new Ev("?", -1, -1);
        }
        C5Oracle.Msg m = q.sends.get(index);
        if (m.value != d.value()) {
            C5Probe.bad("the-delivered-object-is-not-the-one-sent");
        }
        if (m.read || m.dst != id - 2 || !C5Probe.quietly(() -> p.guard.test(m.value))) {
            C5Probe.bad("read-twice-or-of-another-process-or-against-the-guard");
        }
        m.read = true;
        return new Ev(C5Program.readText(blocking, src, index), src, m.event);
    }

    private String eventsText() {
        List<List<String>> all = new ArrayList<>();
        procs.values().forEach(p -> all.add(p.events.stream().map(Ev::text).toList()));
        return C5Program.join(all);
    }

    private String terminal() {
        String cuts = cuts();
        StringBuilder status = new StringBuilder();
        procs.forEach((id, p) -> status.append(p.ended ? '.' : !p.held ? 'x' : isCut(cuts, id) ? '#'
                : p.request == '~' ? '~' : p.request == 'R' ? '?' : 'x'));
        return eventsText() + " " + status;
    }

    /** The events of the failing process and what is porf-before them; {@code null} if one was not raised. */
    private String prefix(int process, Proc p) {
        List<Proc> all = new ArrayList<>(procs.values());
        int[] need = new int[all.size()];
        extend(all, need, process, p.events.size());
        List<List<String>> texts = new ArrayList<>();
        for (int q = 0; q < need.length; q++) {
            List<String> l = new ArrayList<>();
            for (int i = 0; i < need[q]; i++) {
                l.add(eventAt(all.get(q), i));
            }
            texts.add(l);
        }
        if (!p.events.isEmpty() && p.events.get(p.events.size() - 1).src() >= 0) {
            Ev last = p.events.get(p.events.size() - 1);
            readsFromPausedSender = all.get(last.src()).events.size() == last.srcEvent();
        }
        return C5Program.join(texts);
    }

    /** An answered event, or the send at which the process still waits. */
    private static String eventAt(Proc q, int i) {
        if (i < q.events.size()) {
            return q.events.get(i).text();
        }
        C5Oracle.Msg m = q.sends.isEmpty() ? null : q.sends.get(q.sends.size() - 1);
        if (i > q.events.size() || !q.held || q.request != 'S' || m == null) {
            C5Probe.bad("the-prefix-of-the-failure-was-not-raised");
            return "?";
        }
        return C5Program.sendText(m.dst, m.value);
    }

    private static void extend(List<Proc> all, int[] need, int q, int count) {
        int from = need[q];
        if (count <= from) {
            return;
        }
        need[q] = count;
        for (int i = from; i < Math.min(count, all.get(q).events.size()); i++) {
            Ev e = all.get(q).events.get(i);
            if (e.src() >= 0) {
                extend(all, need, e.src(), e.srcEvent() + 1);
            }
        }
    }

    // ---------------------------------------------------------------- the engine's data

    Graph graph() {
        return C5Adapter.graph(real);
    }

    private List<Object> queue() {
        return C5Adapter.queue(real);
    }

    /** The events of the graph, without {@code Block} nodes. */
    private int size() {
        return (int) graph().nodesByStamp().stream().filter(n -> !(n.label instanceof MpLabel.Block)).count();
    }

    private int inGraph(long id) {
        return (int) graph().task(id).stream().filter(n -> !(n.label instanceof MpLabel.Block)).count();
    }

    private void checkGraph(String where) {
        Graph g = graph();
        for (Graph.Node n : g.nodesByStamp()) {
            if (n.isRecv() && (n.rf == null) != n.bottom || n.isBlockingRecv() && n.bottom) {
                C5Probe.bad("published-graph-with-a-receive-without-a-right-answer:" + where);
                return;
            }
        }
        int processes = Math.max(procs.size(), g.tasks().isEmpty() ? 0 : (int) (g.tasks().lastKey() - 1));
        String text = C5Probe.quietly(() -> C5Program.graphText(g.toExecutionGraph(), processes));
        if (reachable != null) {
            // For the popped graph no process exists yet, and it need not name all of them.
            int all = reachable.iterator().next().split("\\|", -1).length;
            String full = text + "|".repeat(Math.max(0, all - Math.max(1, processes)));
            if (!reachable.contains(full)) {
                C5Probe.bad("the-graph-is-no-execution:" + where + ":" + full);
            }
        }
        if (where.equals("end") && !text.equals(eventsText())) {
            C5Probe.bad("the-graph-" + text + "-is-not-what-happened-" + eventsText());
        }
    }

    /** All segments are complete at the end of an iteration. */
    private void checkDeclarations() {
        Graph g = graph();
        C5Probe.quietly(() -> {
            procs.forEach((id, p) -> {
                compare(id + " initial", p.segments.get(0), g.initial(id));
                for (int i = 0; i < p.events.size(); i++) {
                    Object made = i + 1 < p.segments.size() ? p.segments.get(i + 1) : null;
                    compare(id + " after " + i, made, g.task(id).get(i).after);
                }
            });
            return null;
        });
    }

    private static void compare(String where, Object made, Declaration recorded) {
        boolean same = made == NONE ? recorded == Declaration.NONE
                : recorded != null && recorded.isDeclared() && recorded.equals(Declaration.of(ValueKey.of(made)));
        if (!same) {
            C5Probe.bad("another-declaration-recorded:" + where);
        }
    }

    /**
     * The items are popped from the front, each one is dropped or is the one in progress; none changes on the way, and
     * the live graph is what the item stands for (O6.2, O6.4, O6.5).
     */
    private void checkPop(List<Object> before, Map<Object, String> prints, int processes) {
        if (before.isEmpty()) {
            return; // the root
        }
        List<Object> after = queue();
        int taken = before.size() - after.size();
        boolean suffix = taken > 0;
        for (int i = 0; suffix && i < after.size(); i++) {
            suffix = after.get(i) == before.get(taken + i);
        }
        Object item = C5Adapter.itemInProgress(control);
        if (!suffix || item != before.get(taken - 1)) {
            C5Probe.bad("the-worklist-was-not-popped-from-the-front");
            return;
        }
        checkDrops(before.subList(0, taken - 1), prints);
        checkUnchanged(item, prints);
        String violated = violation(item);
        if (violated != null) {
            C5Probe.bad("an-inconsistent-graph-was-kept:" + meaning.get(item) + ":" + violated);
        }
        Graph g = graph();
        String live = C5Probe.quietly(() -> C5Program.graphText(g.toExecutionGraph(), processes));
        if (!live.equals(graphPart(meaning.get(item)))) {
            C5Probe.bad("popped-" + live + "-for-the-item-" + meaning.get(item));
        }
    }

    private static String graphPart(String meaning) {
        return meaning.substring(meaning.indexOf(' ') + 1);
    }

    private static String violation(Object item) {
        return C5Probe.quietly(() -> C5Axioms.violation(C5Adapter.events(item)));
    }

    /**
     * O6.4: only a graph that violates an axiom of its model may be dropped; the axiom is found by {@link C5Axioms}, not
     * by the check of the engine. That no execution of the program is dropped follows, and is tested as well.
     */
    private void checkDrops(List<Object> items, Map<Object, String> prints) {
        for (Object item : items) {
            checkUnchanged(item, prints);
            String text = meaning.get(item);
            dropped.add(text);
            String reason = violation(item);
            if (reason == null) {
                C5Probe.bad("a-consistent-graph-was-dropped:" + text);
            } else {
                dropReasons.add(reason);
            }
            if (reachable != null && reachable.contains(graphPart(text))) {
                C5Probe.bad("an-execution-was-dropped:" + text);
            }
        }
    }

    private static void checkUnchanged(Object item, Map<Object, String> prints) {
        if (!fingerprint(C5Adapter.graphOf(item)).equals(prints.get(item))) {
            C5Probe.bad("an-item-changed-until-its-pop");
        }
    }

    /**
     * The graph against the answers of this iteration. Each process has got the first of its events in the graph; at a
     * settled state all of them, so after a free event the two are equal.
     */
    private void checkProduced(boolean free) {
        Graph g = graph();
        List<List<String>> inGraph = C5Probe.quietly(() -> C5Program.graphTexts(g.toExecutionGraph(), procs.size()));
        int i = 0;
        for (Proc p : procs.values()) {
            List<String> all = inGraph.get(i++);
            List<String> got = p.events.stream().map(Ev::text).toList();
            if (got.size() > all.size() || !all.subList(0, got.size()).equals(got)
                    || free && got.size() != all.size()) {
                C5Probe.bad("the-graph-has-" + all + "-for-a-process-that-got-" + got);
            }
        }
    }

    private void checkQueue(int processes) {
        Map<Object, String> now = new IdentityHashMap<>();
        List<Object> items = queue();
        for (int i = items.size() - 1; i >= 0; i--) { // the last one pushed is the first
            Object item = items.get(i);
            if (!meaning.containsKey(item)) {
                String m = item.getClass().getSimpleName() + " "
                        + C5Probe.quietly(() -> C5Adapter.meaning(item, processes));
                meaning.put(item, m);
                pushed.add(m);
            }
            String text = fingerprint(C5Adapter.graphOf(item));
            String old = queued.get(item);
            if (old != null && !old.equals(text)) {
                C5Probe.bad("a-queued-item-was-changed");
            }
            now.put(item, text);
        }
        queued.clear();
        queued.putAll(now);
    }

    private static String id(Object o) {
        return o == null ? "-" : Integer.toHexString(System.identityHashCode(o));
    }

    /** All data of a graph, without calling a method of a message, state or guard. */
    static String fingerprint(Graph g) {
        StringBuilder b = new StringBuilder(id(g)).append(' ').append(g.nextStamp()).append(" readers ")
                .append(new TreeMap<>(C5Adapter.readers(g)));
        for (long p : g.processes()) {
            b.append(" i").append(p).append('=').append(id(g.initial(p)));
        }
        for (Graph.Node n : g.nodesByStamp()) {
            b.append("\n").append(n.key).append('@').append(n.stamp).append(' ').append(id(n.label)).append(' ')
                    .append(id(n.guard)).append(' ').append(n.rf).append(' ').append(n.bottom).append(' ')
                    .append(Arrays.toString(n.clock)).append(' ').append(n.hbIn).append(' ').append(id(n.after));
            b.append(' ').append(id(n.prefixKey)).append(' ').append(id(C5Adapter.messageKey(n)));
        }
        return b.toString();
    }

    /** What must not change once a latch was seen: the graph, the queue, the declarations of the running segments. */
    String state() {
        StringBuilder b = new StringBuilder(fingerprint(graph()));
        for (Object item : queue()) {
            b.append("\nitem ").append(id(item)).append(' ').append(fingerprint(C5Adapter.graphOf(item)));
        }
        new TreeMap<>(C5Adapter.running(real)).forEach((k, v) -> b.append("\nrunning ").append(k).append(' ')
                .append(id(v)));
        new TreeMap<>(C5Adapter.requests(real)).forEach((k, v) -> b.append("\nrequest ").append(k).append(' ')
                .append(id(v)));
        return b.toString();
    }
}
