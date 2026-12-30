package org.mpi_sws.jmc.strategies.must;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoiceValue;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * The tester's engine for lifecycle runs, written from DESIGN-A.md 10.2 (line 4): the least id that can go on, one FIFO
 * queue of messages for each destination, choices answer 0; it ends an iteration when no process can go on. It runs the
 * same schedule a given number of times. It can also do one thing wrong, named by a fault.
 */
final class LifecycleEngine implements SchedulingStrategy {

    private enum At { START, SEND, RECEIVE, CHOICE, STUCK, RUNNING, ENDED }

    private record Sent(long src, long index, MpMessage value) {}

    private static final class P {
        At at;
        Predicate<MpMessage> guard;
        boolean blocking;
        long sent;
        Thread thread;
    }

    private final RunControl control;
    private final int iterations;
    private final String fault;
    private final Map<Long, P> processes = new TreeMap<>();
    private final Map<Long, List<Sent>> queues = new HashMap<>();
    private int receivesAnswered;
    private int choicesAnswered;
    private SchedulingChoiceValue answerBefore;
    private SchedulingChoiceValue choiceBefore;
    private int number;
    private boolean broken;
    private volatile boolean endAtOnce;

    // What the tests read through LifecycleBridge. Static: a child JVM has one run.
    static volatile RunControl lastControl;
    /** A violation seen by this engine, or null. */
    static volatile String problem;
    /** Callbacks that reached this engine. */
    static final AtomicInteger CALLS = new AtomicInteger();
    static volatile int resets;
    /** The process of the last choice, and the thread that asked. */
    static volatile long chosen;
    static volatile Thread scheduler;
    /** The process whose end event came last. */
    static volatile long lastEnded;
    /** Set by the program when the victim of a broken wait has acted; set by the engine just before it breaks one. */
    static volatile boolean acted;
    static volatile boolean breaking;
    /** When a watched stall began, and when the verdict was first seen latched in it; System.nanoTime, 0 for never. */
    static volatile long stalledAt;
    static volatile long latchSeenAt;

    LifecycleEngine(RunControl control, int iterations, String fault) {
        this.control = control;
        this.iterations = iterations;
        this.fault = fault == null ? "" : fault;
        lastControl = control;
        if (is("DEBUG_LOG")) {
            debugLog();
        }
        if (is("STALL_CONSTRUCTOR")) {
            watchedStall();
        }
        if (is("CONSTRUCTOR_THROWS")) {
            throw new IllegalStateException("fault: constructor");
        }
        if (is("CONSTRUCTOR_LOOPS")) {
            loop();
        }
    }

    private boolean is(String f) {
        return fault.equals(f);
    }

    private static void loop() {
        while (true) {
            Thread.onSpinWait();
        }
    }

    /** Switches the debug log on, and tests that the runtime's logger then formats its arguments. */
    private static void debugLog() {
        Configurator.setAllLevels("", Level.DEBUG);
        boolean[] formatted = new boolean[1];
        LogManager.getLogger(JmcRuntime.class).debug("debug log is on {}", new Object() {
            @Override
            public String toString() {
                formatted[0] = true;
                return "";
            }
        });
        if (!formatted[0]) {
            problem = "debug-log-is-off";
        }
    }

    /** Never returns; notes when the verdict was latched. */
    private void watchedStall() {
        stalledAt = System.nanoTime();
        while (true) {
            if (latchSeenAt == 0 && control.latched()) {
                latchSeenAt = System.nanoTime();
            }
            Thread.onSpinWait();
        }
    }

    /** Waits for the condition, at most 20 s. */
    static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() - deadline > 0) {
                problem = "waited-in-vain-for-" + what;
                return;
            }
            Thread.onSpinWait();
        }
    }

    /** Races with the time-out: goes on when the limit has passed, or when the verdict was latched. */
    private void race(String site) {
        if (is(site + "_OVERDUE")) {
            await("overdue", () -> control.overdue() != null || control.latched());
        } else if (is(site + "_LATCHED")) {
            await("latch", control::latched);
        }
    }

    @Override
    public void initIteration(int number, JmcModelCheckerReport report) {
        CALLS.incrementAndGet();
        this.number = number;
        if (is("STALL_INIT_ITERATION")) {
            watchedStall();
        }
        if (is("EXHAUSTED_NOT_THROWN") && number == 2) {
            throw HaltCheckerException.ok();
        }
        if (is("EXHAUSTED_NOT_THROWN") && number == 1) {
            // declares the end, and goes on all the same
            control.exhausted();
        }
        if (number == 0 && is("EXHAUSTED_AT_ONCE")) {
            throw control.exhausted();
        }
        if (number > 0) {
            if (fault.startsWith("EXHAUSTED_IN_")) {
                // the end, but without a declaration here
                throw HaltCheckerException.ok();
            }
            if (is("INIT_ITERATION_LOOPS")) {
                loop();
            }
            if (is("INIT_ITERATION_THROWS")) {
                control.itemTaken(number);
                throw new IllegalStateException("fault: initIteration");
            }
            if (is("OK_WITHOUT_EXHAUSTION")) {
                throw HaltCheckerException.ok();
            }
            if (is("EXHAUSTED_WITH_ITEM")) {
                control.itemTaken(number);
                throw control.exhausted();
            }
            if (number >= iterations) {
                throw control.exhausted();
            }
            control.itemTaken(number);
        }
        synchronized (this) {
            processes.clear();
            queues.clear();
            receivesAnswered = 0;
            choicesAnswered = 0;
            answerBefore = null;
            choiceBefore = null;
        }
    }

    private static Object param(JmcRuntimeEvent e, String key) {
        return e.getParams() == null ? null : e.getParams().get(key);
    }

    @Override
    @SuppressWarnings("unchecked")
    public void updateEvent(JmcRuntimeEvent event) {
        long task = event.getTaskId();
        JmcRuntimeEvent.Type type = event.getType();
        CALLS.incrementAndGet();
        throwAt(type, task);
        if (type == JmcRuntimeEvent.Type.FINISH_EVENT) {
            lastEnded = task;
        }
        if (is("END_WHILE_WAITING") && type == JmcRuntimeEvent.Type.FINISH_EVENT) {
            endAtOnce = true;
        }
        if (is("CALLBACK_LATE") && task == 3L && type == JmcRuntimeEvent.Type.MP_SEND_EVENT) {
            holdOverTheReset();
            return;
        }
        synchronized (this) {
            P p = processes.computeIfAbsent(task, t -> new P());
            switch (type) {
                case START_EVENT -> {
                    p.at = At.START;
                    p.thread = Thread.currentThread();
                }
                case FINISH_EVENT -> p.at = At.ENDED;
                case MP_SEND_EVENT -> {
                    Tid dst = (Tid) param(event, "dst");
                    queues.computeIfAbsent(dst.raw(), d -> new ArrayList<>())
                            .add(new Sent(task, p.sent++, (MpMessage) param(event, "value")));
                    p.at = At.SEND;
                }
                case MP_RECV_REQUEST_EVENT -> {
                    p.at = param(event, "assume") != null ? At.STUCK : At.RECEIVE;
                    p.guard = (Predicate<MpMessage>) param(event, "guard");
                    p.blocking = Boolean.TRUE.equals(param(event, "blocking"));
                }
                case ND_EVENT -> p.at = At.CHOICE;
                default -> { }
            }
        }
    }

    private void throwAt(JmcRuntimeEvent.Type type, long task) {
        if (is("START_THROWS") && type == JmcRuntimeEvent.Type.START_EVENT && task != 1L
                || is("CREATED_THROWS") && type == JmcRuntimeEvent.Type.TASK_CREATED_EVENT
                || is("SEND_EVENT_THROWS") && type == JmcRuntimeEvent.Type.MP_SEND_EVENT
                || is("RECV_EVENT_THROWS") && type == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT
                || is("CHOICE_EVENT_THROWS") && type == JmcRuntimeEvent.Type.ND_EVENT
                || is("FINISH_THROWS") && type == JmcRuntimeEvent.Type.FINISH_EVENT) {
            throw new IllegalStateException("fault: " + type);
        }
    }

    /**
     * Keeps the caller, a process thread, inside this callback, while the scheduler is asked for the next task as if
     * the process had yielded; {@link #nextTask} then ends the iteration. Returns when a verdict was latched: with
     * nothing else wrong in the program, that is the verdict of the reset.
     */
    private void holdOverTheReset() {
        endAtOnce = true;
        // task 99 does not exist: the call only wakes the scheduler
        Thread waker = new Thread(() -> JmcRuntime.join(99L), "waker");
        waker.setDaemon(true);
        waker.start();
        await("late-callback", control::latched);
    }

    @Override
    public SchedulingChoice<?> nextTask() {
        CALLS.incrementAndGet();
        scheduler = Thread.currentThread();
        if (is("EXHAUSTED_IN_NEXT_TASK")) {
            control.exhausted();
        }
        SchedulingChoice<?> choice = decide();
        if (choice.isBlockTask()) {
            race("RACE_END");
        } else {
            race("RACE_CHOICE");
        }
        chosen = choice.getTaskId();
        return choice;
    }

    private SchedulingChoice<?> decide() {
        if (is("NEXT_TASK_LOOPS")) {
            loop();
        }
        if (is("NEXT_TASK_THROWS")) {
            throw new IllegalStateException("fault: nextTask");
        }
        if (endAtOnce || is("END_AT_FIRST") || is("END_AT_FIRST_OF_SECOND") && number == 1) {
            return SchedulingChoice.blockTask(1L);
        }
        synchronized (this) {
            for (Map.Entry<Long, P> e : processes.entrySet()) {
                P p = e.getValue();
                long id = e.getKey();
                if (id == 1L || p.at == null) {
                    continue;
                }
                if (p.at == At.CHOICE && (fault.startsWith("INTERRUPT_CHOICE") || is("COMPLETE_CHOICE")) && !broken
                        && p.thread == Thread.currentThread()) {
                    // The victim makes this step itself and waits only after it: the step of another process breaks.
                    continue;
                }
                if (p.at == At.START && breaks("START", id, p) || p.at == At.CHOICE && breaks("CHOICE", id, p)) {
                    return SchedulingChoice.blockTask(1L);
                }
                SchedulingChoice<?> choice = switch (p.at) {
                    case START, SEND -> SchedulingChoice.task(id);
                    case CHOICE -> choose(id);
                    case RECEIVE -> receive(id, p);
                    default -> null;
                };
                if (choice != null) {
                    p.at = At.RUNNING;
                    return choice;
                }
            }
            return SchedulingChoice.blockTask(1L);
        }
    }

    private SchedulingChoice<?> receive(long id, P p) {
        List<Sent> queue = queues.getOrDefault(id, List.of());
        for (int i = 0; i < queue.size(); i++) {
            Sent s = queue.get(i);
            if (control.holds(p.guard, s.value())) {
                queue.remove(i);
                MpDeliveryValue answer = MpDeliveryValue.of(Tid.of(s.src()), s.index(), s.value());
                SchedulingChoice<?> c = deliver(id, answer, s.value());
                receivesAnswered++;
                answerBefore = answer;
                return c;
            }
        }
        return p.blocking ? null : SchedulingChoice.task(id, MpDeliveryValue.bottom());
    }

    /**
     * Breaks the wait of the process at its start or choice, once in each iteration: the thread that makes this step,
     * main or another process, is held here until the process has acted. Returns whether the iteration is to be ended
     * instead of an answer.
     */
    private boolean breaks(String at, long id, P p) {
        boolean interrupt = fault.startsWith("INTERRUPT_" + at);
        if (!interrupt && !is("COMPLETE_" + at) || broken && !fault.endsWith("_LATE")) {
            return false;
        }
        broken = true;
        await("waiting-victim", () -> p.thread.getState() == Thread.State.WAITING);
        breaking = true;
        if (interrupt) {
            p.thread.interrupt();
        } else {
            JmcRuntime.terminate(id);
        }
        if (fault.endsWith("_LATE")) {
            return true;
        }
        if (at.equals("CHOICE")) {
            await("victim-to-act", () -> acted);
        }
        // so that the end event of the victim, if it raises one, comes before the answer
        long until = System.nanoTime() + 700_000_000L;
        while (System.nanoTime() - until < 0) {
            Thread.onSpinWait();
        }
        return false;
    }

    /** The second receive gets another object than the one that this choice shows first, or a wrong one. */
    private SchedulingChoice<?> deliver(long id, MpDeliveryValue answer, MpMessage value) {
        if (receivesAnswered != 1) {
            return SchedulingChoice.task(id, answer);
        }
        switch (fault) {
            case "ANSWER_NULL":
                return new Switched(id, answer, null);
            case "ANSWER_EQUAL":
                return new Switched(id, new EqualAnswer(), new EqualAnswer());
            case "ANSWER_BEFORE":
                return new Switched(id, answer, answerBefore);
            case "WRONG_TYPE_RECEIVE":
                return SchedulingChoice.task(id, new PrimitiveValue(0));
            case "BOTTOM_RECEIVE":
                return SchedulingChoice.task(id, MpDeliveryValue.bottom());
            case "NO_COMMIT":
                RunControl.commitForTesting = a -> RunControl.NO_COMMIT;
                break;
            default:
                break;
        }
        return SchedulingChoice.task(id, answer);
    }

    /** Answers a choice with 0; the second one wrongly, as for receives. */
    private SchedulingChoice<?> choose(long id) {
        PrimitiveValue answer = new PrimitiveValue(0);
        SchedulingChoiceValue before = choiceBefore;
        choiceBefore = answer;
        if (choicesAnswered++ != 1) {
            return SchedulingChoice.task(id, answer);
        }
        switch (fault) {
            case "CHOICE_NULL":
                return new Switched(id, answer, null);
            case "CHOICE_EQUAL":
                return new Switched(id, new EqualChoice(), new EqualChoice());
            case "CHOICE_BEFORE":
                return new Switched(id, answer, before);
            case "WRONG_TYPE_CHOICE":
                return SchedulingChoice.task(id, MpDeliveryValue.bottom());
            case "CHOICE_NO_COMMIT":
                RunControl.commitForTesting = a -> RunControl.NO_COMMIT;
                break;
            default:
                break;
        }
        return SchedulingChoice.task(id, answer);
    }

    /** Equal to everything; asking is a violation, since a delivery is compared by identity. */
    private static final class EqualAnswer extends SchedulingChoiceValue {
        @Override
        public JsonElement toJson() {
            return new JsonPrimitive(0);
        }

        @Override
        public String type() {
            return "equal";
        }

        @Override
        public boolean equals(Object o) {
            problem = "equals-of-an-answer-called";
            return true;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** As {@link EqualAnswer}, and a correct answer to a choice, which an equality test would accept. */
    private static final class EqualChoice extends PrimitiveValue {
        EqualChoice() {
            super(0);
        }

        @Override
        public boolean equals(Object o) {
            problem = "equals-of-an-answer-called";
            return true;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** A choice whose value is one object when it is read first, by the strategy that commits it, and another later. */
    private static final class Switched extends SchedulingChoice<SchedulingChoiceValue> {
        private final SchedulingChoiceValue later;
        private int reads;

        Switched(long id, SchedulingChoiceValue first, SchedulingChoiceValue later) {
            super(id, first);
            this.later = later;
        }

        @Override
        public SchedulingChoiceValue getValue() {
            return reads++ == 0 ? super.getValue() : later;
        }
    }

    @Override
    public void resetIteration(int number) {
        CALLS.incrementAndGet();
        broken = false;
        breaking = false;
        resets = resets + 1;
        if (is("EXHAUSTED_IN_RESET")) {
            control.exhausted();
        }
        if (is("RESET_LOOPS")) {
            loop();
        }
        if (is("RESET_THROWS")) {
            throw new IllegalStateException("fault: resetIteration");
        }
        if (is("FOREIGN_SETUP") && number == 0) {
            try {
                String path = "build/test-results/cutoff-lifecycle/foreign";
                JmcRuntime.setup(new JmcCheckerConfiguration.Builder().numIterations(1).reportPath(path)
                        .strategyConstructor(c -> new MpRandomSchedulingStrategy(1L, path)).build()
                        .toRuntimeConfiguration());
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        race("RACE_TEARDOWN");
        if (is("EXHAUSTED_IN_TEARDOWN")) {
            control.exhausted();
        }
        if (is("TEARDOWN_LOOPS")) {
            loop();
        }
        if (is("TEARDOWN_ERROR")) {
            throw new LinkageError("fault: teardown");
        }
    }
}
