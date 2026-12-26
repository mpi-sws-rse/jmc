package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.strategies.must.C5Program.Act;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Deque;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The executions of the truncated program P^c of a {@link C5Program} as an engine can observe them, from the definitions
 * of T0.md (1.3, 2, 12) and DESIGN-A.md (3.1, 4.3, 4.5), without any code of {@code must} and without its classes for
 * keys.
 *
 * <p><b>Refinement to T0:</b> in T0.md a failure and a failed assume are events {@code err} and {@code blk}, the last
 * ones of their threads; here they are the statuses {@code !} and {@code ~}. Without these events an execution of T0's
 * P^c is an execution here. Each one here comes from exactly one of T0 in which every process with such a status has
 * its event, unless its last event is a cutoff. Nothing reads {@code err} or {@code blk}, and nothing follows them, so
 * they are in no other [e]; and they are no cutoffs, since such an action is in the key of [e] and in no key before. So
 * the cutoffs are the same, and alpha here is that of T0 without these last actions. The two differ if a process fails,
 * or stands at a failed assume, <em>behind a cutoff</em>: T0 has no {@code err} there, but the tool sees the failure
 * ({@link Result#kinds}, {@link Result#eventKinds}). Under O-D that is impossible ({@link Result#behindCutoffs}).
 *
 * <p><b>Execution:</b> as in {@link C5Oracle}, but a process whose last event is a causal cutoff makes no step.
 * <b>[e]:</b> {@code e} and everything before it in the closure of program order and reads-from. An event object stands
 * for its [e]: executions that share [e] share the object, so its key and its test are computed once. An execution is
 * the last event of each process.
 * <b>Key of a process</b> after {@code n} events: its last declaration at a position {@code j <= n} (RAW: {@code j < n},
 * and {@code start} without events), and the answers after {@code j}. The answer of a send and of a receive that read
 * nothing are the same constant. <b>Key of [e]:</b> those of all processes, also of the ones without events, and the
 * sends of [e] that no event of [e] reads: asyn a multiset of (destination, value), p2p for each sender its sequence.
 * <b>Cutoff:</b> the key of [e] is that of [w] for an event {@code w} strictly before {@code e} in the closure, or of
 * the empty execution. If keys are equal but the actions after {@code j} differ, a declaration is wrong.
 *
 * <p><b>Status</b> of a process: {@code .} ended, {@code !} failed, {@code #} cut (it has a next request, and its last
 * event is a cutoff), {@code ~} at a failed assume, {@code ?} at a receive without a message, a blank if it can go on.
 * What a process does up to its next request belongs to its last event, so a failure there is found also after a cutoff.
 *
 * <p>The search has a {@link Bound} and gives up when it is passed. Such a result says nothing about the program.
 */
final class C6Oracle {

    /** Which declarations count: the names of {@code KeyMode}. */
    enum Mode { RAW, DECLARED }

    /**
     * @param status all executions of P^c with at most the allowed number of events, each with the status of its
     *     processes
     * @param terminals those in which nothing can go on: {@code execution status}
     * @param sizes the numbers of events of the terminals, with how often each occurs
     * @param failing as {@link C5Oracle.Result#failing}
     * @param inconsistent whether a tested event, the last one of a process that has not ended, shows a wrong
     *     declaration
     * @param exceeded whether an execution with the allowed number of events can go on
     * @param cutoffs whether some terminal has a cutoff, also one of an ended process
     * @param eventKinds the failures that are events of T0's P^c: the last event of the process is no cutoff
     * @param behindCutoffs {@code process action execution} for each process that fails, stands at a failed assume or
     *     has ended, and whose last event has the key of an earlier one. If O-D holds there is none: at the earlier
     *     event the process is in the same state, and it has a next event after that
     * @param gaveUp why the search was given up, or null; then nothing else means anything
     */
    record Result(Map<String, String> status, Set<String> terminals, int cut, int complete, int blocked,
                  Map<Integer, Integer> sizes, Set<String> failing, Set<C5Program.Kind> kinds, boolean inconsistent,
                  boolean exceeded, boolean cutoffs, Set<C5Program.Kind> eventKinds, Set<String> behindCutoffs,
                  String gaveUp) {
        boolean overflow() {
            return gaveUp != null;
        }

        String counts() {
            return cut + "/" + complete + "/" + blocked;
        }
    }

    /**
     * The two kinds of blocked ends, as {@code receive/assume}, for terminal executions with the statuses above; also
     * for those of {@link C5Oracle}. In T0.md 2 and 6.1 a thread is <em>stuck</em> iff it is at a blocking receive
     * without a message, and a thread after {@code blk} is finished. So an execution without a cut process is a
     * deadlock iff some process is {@code ?}, whatever the others are; if none is, and some is {@code ~}, only failed
     * assumes hold it. With a cut process it is neither.
     */
    static String stuck(Set<String> terminals) {
        int receive = 0;
        int assume = 0;
        for (String t : terminals) {
            String status = t.substring(t.lastIndexOf(' ') + 1);
            if (status.contains("#")) {
                continue;
            }
            if (status.contains("?")) {
                receive++;
            } else if (status.contains("~")) {
                assume++;
            }
        }
        return receive + "/" + assume;
    }

    /** The default for {@link Bound#work}: some hundred MB, mostly for the texts of the executions. */
    static final long WORK = 20_000_000;

    /**
     * When the search gives up. All three count what is stored, so they bound the memory as well as the time.
     *
     * @param executions the number of executions, complete or not
     * @param work the sum of their events and processes
     * @param events the number of events of one execution
     */
    record Bound(int executions, long work, int events) {}

    /**
     * An execution of P^c, complete or not.
     *
     * @param got the answers of each process
     * @param keys the keys of the processes, without the actions (Lemma 1.3); with {@code pending} the value of alpha
     * @param pending the text of all pending messages
     * @param size the number of events
     * @param repeats for each process whether its last event has the key of an earlier one, whatever it does next
     */
    record Visit(String text, List<List<Object>> got, String keys, String pending, int size, List<Boolean> repeats) {}

    /** Sees each execution. */
    interface Visitor {
        void visit(Visit v);
    }

    /** Which events can be witnesses. {@code CAUSAL} is the definition; the others are for controls of the tests. */
    enum Witnesses { CAUSAL, OWN_PROCESS, NONE }

    /** An event with everything before it. Two of them are equal only if they are the same object. */
    private static final class Ev {
        int id;
        int process;
        /** The position in its process, from 0. */
        int index;
        /** The event before it in its process, and for a receive the send that it read; or null. */
        Ev prev;
        Ev source;
        boolean isSend;
        String text;
        String answerText;
        String action;
        /** Of a send. */
        int dst;
        MpMessage value;
        /** For each process its last event in [e], or null. */
        Ev[] past;
        /** What the process does after it. */
        Segment next;
        Key key;
        Test test;
    }

    /** The identity of an event: [e] is given by the events before it. */
    private record Id(int process, int prev, int source, String text) {}

    /** What a process does after its last event. */
    private record Segment(List<Object> got, String declared, Act act) {}

    private record Key(String answers, String pending, String actions) {}

    private record Test(boolean cutoff, boolean inconsistent) {}

    private final C5Program program;
    private final C5Program.Env env;
    private final int n;
    private final Mode mode;
    private final Witnesses allowed;
    /** What the processes do before their first events. */
    private final Segment[] first;
    private final Map<Id, Ev> events = new HashMap<>();
    /** The key of the empty execution. */
    private final Key empty;

    private C6Oracle(C5Program program, Mode mode, Witnesses allowed) {
        this.program = program;
        this.mode = mode;
        this.allowed = allowed;
        this.n = program.processes().size();
        this.env = C6Machine.env(n);
        this.first = new Segment[n];
        for (int p = 0; p < n; p++) {
            first[p] = run(p, List.of());
        }
        this.empty = key(new Ev[n]);
    }

    // ---------------------------------------------------------------- texts of values

    /** A value as O-val sees it: ids with their roles, containers with their class and order. */
    static String canon(Object v) {
        if (v instanceof Tid t) {
            return "@" + t.raw() + t.role();
        }
        if (v instanceof C5Program.M m) {
            return "M(" + m.n() + "," + canon(m.who()) + "," + canon(m.via()) + ")";
        }
        if (v instanceof C5Program.Twist t) {
            return "Twist(@" + t.who().raw() + t.role() + ")";
        }
        if (v instanceof C5Program.State s) {
            return "<" + s.name() + ">";
        }
        if (v instanceof Collection<?> c) {
            return c.getClass().getSimpleName() + c.stream().map(C6Oracle::canon).collect(Collectors.joining(",", "[",
                    "]"));
        }
        if (v instanceof C5Program.Plain) {
            return "plain";
        }
        if (v instanceof C8Programs.Word w) {
            return w.text();
        }
        if (v instanceof C8Programs.Msg) {
            return "Msg@" + System.identityHashCode(v);
        }
        throw new IllegalArgumentException("no text for " + v.getClass());
    }

    static String pendingText(int dst, MpMessage value) {
        return dst + "<" + canon(value);
    }

    /** Pending messages, given per sender in the order of sending. */
    static String pendingText(List<List<String>> bySender, CommunicationModel model) {
        return model == CommunicationModel.P2P ? bySender.toString()
                : bySender.stream().flatMap(List::stream).sorted().toList().toString();
    }

    // ---------------------------------------------------------------- keys and cutoffs

    /** The events of a process up to the given one. */
    private static List<Ev> chain(Ev last) {
        Ev[] all = new Ev[last == null ? 0 : last.index + 1];
        for (Ev e = last; e != null; e = e.prev) {
            all[e.index] = e;
        }
        return Arrays.asList(all);
    }

    /** The sends that the events read. */
    private static Set<Ev> read(List<List<Ev>> all) {
        Set<Ev> read = new HashSet<>();
        for (List<Ev> own : all) {
            for (Ev e : own) {
                if (e.source != null) {
                    read.add(e.source);
                }
            }
        }
        return read;
    }

    /** The key of the execution with these last events: one walk over its events. */
    private Key key(Ev[] last) {
        List<List<Ev>> all = new ArrayList<>();
        for (Ev e : last) {
            all.add(chain(e));
        }
        Set<Ev> read = read(all);
        StringBuilder answers = new StringBuilder();
        StringBuilder actions = new StringBuilder();
        List<List<String>> pending = new ArrayList<>();
        for (int p = 0; p < n; p++) {
            List<Ev> own = all.get(p);
            String anchor = "start";
            int from = 0;
            for (int j = mode == Mode.RAW ? own.size() - 1 : own.size(); j >= 0; j--) {
                String declared = j == 0 ? first[p].declared() : own.get(j - 1).next.declared();
                if (declared != null) {
                    anchor = "declared" + declared;
                    from = j;
                    break;
                }
            }
            answers.append(anchor);
            for (Ev e : own.subList(from, own.size())) {
                answers.append(';').append(e.answerText);
                actions.append(e.action).append(';');
            }
            answers.append('|');
            actions.append('|');
            List<String> unread = new ArrayList<>();
            for (Ev e : own) {
                if (e.isSend && !read.contains(e)) {
                    unread.add(pendingText(e.dst, e.value));
                }
            }
            pending.add(unread);
        }
        return new Key(answers.toString(), pendingText(pending, program.model()), actions.toString());
    }

    private Key keyOf(Ev e) {
        if (e.key == null) {
            e.key = key(e.past);
        }
        return e.key;
    }

    private Test test(Ev e) {
        if (e.test == null) {
            Key own = keyOf(e);
            List<Key> witnesses = new ArrayList<>();
            if (allowed != Witnesses.NONE) {
                witnesses.add(empty);
            }
            Ev[] before = allowed == Witnesses.CAUSAL ? e.past : allowed == Witnesses.OWN_PROCESS ? new Ev[] {e}
                    : new Ev[0];
            for (Ev last : before) {
                for (Ev w = last; w != null; w = w.prev) {
                    if (w != e) {
                        witnesses.add(keyOf(w));
                    }
                }
            }
            boolean equal = false;
            boolean inconsistent = false;
            for (Key w : witnesses) {
                if (w.answers().equals(own.answers()) && w.pending().equals(own.pending())) {
                    equal = true;
                    inconsistent |= !w.actions().equals(own.actions());
                }
            }
            e.test = new Test(equal && !inconsistent, inconsistent);
        }
        return e.test;
    }

    // ---------------------------------------------------------------- executions

    /** Runs a process to its next request. A choice with one option is no event and ends no segment. */
    private Segment run(int p, List<Object> before) {
        List<Object> got = new ArrayList<>(before);
        String declared = null;
        while (true) {
            Act a = program.processes().get(p).next(env, List.copyOf(got));
            while (a instanceof C5Program.Declare d) {
                declared = canon(d.state());
                a = d.then();
            }
            if (!(a instanceof C5Program.Choose c) || c.options() > 1) {
                return new Segment(got, declared, a);
            }
            got.add(0);
        }
    }

    private Segment next(Ev[] x, int p) {
        return x[p] == null ? first[p] : x[p].next;
    }

    private static String text(Ev[] x) {
        List<List<String>> all = new ArrayList<>();
        for (Ev last : x) {
            all.add(chain(last).stream().map(e -> e.text).toList());
        }
        return C5Program.join(all);
    }

    private static int size(Ev[] x) {
        int size = 0;
        for (Ev last : x) {
            size += last == null ? 0 : last.index + 1;
        }
        return size;
    }

    private static List<Integer> ids(Ev[] x) {
        return Arrays.stream(x).map(e -> e == null ? -1 : e.id).toList();
    }

    /** The execution with a new last event of a process. */
    private Ev[] add(Ev[] x, int p, String text, Object answer, String answerText, String action, Ev source,
                     C5Program.Send send) {
        Ev prev = x[p];
        Id id = new Id(p, prev == null ? -1 : prev.id, source == null ? -1 : source.id, text);
        Ev e = events.get(id);
        if (e == null) {
            e = new Ev();
            e.id = events.size();
            e.process = p;
            e.index = prev == null ? 0 : prev.index + 1;
            e.prev = prev;
            e.source = source;
            e.text = text;
            e.answerText = answerText;
            e.action = action;
            if (send != null) {
                e.isSend = true;
                e.dst = send.dst();
                e.value = send.value();
            }
            e.past = prev == null ? new Ev[n] : prev.past.clone();
            if (source != null) {
                for (int q = 0; q < n; q++) {
                    Ev other = source.past[q];
                    if (other != null && (e.past[q] == null || e.past[q].index < other.index)) {
                        e.past[q] = other;
                    }
                }
            }
            e.past[p] = e;
            List<Object> got = new ArrayList<>(next(x, p).got());
            got.add(answer);
            e.next = run(p, got);
            events.put(id, e);
        }
        Ev[] y = x.clone();
        y[p] = e;
        return y;
    }

    private void steps(Ev[] x, int p, List<Ev[]> out) {
        Act a = next(x, p).act();
        if (a instanceof C5Program.Send s) {
            out.add(add(x, p, C5Program.sendText(s.dst(), s.value()), C5Program.SENT, "-",
                    "S" + pendingText(s.dst(), s.value()), null, s));
        } else if (a instanceof C5Program.Choose c) {
            for (int i = 0; i < c.options(); i++) {
                out.add(add(x, p, C5Program.choiceText(c.options(), i), i, "n" + i, "N" + c.options(), null, null));
            }
        } else if (a instanceof C5Program.Recv r) {
            String action = r.blocking() ? "R" : "T";
            if (!r.blocking()) {
                out.add(add(x, p, C5Program.BOTTOM_TEXT, C5Program.BOTTOM, "-", action + "_", null, null));
            }
            List<List<Ev>> all = new ArrayList<>();
            for (Ev last : x) {
                all.add(chain(last));
            }
            Set<Ev> read = read(all);
            for (List<Ev> sender : all) {
                int index = -1;
                for (Ev s : sender) {
                    index += s.isSend ? 1 : 0;
                    if (!s.isSend || s.dst != p || read.contains(s) || !r.guard().test(s.value)) {
                        continue;
                    }
                    out.add(add(x, p, C5Program.readText(r.blocking(), s.process, index), s.value, canon(s.value),
                            action, s, null));
                    if (program.model() == CommunicationModel.P2P) {
                        break; // Definition 3.5: the first unread one that is accepted
                    }
                }
            }
        }
    }

    /** The status of a process; if it can go on, its steps are added. */
    private char status(Ev[] x, int p, List<Ev[]> next) {
        Act a = next(x, p).act();
        if (a instanceof C5Program.End) {
            return '.';
        }
        if (a instanceof C5Program.Fail) {
            return '!';
        }
        if (x[p] != null && test(x[p]).cutoff()) {
            return '#';
        }
        if (a instanceof C5Program.Assume) {
            return '~';
        }
        int before = next.size();
        steps(x, p, next);
        return next.size() == before ? '?' : ' ';
    }

    /**
     * One execution.
     *
     * @param statuses the status of each process
     * @param failing the failures in it, as {@link Result#failing}
     */
    record One(String statuses, Set<String> failing) {}

    /**
     * For programs with too many executions: one execution, given by its text, without looking at the others. The answer
     * is null if the text is no execution of P^c. The order in which the events are added does not matter: an event stays
     * possible until its process takes a step.
     */
    static Function<String, One> single(C5Program program, Mode mode) {
        C6Oracle oracle = new C6Oracle(program, mode, Witnesses.CAUSAL);
        return text -> {
            synchronized (oracle) {
                return oracle.follow(text);
            }
        };
    }

    private One follow(String text) {
        List<List<String>> events = Arrays.stream(text.split("\\|", -1))
                .map(t -> t.isEmpty() ? List.<String>of() : List.of(t.split(" "))).toList();
        if (events.size() != n) {
            return null;
        }
        Ev[] x = new Ev[n];
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int p = 0; p < n; p++) {
                int done = x[p] == null ? 0 : x[p].index + 1;
                if (done == events.get(p).size()) {
                    continue;
                }
                List<Ev[]> next = new ArrayList<>();
                status(x, p, next);
                for (Ev[] y : next) {
                    if (y[p].text.equals(events.get(p).get(done))) {
                        x = y;
                        changed = true;
                        break;
                    }
                }
            }
        }
        if (!text(x).equals(text)) {
            return null;
        }
        StringBuilder statuses = new StringBuilder();
        Set<String> failing = new HashSet<>();
        for (int p = 0; p < n; p++) {
            statuses.append(status(x, p, new ArrayList<>()));
            if (next(x, p).act() instanceof C5Program.Fail f) {
                failing.add(failure(p, f.kind(), text));
            }
        }
        return new One(statuses.toString(), failing);
    }

    /** The name of a failure of a process, after exactly the events of the execution. */
    static String failure(long process, C5Program.Kind kind, String execution) {
        return process + " " + kind + " " + execution;
    }

    static Result explore(C5Program program, Mode mode, int maxEvents, int limit) {
        return explore(program, mode, maxEvents, new Bound(limit, WORK, Integer.MAX_VALUE), v -> { });
    }

    /**
     * Enumerates.
     *
     * @param maxEvents the event budget of the tool: an execution with so many events is not continued
     * @param bound when to give up
     */
    static Result explore(C5Program program, Mode mode, int maxEvents, Bound bound, Visitor visitor) {
        return explore(program, mode, maxEvents, bound, Witnesses.CAUSAL, visitor);
    }

    /** With another set of witnesses, for the controls. */
    static Result explore(C5Program program, Mode mode, int maxEvents, Bound bound, Witnesses allowed,
                          Visitor visitor) {
        return new C6Oracle(program, mode, allowed).explore(maxEvents, bound, visitor);
    }

    private static Result gaveUp(String why) {
        return new Result(Map.of(), Set.of(), 0, 0, 0, Map.of(), Set.of(), Set.of(), false, false, false,
                Set.of(), Set.of(), why);
    }

    private Result explore(int maxEvents, Bound bound, Visitor visitor) {
        Map<String, String> status = new HashMap<>();
        Set<String> terminals = new HashSet<>();
        Map<Integer, Integer> sizes = new TreeMap<>();
        Set<String> failing = new HashSet<>();
        Set<C5Program.Kind> kinds = EnumSet.noneOf(C5Program.Kind.class);
        Set<C5Program.Kind> eventKinds = EnumSet.noneOf(C5Program.Kind.class);
        Set<String> behindCutoffs = new HashSet<>();
        int[] counts = new int[3];
        boolean inconsistent = false;
        boolean exceeded = false;
        boolean cutoffs = false;
        Ev[] start = new Ev[n];
        Set<List<Integer>> seen = new HashSet<>(Set.of(ids(start)));
        Deque<Ev[]> open = new ArrayDeque<>();
        open.push(start);
        long work = n;
        while (!open.isEmpty()) {
            Ev[] x = open.pop();
            int size = size(x);
            if (seen.size() > bound.executions()) {
                return gaveUp("more than " + bound.executions() + " executions");
            }
            if (work > bound.work()) {
                return gaveUp("more than " + bound.work() + " events in all executions together");
            }
            if (size > bound.events()) {
                return gaveUp("an execution with more than " + bound.events() + " events");
            }
            String text = text(x);
            List<Ev[]> next = new ArrayList<>();
            StringBuilder st = new StringBuilder();
            List<Boolean> repeats = new ArrayList<>();
            boolean cutoffHere = false;
            for (int p = 0; p < n; p++) {
                Act a = next(x, p).act();
                Test t = x[p] == null ? new Test(false, false) : test(x[p]);
                boolean stops = a instanceof C5Program.Fail || a instanceof C5Program.End;
                repeats.add(t.cutoff() || t.inconsistent());
                inconsistent |= t.inconsistent() && !stops;
                cutoffHere |= t.cutoff() && !(a instanceof C5Program.Fail);
                if (repeats.get(p) && (stops || a instanceof C5Program.Assume)) {
                    behindCutoffs.add(p + " " + a.getClass().getSimpleName() + " " + text);
                }
                if (a instanceof C5Program.Fail f) {
                    kinds.add(f.kind());
                    failing.add(failure(p, f.kind(), text));
                    if (!t.cutoff()) {
                        eventKinds.add(f.kind());
                    }
                }
                st.append(status(x, p, next));
            }
            String statuses = st.toString();
            status.put(text, statuses);
            List<List<Object>> got = new ArrayList<>();
            for (int p = 0; p < n; p++) {
                got.add(next(x, p).got());
            }
            Key all = key(x);
            visitor.visit(new Visit(text, got, all.answers(), all.pending(), size, repeats));
            if (next.isEmpty()) {
                terminals.add(text + " " + statuses);
                sizes.merge(size, 1, Integer::sum);
                counts[statuses.contains("#") ? 0 : statuses.chars().allMatch(c -> c == '.') ? 1 : 2]++;
                cutoffs |= cutoffHere;
            } else if (size >= maxEvents) {
                exceeded = true;
                continue;
            }
            for (Ev[] y : next) {
                if (seen.add(ids(y))) {
                    work += size + 1 + n;
                    open.push(y);
                }
            }
        }
        return new Result(status, terminals, counts[0], counts[1], counts[2], sizes, failing, kinds, inconsistent,
                exceeded, cutoffs, eventKinds, behindCutoffs, null);
    }
}
