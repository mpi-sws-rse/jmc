package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.depth;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.eager;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.WATCH;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.expectError;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runStateRaw;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runWith;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.settledStale;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.staleSince;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.sync.AtomicInteger;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Reads and writes of memory under the explicit-state strategy. Instrumented code reports every access to a field
 * as an event and pauses after it; the strategy passes over such an event and resumes the task at once.
 *
 * <p>These tests run without the instrumentation, so the programs raise the events themselves, through the methods
 * instrumented code calls. Every program is one text with a hook at many places: before the first operation of main
 * and of a process, between operations, between a receive and the use of its message, last in a process, and in
 * {@code finally} blocks. The hook does nothing (the <em>plain</em> program) or raises memory events. Both forms are
 * run with the same options and must agree on every number the search reports, the terminal states, the graphs, the
 * error message and the path to the error.
 *
 * <p><b>If the pause after a memory event were a scheduling point</b> the forms would differ. With every step a
 * decision, resuming the task would be a decision of its own, and the configuration after it would have the key of
 * the configuration before it, since the event is in no trace. A store would then cut the execution there as
 * visited: terminal states are lost, and the comparisons "terminal states differ" and "numbers differ" fail (the
 * number of cuts grows). Without a store "numbers differ" fails, by the added states and transitions. With big steps
 * the added resumptions would count as eager steps, and {@link #memoryEvents_areNotEagerSteps} fails.
 *
 * <p>Tasks are numbered by creation: main is 1, the first process created is 2, and so on.
 */
class StateMemoryEventTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    /** The class the events name as the owner of the field. */
    private static final String OWNER = "org/mpi_sws/jmc/strategies/state/StateMemoryEventTest";

    /**
     * The class whose static field the hooks write. The strategy accepts such a write only if the runtime gives the
     * field its initial value back before each execution, which it does for classes registered with a static
     * initializer. The agent registers a class in its initializer; here it is done by hand.
     */
    static final class Statics {

        /** What the agent adds: the runtime calls it before each execution. No field needs it here. */
        static void $staticInitExplicit() {}
    }

    @BeforeAll
    static void registerStatics() {
        JmcRuntimeUtils.registerStaticInitializedClass(Statics.class);
    }

    /** The memory events raised so far, by all runs: shows that a hook was reached. */
    private static final AtomicLong RAISED = new AtomicLong();

    /** The hook of the plain programs. */
    private static final Runnable NONE = () -> {};

    /** One round of memory events at each place. */
    private static final Runnable SOME = StateMemoryEventTest::access;

    /** A program, given what to do at its hooks. */
    record Shape(String name, Function<Runnable, Runnable> body) {
        Runnable with(Runnable hook) {
            return body.apply(hook);
        }
    }

    /**
     * A shape without an error.
     *
     * @param shape the program
     * @param blocked whether every execution ends blocked (otherwise every one ends complete)
     * @param graphs its execution graphs, which is also its number of terminal states
     * @param paths its terminal executions with big steps and no store
     */
    record Derived(Shape shape, boolean blocked, int graphs, int paths) {}

    /** A question to a daemon, naming the process to answer. */
    record Ask(Tid from, int v) implements MpMessage {}

    // ------------------------------------------------------------------ hooks

    /** A read and a write of a static field and of a field of an object, each followed by its pause. */
    private static void access() {
        Object instance = new Object();
        JmcRuntimeUtils.readEventWithoutYield(null, OWNER, "constant", "I");
        JmcRuntime.yield();
        JmcRuntimeUtils.writeEventWithoutYield(null, 1, OWNER + "$Statics", "count", "I");
        JmcRuntime.yield();
        JmcRuntimeUtils.readEvent(OWNER, "field", "I", instance);
        JmcRuntimeUtils.writeEvent(2, OWNER, "field", "I", instance);
        RAISED.addAndGet(4);
    }

    /** {@code rounds} rounds of memory events in a row at each place. */
    private static Runnable many(int rounds) {
        return () -> {
            for (int i = 0; i < rounds; i++) {
                access();
            }
        };
    }

    /** A process whose body begins and ends with the hook; the last one also runs when the body is unwound. */
    private static MpProcess.Handle spawn(String name, Runnable hook, Runnable body) {
        return MpProcess.spawn(name, probe(name, () -> {
            hook.run();
            try {
                body.run();
            } finally {
                hook.run();
            }
        }));
    }

    /** Main's body with the hook first and last, also when main is unwound. */
    private static Runnable main(Runnable hook, Runnable body) {
        return () -> {
            hook.run();
            try {
                body.run();
            } finally {
                hook.run();
            }
        };
    }

    private static void await(Runnable hook, MpProcess.Handle... hs) {
        for (MpProcess.Handle h : hs) {
            hook.run();
            h.await();
        }
    }

    // ------------------------------------------------------------------ programs without an error

    /**
     * s1 and s2 each send r one message; r receives twice. Two orders, 2 graphs. Under {@code p2p} the sends are no
     * decisions: 2 paths. Under {@code mbox} the first emission (2 choices) is followed by the second emission and
     * r's first receive in either order (2 choices), then by r's second receive: 4 paths.
     */
    static Derived twoSenders(CommunicationModel m) {
        return new Derived(new Shape("two senders " + m, hook -> main(hook, () -> {
            MpProcess.Handle r = spawn("r", hook, () -> {
                MpMessage a = Channel.recv(m);
                hook.run();
                MpMessage b = Channel.recv(m);
                hook.run();
                if (a.equals(b)) {
                    throw new AssertionError("one message read twice");
                }
            });
            hook.run();
            MpProcess.Handle s1 = spawn("s1", hook, () -> Channel.send(m, r.tid(), new Msg(1)));
            MpProcess.Handle s2 = spawn("s2", hook, () -> Channel.send(m, r.tid(), new Msg(2)));
            await(hook, r, s1, s2);
        })), false, 2, m == CommunicationModel.MBOX ? 4 : 2);
    }

    /**
     * s1 sends 1 to r and then a signal to s2; s2 receives the signal and sends 2 to r; r receives twice, all under
     * {@code cd}. The send of 1 is in the causal past of the send of 2, so r reads 1 first: 1 graph. r's first
     * receive and s2's receive are independent, r's second receive comes after both: 2 paths. The first {@code cd}
     * event restarts the search with clocks, so the first iteration is ended with memory events still to come.
     */
    static Derived causal() {
        CommunicationModel m = CommunicationModel.CD;
        return new Derived(new Shape("causal delivery", hook -> main(hook, () -> {
            MpProcess.Handle r = spawn("r", hook, () -> {
                MpMessage a = Channel.recv(m);
                hook.run();
                MpMessage b = Channel.recv(m);
                hook.run();
                if (!a.equals(new Msg(1)) || !b.equals(new Msg(2))) {
                    throw new AssertionError("read " + a + " before " + b);
                }
            });
            MpProcess.Handle s2 = spawn("s2", hook, () -> {
                Channel.recv(m);
                hook.run();
                Channel.send(m, r.tid(), new Msg(2));
            });
            MpProcess.Handle s1 = spawn("s1", hook, () -> {
                Channel.send(m, r.tid(), new Msg(1));
                hook.run();
                Channel.send(m, s2.tid(), new Msg(0));
            });
            await(hook, r, s2, s1);
        })), false, 1, 2);
    }

    /**
     * s sends one message; r makes two non-blocking receives. The message is read by the first, by the second or by
     * neither: 3 graphs, 3 paths.
     */
    static Derived nonBlocking() {
        return new Derived(new Shape("two non-blocking receives", hook -> main(hook, () -> {
            MpProcess.Handle r = spawn("r", hook, () -> {
                Channel.tryRecv(P2P);
                hook.run();
                Channel.tryRecv(P2P);
            });
            MpProcess.Handle s = spawn("s", hook, () -> Channel.send(P2P, r.tid(), new Msg(1)));
            await(hook, r, s);
        })), false, 3, 3);
    }

    /**
     * Main chooses one of 3, p one of 2: 6 graphs. The two choices are taken in either order: 12 paths.
     */
    static Derived choices() {
        return new Derived(new Shape("two choices", hook -> main(hook, () -> {
            MpProcess.Handle p = spawn("p", hook, () -> Nondet.chooseIndex(2));
            hook.run();
            Nondet.chooseIndex(3);
            await(hook, p);
        })), false, 6, 12);
    }

    /**
     * A daemon answers each question; c1 and c2 ask once. The daemon takes the questions in 2 orders: 2 graphs. For
     * one order, the first client reads its answer at any time after the daemon took its question, among the
     * daemon's second receive and the second client's receive: 3 places, so 6 paths. The daemon raises memory events
     * in its loop and, when main's final request blocks it at its receive, in its {@code finally} block.
     */
    static Derived daemon() {
        return new Derived(new Shape("daemon", hook -> main(hook, () -> {
            MpProcess.Handle d = MpProcess.spawnDaemon(probe("d", () -> {
                hook.run();
                try {
                    while (true) {
                        Ask a = Channel.recv(P2P, Ask.class);
                        hook.run();
                        Channel.send(P2P, a.from(), new Msg(a.v()));
                        hook.run();
                    }
                } finally {
                    hook.run();
                }
            }));
            MpProcess.Handle c1 = spawn("c1", hook, () -> ask(hook, d.tid(), 1));
            MpProcess.Handle c2 = spawn("c2", hook, () -> ask(hook, d.tid(), 2));
            await(hook, c1, c2);
        })), false, 2, 6);
    }

    private static void ask(Runnable hook, Tid daemon, int v) {
        Tid self = MpProcess.self();
        hook.run();
        Channel.send(P2P, daemon, new Ask(self, v));
        hook.run();
        MpMessage answer = Channel.recv(P2P);
        hook.run();
        if (!answer.equals(new Msg(v))) {
            throw new AssertionError("asked " + v + ", answered " + answer);
        }
    }

    /** Two processes increment one {@code AtomicInteger}, itself a daemon: 2 graphs and 6 paths, as above. */
    static Derived syncObject() {
        return new Derived(new Shape("atomic integer", hook -> main(hook, () -> {
            AtomicInteger n = AtomicInteger.create(0);
            hook.run();
            MpProcess.Handle c1 = spawn("c1", hook, () -> {
                n.getAndIncrement();
                hook.run();
            });
            MpProcess.Handle c2 = spawn("c2", hook, () -> {
                n.getAndIncrement();
                hook.run();
            });
            await(hook, c1, c2);
        })), false, 2, 6);
    }

    /**
     * r receives twice and gets one message, so r and main (which awaits r) end blocked: 1 graph, 1 path. Both are
     * unwound, and raise memory events in their {@code finally} blocks while the iteration is ended.
     */
    static Derived blocked() {
        return new Derived(new Shape("blocked receiver", hook -> main(hook, () -> {
            MpProcess.Handle r = spawn("r", hook, () -> {
                Channel.recv(P2P);
                hook.run();
                Channel.recv(P2P);
            });
            MpProcess.Handle s = spawn("s", hook, () -> Channel.send(P2P, r.tid(), new Msg(1)));
            await(hook, s, r);
        })), true, 1, 1);
    }

    static List<Derived> derived() {
        return List.of(twoSenders(P2P), twoSenders(CommunicationModel.MBOX), causal(), nonBlocking(), choices(),
                daemon(), syncObject(), blocked());
    }

    // ------------------------------------------------------------------ checks

    static String mode(Options o) {
        return o.granularity() + "/" + o.store();
    }

    /** The two forms of a program, run with the same options, must not differ in anything the strategy reports. */
    static void same(StateRun plain, StateRun touched, List<String> f) {
        String l = touched.label();
        if (!plain.numbers().equals(touched.numbers())) {
            f.add(l + ": numbers differ: " + touched.numbers() + ", plain " + plain.numbers());
        }
        if (!plain.keys().equals(touched.keys())) {
            f.add(l + ": terminal states differ: " + touched.keys().size() + ", plain " + plain.keys().size());
        }
        if (!plain.complete().equals(touched.complete()) || !plain.blocked().equals(touched.blocked())) {
            f.add(l + ": graphs differ: " + touched.describe() + ", plain " + plain.describe());
        }
        if (!Objects.equals(plain.s().errorMessage(), touched.s().errorMessage())) {
            f.add(l + ": error '" + touched.s().errorMessage() + "', plain '" + plain.s().errorMessage() + "'");
        }
        if (!Objects.equals(plain.s().counterexample(), touched.s().counterexample())) {
            f.add(l + ": path " + touched.s().counterexample() + ", plain " + plain.s().counterexample());
        }
        if ((plain.thrown() == null) != (touched.thrown() == null)) {
            f.add(l + ": thrown " + touched.thrown() + ", plain " + plain.thrown());
        }
    }

    /** Runs {@code shape} with the hook; a hook other than {@link #NONE} must have raised events. */
    static StateRun run(Shape shape, String form, Runnable hook, Options o, List<String> f) throws Exception {
        long raised = RAISED.get();
        StateRun r = runState(shape.name() + " " + form + " " + mode(o), shape.with(hook), o);
        if (hook != NONE && RAISED.get() == raised) {
            f.add(r.label() + ": raised no memory event");
        }
        return r;
    }

    /**
     * Runs both forms and compares them, also in the bodies left to the runtime's reset and the scheduler's error
     * lines.
     *
     * @param left the derived number of bodies each form leaves to the reset
     * @return the plain run
     */
    static StateRun pair(Shape shape, Options o, int left, List<String> f) throws Exception {
        int dead = WATCH.count();
        int before = settledStale();
        StateRun plain = run(shape, "plain", NONE, o, f);
        int plainLeft = staleSince(before, left);
        before = settledStale();
        StateRun touched = run(shape, "touched", SOME, o, f);
        int touchedLeft = staleSince(before, left);
        same(plain, touched, f);
        if (plainLeft != left || touchedLeft != left) {
            f.add(touched.label() + ": bodies left over " + touchedLeft + ", plain " + plainLeft + ", derived " + left);
        }
        if (!WATCH.since(dead).isEmpty()) {
            f.add(touched.label() + ": the scheduler logged " + WATCH.since(dead));
        }
        return plain;
    }

    // ------------------------------------------------------------------ transparency

    /**
     * Every program without an error, in every mode: the plain form has the derived numbers, and the forms with one
     * round and with 5 rounds of memory events at each place do not differ from it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void memoryEvents_changeNothing() throws Exception {
        List<String> f = new ArrayList<>();
        for (Derived d : derived()) {
            for (Options o : MODES) {
                StateRun plain = pair(d.shape(), o, 0, f);
                int right = (d.blocked() ? plain.blocked() : plain.complete()).size();
                int wrong = (d.blocked() ? plain.complete() : plain.blocked()).size();
                if (plain.status() != Search.Status.COMPLETE || right != d.graphs() || wrong != 0
                        || plain.keys().size() != d.graphs()) {
                    f.add(plain.label() + ": derived " + d.graphs() + " graphs and terminal states, blocked="
                            + d.blocked() + "; " + plain.describe());
                }
                Search q = plain.s().search();
                long paths = d.blocked() ? q.blockedTerminals() : q.completeTerminals();
                if (o.granularity() == Granularity.BIG_STEP && o.store() == Store.OFF && paths != d.paths()) {
                    f.add(plain.label() + ": derived " + d.paths() + " paths; " + plain.describe());
                }
                same(plain, run(d.shape(), "touched often", many(5), o, f), f);
            }
        }
        report(f);
    }

    /**
     * p chooses one of 2 and sends the index to main, which receives it: 2 graphs. The only decisions of the big steps
     * are the choice and the delivery after it: 2 paths. Small enough to run every interleaving of its steps.
     */
    static Derived small() {
        return new Derived(new Shape("one process and main", hook -> main(hook, () -> {
            Tid self = MpProcess.self();
            MpProcess.Handle p = spawn("p", hook, () -> {
                int i = Nondet.chooseIndex(2);
                hook.run();
                Channel.send(P2P, self, new Msg(i));
            });
            hook.run();
            Channel.recv(P2P);
            await(hook, p);
        })), false, 2, 2);
    }

    /**
     * The two combinations of granularity and store that the other tests leave out. Big steps with keys of the finer
     * identity run every program: the derived graphs and terminal states. Every step a decision and no store executes
     * every interleaving, whose number is exponential in the number of steps, so it runs only the smallest program.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void memoryEvents_changeNothingInTheOtherModes() throws Exception {
        List<String> f = new ArrayList<>();
        for (Derived d : derived()) {
            StateRun plain = pair(d.shape(), options(Granularity.BIG_STEP, Store.FINE), 0, f);
            int right = (d.blocked() ? plain.blocked() : plain.complete()).size();
            if (plain.status() != Search.Status.COMPLETE || right != d.graphs() || plain.keys().size() != d.graphs()) {
                f.add(plain.label() + ": derived " + d.graphs() + " graphs and terminal states; " + plain.describe());
            }
        }
        Derived d = small();
        for (Granularity g : Granularity.values()) {
            StateRun plain = pair(d.shape(), options(g, Store.OFF), 0, f);
            if (plain.status() != Search.Status.COMPLETE || plain.complete().size() != d.graphs()
                    || !plain.blocked().isEmpty() || plain.keys().size() != d.graphs()) {
                f.add(plain.label() + ": derived 2 graphs and terminal states; " + plain.describe());
            }
            if (g == Granularity.BIG_STEP && plain.s().search().completeTerminals() != d.paths()) {
                f.add(plain.label() + ": derived " + d.paths() + " paths; " + plain.describe());
            }
        }
        report(f);
    }

    /**
     * A hook that does nothing except at its call number {@code place} (from 0, counted over the whole run), where it
     * runs a static initialiser as instrumented code reports it: the start event and the end event, which do not pause
     * the task, around accesses to memory. A class is initialised once, so no later iteration sees the events.
     */
    private static Runnable initialiserAt(int place, AtomicLong calls) {
        return () -> {
            if (calls.getAndIncrement() == place) {
                JmcRuntimeUtils.startStaticInitEventWithoutYield();
                access();
                JmcRuntimeUtils.endStaticInitEventWithoutYield();
            }
        };
    }

    /**
     * A class initialised at any place of the first iteration, in main or in a process, changes nothing, although the
     * later iterations repeat that iteration's decisions without its events: no number differs from the plain
     * program, and the run does not end as a program that behaves differently when repeated. The places are all calls
     * of the hook in the first iteration, counted in a run of its own; for the {@code cd} program the
     * first iteration is the one ended for the restart with clocks, so some of its places are met while it is ended.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void staticInitialiser_inTheFirstIterationOnly_changesNothing() throws Exception {
        List<String> f = new ArrayList<>();
        for (Derived d : List.of(twoSenders(P2P), causal())) {
            for (Options o : MODES) {
                StateRun plain = run(d.shape(), "plain", NONE, o, f);
                // The number of hook calls of the first iteration: main's body is entered once per iteration.
                AtomicLong all = new AtomicLong();
                AtomicLong first = new AtomicLong(-1);
                AtomicLong entered = new AtomicLong();
                Runnable counting = d.shape().with(all::incrementAndGet);
                runState(d.shape().name() + " counting " + mode(o), () -> {
                    if (entered.getAndIncrement() == 1) {
                        first.set(all.get());
                    }
                    counting.run();
                }, o);
                if (first.get() < 1) {
                    f.add(plain.label() + ": no second iteration to count the places of the first");
                }
                for (int place = 0; place < first.get(); place++) {
                    Runnable hook = initialiserAt(place, new AtomicLong());
                    same(plain, run(d.shape(), "initialiser at " + place, hook, o, f), f);
                }
            }
        }
        report(f);
    }

    /**
     * The smallest budget of eager steps with which the plain program completes is enough for 500 rounds (2000
     * events) at each place, and the budget below it stops both forms at the same place: resuming a task after a
     * memory event is not an eager step.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void memoryEvents_areNotEagerSteps() throws Exception {
        List<String> f = new ArrayList<>();
        Shape shape = twoSenders(P2P).shape();
        for (Store s : List.of(Store.OFF, Store.VALUE)) {
            int budget = 1;
            StateRun below = null;
            StateRun plain = run(shape, "plain, budget 1", NONE, eager(s, 1), f);
            while (plain.status() != Search.Status.COMPLETE && budget < 100) {
                budget++;
                below = plain;
                plain = run(shape, "plain, budget " + budget, NONE, eager(s, budget), f);
            }
            if (plain.status() != Search.Status.COMPLETE || below == null) {
                f.add(s + ": no smallest budget between 2 and 100; " + plain.describe());
                continue;
            }
            same(plain, run(shape, "touched, budget " + budget, many(500), eager(s, budget), f), f);
            same(below, run(shape, "touched, budget " + (budget - 1), many(500), eager(s, budget - 1), f), f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ iterations that are ended

    /**
     * Iterations stopped by a budget at every early place, so that memory events come up in tasks that are being
     * unwound: every depth from 1 to 12 with every step a decision, every eager budget from 1 to 12 with big steps.
     * Both forms stop at the same place, and no body is left over: a process is always unwound before main.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void memoryEvents_whileBoundEndsIteration() throws Exception {
        List<String> f = new ArrayList<>();
        for (Derived d : List.of(twoSenders(CommunicationModel.MBOX), causal(), daemon(), blocked())) {
            for (int n = 1; n <= 12; n++) {
                Shape s = new Shape(d.shape().name() + ", bound " + n, d.shape().body());
                pair(s, depth(Store.FINE, n), 0, f);
                pair(s, eager(Store.OFF, n), 0, f);
            }
        }
        report(f);
    }

    /**
     * p chooses one of 2 and fails on index 1 while r waits for a message that never comes and main awaits r. The
     * failure ends the iteration, and r and main raise memory events while they are unwound. r is task 2, p task 3.
     */
    static Shape failsBesideParked() {
        return new Shape("process fails beside a parked one", hook -> main(hook, () -> {
            MpProcess.Handle r = spawn("r", hook, () -> Channel.recv(P2P));
            MpProcess.Handle p = spawn("p", hook, () -> {
                int i = Nondet.chooseIndex(2);
                hook.run();
                if (i == 1) {
                    throw new AssertionError("boom");
                }
            });
            await(hook, r, p);
        }));
    }

    /**
     * q sends itself a {@code cd} message and fails. The send ends the iteration for the restart with clocks, so the
     * failure, with memory events before it, comes up while the iteration is ended. q is task 2.
     */
    static Shape failsWhileEnding() {
        return new Shape("process fails while the iteration is ended", hook -> main(hook, () -> {
            MpProcess.Handle q = spawn("q", hook, () -> {
                Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1));
                hook.run();
                throw new AssertionError("late boom");
            });
            await(hook, q);
        }));
    }

    /**
     * r fails if it reads 2 first; s1 sends 1, s2 sends 2. r is task 2, s1 task 3, s2 task 4.
     */
    static Shape failsOnOrder(CommunicationModel m) {
        return new Shape("receiver fails on one order " + m, hook -> main(hook, () -> {
            MpProcess.Handle r = spawn("r", hook, () -> {
                MpMessage a = Channel.recv(m);
                hook.run();
                if (a.equals(new Msg(2))) {
                    throw new AssertionError("read 2 first");
                }
                Channel.recv(m);
            });
            MpProcess.Handle s1 = spawn("s1", hook, () -> Channel.send(m, r.tid(), new Msg(1)));
            MpProcess.Handle s2 = spawn("s2", hook, () -> Channel.send(m, r.tid(), new Msg(2)));
            await(hook, r, s1, s2);
        }));
    }

    /**
     * Both forms fail with the derived message, on the same path, and the path of each form replays to the error in
     * both. With big steps the path is derived: it holds only choices, emissions and deliveries. No body is left
     * over, because main is told of the failure last.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void errorWithMemoryEvents_isTheSameAndReplays() throws Exception {
        record Failing(Shape shape, String message, List<Decision> path) {}

        List<String> f = new ArrayList<>();
        String failure = " failed: java.lang.AssertionError: ";
        for (Failing e : List.of(
                new Failing(failsBesideParked(), "process 3" + failure + "boom", List.of(Decision.choose(3, 1))),
                new Failing(failsWhileEnding(), "process 2" + failure + "late boom", List.of()),
                new Failing(failsOnOrder(P2P), "process 2" + failure + "read 2 first",
                        List.of(Decision.deliver(2, 4, 0))),
                new Failing(failsOnOrder(CommunicationModel.MBOX), "process 2" + failure + "read 2 first",
                        List.of(Decision.emit(4), Decision.deliver(2, 4, 0))))) {
            for (Options o : MODES) {
                StateRun plain = pair(e.shape(), o, 0, f);
                List<Decision> path = o.granularity() == Granularity.BIG_STEP ? e.path() : null;
                // The plain search's path replayed on the program with memory events.
                f.addAll(expectError(plain, e.shape().with(SOME), false, o, e.message(), path));
                // The path of the program with memory events replayed on itself and on the plain program.
                StateRun touched = run(e.shape(), "touched again", SOME, o, f);
                f.addAll(expectError(touched, e.shape().with(SOME), false, o, e.message(), path));
                f.addAll(expectError(touched, e.shape().with(NONE), false, o, e.message(), path));
            }
        }
        report(f);
    }

    /**
     * Main chooses and fails while x is at a receive nothing answers. Main itself ends the iteration, so x is left to
     * the runtime's reset: with big steps x is inside its body, which ends as left over (1 body); with every step a
     * decision main runs first and x has not entered its body (0 bodies). A memory event that x's {@code finally}
     * block then attempts belongs to an iteration that is over and must not reach the next one.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mainFails_leftOverBodyWithMemoryEvents() throws Exception {
        List<String> f = new ArrayList<>();
        Shape shape = new Shape("main fails beside a parked process", hook -> main(hook, () -> {
            spawn("x", hook, () -> Channel.recv(P2P));
            hook.run();
            Nondet.chooseIndex(2);
            hook.run();
            throw new AssertionError("main failure");
        }));
        MpThread.setStaleWaitMillis(200);
        try {
            for (Options o : MODES) {
                StateRun plain = pair(shape, o, o.granularity() == Granularity.BIG_STEP ? 1 : 0, f);
                if (plain.status() != Search.Status.ERROR
                        || !String.valueOf(plain.s().errorMessage()).contains("main failure")) {
                    f.add(plain.label() + ": expected main's failure; " + plain.describe());
                }
                Derived next = twoSenders(P2P);
                StateRun after = run(next.shape(), "touched, after " + shape.name(), SOME, o, f);
                if (after.status() != Search.Status.COMPLETE || after.complete().size() != next.graphs()) {
                    f.add(after.label() + ": the next run is disturbed; " + after.describe());
                }
            }
        } finally {
            MpThread.setStaleWaitMillis(MpThread.DEFAULT_STALE_WAIT_MILLIS);
        }
        report(f);
    }

    // ------------------------------------------------------------------ what is still refused

    /** The message that refuses an event of task {@code task}. */
    private static String refused(long task, JmcRuntimeEvent.Type type) {
        return "task " + task + " raised " + type + ", which is not an event of the message-passing API; mp-state runs"
                + " programs whose processes communicate only through that API";
    }

    private static void lock() {
        JmcRuntimeUtils.fairBlockingLockAcquireEvent(OWNER, "lock", null, "Ljava/lang/Object;", new Object());
    }

    /** A lock event among memory events is refused, raised by main (task 1) or by a process (task 2). */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void lockEvent_isRefused() throws Exception {
        List<String> f = new ArrayList<>();
        Shape byMain = new Shape("main locks", hook -> main(hook, StateMemoryEventTest::lock));
        Shape byProcess = new Shape("process locks", hook -> main(hook,
                () -> await(hook, spawn("p", hook, StateMemoryEventTest::lock))));
        for (Options o : MODES) {
            for (Shape s : List.of(byMain, byProcess)) {
                StateRun r = run(s, "touched", SOME, o, f);
                String message = String.valueOf(r.s().errorMessage());
                if (r.status() != Search.Status.ERROR || r.thrown() == null
                        || !message.equals(refused(s == byMain ? 1 : 2,
                                JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT))) {
                    f.add(r.label() + ": the lock event is not refused; " + r.describe());
                }
            }
        }
        report(f);
    }

    /** The wait events attempted so far, by all runs. */
    private static final AtomicLong WAITS = new AtomicLong();

    /** Raises the event of {@code Object.wait()}, which the task tracker answers by taking the task off its list. */
    private static void waitEvent() {
        WAITS.incrementAndGet();
        JmcRuntime.updateEventAndYield(new JmcRuntimeEvent.Builder()
                .type(JmcRuntimeEvent.Type.WAIT_EVENT)
                .taskId(JmcRuntime.currentTask())
                .param("object", new Object())
                .param("timeout", 0L)
                .build());
    }

    /**
     * A wait event is refused, and the program still ends: the task that raised it goes on to its {@code finally}
     * block, whose memory events pause it, so it must still be known as a task that can run. Otherwise it is never
     * resumed, main waits for it for ever, and the method ends by its timeout. In the last two programs the task first
     * sends a {@code cd} message: in the first iteration the event comes up while that iteration is ended for the
     * restart with clocks, where it only stops its task, and it is refused in the iteration after it. The error is
     * derived in every mode, and its path replays to it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void waitEvent_isRefusedAndTheRunEnds() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable afterCd = () -> {
            Channel.send(CommunicationModel.CD, MpProcess.self(), new Msg(1));
            waitEvent();
        };
        for (boolean cd : List.of(false, true)) {
            Runnable body = cd ? afterCd : StateMemoryEventTest::waitEvent;
            String suffix = cd ? " after a cd send" : "";
            Shape byMain = new Shape("main waits" + suffix, hook -> main(hook, body));
            Shape byProcess = new Shape("process waits" + suffix,
                    hook -> main(hook, () -> await(hook, spawn("p", hook, body))));
            for (Options o : MODES) {
                for (Shape s : List.of(byMain, byProcess)) {
                    long waits = WAITS.get();
                    StateRun r = run(s, "touched", SOME, o, f);
                    // Without cd the first iteration is refused; with cd the second one is.
                    if (WAITS.get() - waits != (cd ? 2 : 1)) {
                        f.add(r.label() + ": " + (WAITS.get() - waits) + " wait events, derived " + (cd ? 2 : 1));
                    }
                    if (r.thrown() == null) {
                        f.add(r.label() + ": the check passed");
                    }
                    String message = refused(s == byMain ? 1 : 2, JmcRuntimeEvent.Type.WAIT_EVENT);
                    f.addAll(expectError(r, s.with(SOME), false, o, message, null));
                }
            }
        }
        report(f);
    }

    /**
     * A wait event that comes up only while an iteration is ended is no error: it stops its task. With every step a
     * decision and paths of length 1, the one decision runs main until p has started and main pauses. The iteration
     * is then ended, and p enters its body there: 1 wait event, BOUNDED, no error. With paths long enough p's step is a
     * decision and the event is refused.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void waitEventWhileEnding_stopsItsTask() throws Exception {
        List<String> f = new ArrayList<>();
        Shape shape = new Shape("process waits",
                hook -> main(hook, () -> await(hook, spawn("p", hook, StateMemoryEventTest::waitEvent))));
        long waits = WAITS.get();
        StateRun bounded = run(shape, "touched, depth 1", SOME, depth(Store.FINE, 1), f);
        if (bounded.status() != Search.Status.BOUNDED || bounded.thrown() != null
                || bounded.s().errorMessage() != null || WAITS.get() - waits != 1) {
            f.add(bounded.label() + ": derived BOUNDED, no error, 1 wait event; got " + (WAITS.get() - waits) + "; "
                    + bounded.describe());
        }
        Options deep = depth(Store.FINE, 100);
        f.addAll(expectError(run(shape, "touched, depth 100", SOME, deep, f), shape.with(SOME), false, deep,
                refused(2, JmcRuntimeEvent.Type.WAIT_EVENT), null));
        report(f);
    }

    /**
     * A guard is evaluated on the scheduler's thread, where no task is current, so a guard that reads an instrumented
     * field cannot raise its event: the read fails, and the error names the guard. It is not passed over.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void memoryEventInGuard_isError() throws Exception {
        List<String> f = new ArrayList<>();
        Shape shape = new Shape("guard reads a field", hook -> main(hook, () -> {
            MpProcess.Handle r = spawn("r", hook, () -> Channel.recv(P2P, m -> {
                JmcRuntimeUtils.readEvent(OWNER, "constant", "I", null);
                return true;
            }));
            MpProcess.Handle s = spawn("s", hook, () -> Channel.send(P2P, r.tid(), new Msg(1)));
            await(hook, r, s);
        }));
        for (Options o : MODES) {
            StateRun r = run(shape, "touched", SOME, o, f);
            if (r.status() != Search.Status.ERROR || !String.valueOf(r.s().errorMessage())
                    .startsWith("the guard of a receive of task 2 failed")) {
                f.add(r.label() + ": expected an error that names the guard; " + r.describe());
            }
        }
        report(f);
    }

    // ------------------------------------------------------------------ an access without its pause

    /**
     * An access whose event is not followed by a pause: instrumented code reports an access to an instance field
     * before it makes it, so an access through a null reference reports the event, throws, and never reaches the
     * pause. A program may catch that exception and go on with a choice. The choice is a request like any other: it
     * must be answered by the search, with each of its 2 indices, and the program must not differ from the plain one.
     * If the strategy still held main as passing over a memory event, it would resume main without an answer, and
     * {@code chooseIndex} would fail.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void accessThatThrowsBeforeItsPause_changesNothing() throws Exception {
        List<String> f = new ArrayList<>();
        Runnable failedAccess = () -> {
            JmcRuntimeUtils.readEventWithoutYield(null, OWNER, "field", "I");
            RAISED.incrementAndGet();
        };
        Shape shape = new Shape("main chooses after an access without a pause", hook -> () -> {
            hook.run();
            Nondet.chooseIndex(2);
        });
        for (Options o : MODES) {
            StateRun plain = run(shape, "plain", NONE, o, f);
            if (plain.status() != Search.Status.COMPLETE || plain.keys().size() != 2) {
                f.add(plain.label() + ": derived 2 terminal states; " + plain.describe());
            }
            same(plain, run(shape, "access without a pause", failedAccess, o, f), f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ memory shared by two processes

    /** A plain mutable object. */
    private static final class Cell {
        private int v;
    }

    /**
     * w writes a plain object that r reads, each access reported as instrumented code reports it. The strategy does
     * not see the sharing: with a store it may miss behaviour, so no number is derived. What is promised is that the
     * accesses are passed over: the search ends, and nothing is reported as an error, in every mode.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void sharedMemory_isNotReported() throws Exception {
        List<String> f = new ArrayList<>();
        Shape shape = new Shape("shared object", hook -> main(hook, () -> {
            Cell shared = new Cell();
            MpProcess.Handle r = spawn("r", hook, () -> {
                Channel.tryRecv(P2P);
                JmcRuntimeUtils.readEventWithoutYield(shared, OWNER + "$Cell", "v", "I");
                int seen = shared.v;
                JmcRuntime.yield();
                Channel.send(P2P, MpProcess.self(), new Msg(seen));
            });
            MpProcess.Handle w = spawn("w", hook, () -> {
                Channel.send(P2P, r.tid(), new Msg(7));
                JmcRuntimeUtils.writeEventWithoutYield(shared, 1, OWNER + "$Cell", "v", "I");
                shared.v = 1;
                JmcRuntime.yield();
            });
            await(hook, r, w);
        }));
        for (Options o : MODES) {
            StateRun r = run(shape, "touched", SOME, o, f);
            if (r.status() != Search.Status.COMPLETE || r.thrown() != null || r.s().errorMessage() != null) {
                f.add(r.label() + ": expected an end without an error; " + r.describe());
            }
        }
        report(f);
    }

    /** A path of the program with memory events, replayed to its end, ends complete and not in an error. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void replayWithoutAnError_completes() throws Exception {
        List<String> f = new ArrayList<>();
        Options o = MODES.get(0);
        // r (task 2) reads the message of s2 (task 4) first, then that of s1 (task 3).
        List<Decision> path = List.of(Decision.deliver(2, 4, 0), Decision.deliver(2, 3, 0));
        for (Runnable hook : List.of(NONE, SOME)) {
            StateRun r = runWith("replay of two senders" + (hook == NONE ? " plain" : " touched"),
                    new StateStrategy(o, path), twoSenders(P2P).shape().with(hook), false);
            if (r.status() != Search.Status.COMPLETE || r.complete().size() != 1 || r.thrown() != null) {
                f.add(r.label() + ": expected one complete execution; " + r.describe());
            }
        }
        report(f);
    }

    // ------------------------------------------------------------------ the line that says how the search ended

    /** A line of the log, with its level. */
    record Line(Level level, String text) {}

    /** Collects the lines that say how a search or a replay ended. */
    private static final class OutcomeLog extends AbstractAppender {
        private final List<Line> lines = Collections.synchronizedList(new ArrayList<>());

        private OutcomeLog() {
            super("state-test-outcome", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent e) {
            String text = e.getMessage().getFormattedMessage();
            if (text.startsWith("mp-state: search ") || text.startsWith("mp-state: replay of a path ")) {
                lines.add(new Line(e.getLevel(), text));
            }
        }
    }

    /** A run whose log is read. */
    interface Check {
        void run() throws Exception;
    }

    /** Runs {@code c}, which must log exactly one line about the end of its search: {@code level} and {@code text}. */
    private static void logs(String label, Level level, String text, List<String> f, Check c) throws Exception {
        OutcomeLog log = new OutcomeLog();
        log.start();
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        ctx.getConfiguration().getRootLogger().addAppender(log, Level.INFO, null);
        ctx.updateLoggers();
        try {
            c.run();
        } finally {
            ctx.getConfiguration().getRootLogger().removeAppender(log.getName());
            ctx.updateLoggers();
            log.stop();
        }
        List<Line> expected = List.of(new Line(level, text));
        List<Line> got = new ArrayList<>(log.lines);
        System.out.println("OUTCOME " + label + ": " + got);
        if (!got.equals(expected)) {
            f.add(label + ": logged " + got + ", expected " + expected);
        }
    }

    /** Runs {@code body} as main's body with a limit on the number of iterations; the check must pass. */
    private static void runLimited(StateStrategy s, Runnable body, int iterations) throws Exception {
        JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                .numIterations(iterations)
                .strategyConstructor(c -> s)
                .reportPath(Files.createTempDirectory("state-test").toString())
                .timeout(Duration.ofSeconds(250))
                .build();
        new JmcModelChecker(config).check(new JmcFunctionalTestTarget("limited to " + iterations,
                () -> MpProcess.runMain(body)));
    }

    /**
     * Every way a search can end is told by one line of the log. The program is two senders with memory events, under
     * the default options: the states are the initial one, 2 after the first delivery and 2 final ones, with 4
     * transitions between them and 2 iterations.
     *
     * <ul>
     *   <li>No limit, or a limit of 2 iterations: complete, 5 states.
     *   <li>A limit of 1 iteration: the first path only, 3 states and 2 transitions, and states left to visit.
     *   <li>A heap that is full before the second iteration: the first path only, and the line names the heap.
     *   <li>Paths of length 1: each iteration takes the first delivery and records the state after it, where the bound
     *       stops it: 3 states, 2 transitions, 2 iterations.
     *   <li>A replay of one path: 3 states, 2 transitions, 1 iteration.
     *   <li>The receiver that fails when it reads 2 first: the first iteration reads 1 first and passes (3 states, 2
     *       transitions); the second takes the other first delivery (1 more transition) and fails before the next
     *       state. The line lists that delivery.
     *   <li>Main chooses one of 2 in the first iteration and one of 3 later: the first iteration has 2 states and 1
     *       transition; the second differs from it at the first state, before a decision is taken.
     *   <li>Main takes the first answer of a choice with two and ends the check itself: 1 state, 1 transition, 1
     *       iteration, and the other answer is never tried.
     * </ul>
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endOfTheSearch_isLogged() throws Exception {
        List<String> f = new ArrayList<>();
        Options o = Options.DEFAULT;
        Runnable program = twoSenders(P2P).shape().with(SOME);
        String complete = "mp-state: search complete, every reachable state was visited: 5 states, 4 transitions,"
                + " 2 iterations";
        logs("complete", Level.INFO, complete, f, () -> runState("log complete", program, o));
        logs("complete at the limit", Level.INFO, complete, f, () -> runLimited(new StateStrategy(o), program, 2));
        logs("iterations ran out", Level.WARN, "mp-state: search NOT complete, the check ended (iterations or time ran"
                        + " out) while states were left to visit: 3 states, 2 transitions, 1 iterations", f,
                () -> runLimited(new StateStrategy(o), program, 1));
        Options shallow = new Options(o.granularity(), o.store(), false, 1, o.maxStates(), o.maxEagerSteps(), 0L);
        logs("bounded", Level.WARN, "mp-state: search NOT complete, a bound of the search or its time limit was"
                        + " reached: 3 states, 2 transitions, 2 iterations", f,
                () -> runState("log bounded", program, shallow));
        StateStrategy filled = new StateStrategy(o);
        filled.watchHeap(new HeapWatch(() -> 1000, 1000, () -> {}, 90));
        logs("heap", Level.WARN, "mp-state: search NOT complete, the heap is nearly full (0 MB of 0 MB in use after a"
                        + " collection was asked for); give the JVM more memory (-Xmx) or bound the search: 3 states,"
                        + " 2 transitions, 1 iterations", f,
                () -> runWith("log heap", filled, program, false));
        List<Decision> path = List.of(Decision.deliver(2, 4, 0), Decision.deliver(2, 3, 0));
        logs("replay", Level.INFO, "mp-state: replay of a path ended with status COMPLETE: 3 states, 2 transitions,"
                        + " 1 iterations", f,
                () -> runWith("log replay", new StateStrategy(o, path), program, false));
        logs("error", Level.INFO, "mp-state: search ended at an error after 3 states, 3 transitions, 2 iterations;"
                        + " decisions that lead to it: " + List.of(Decision.deliver(2, 4, 0)), f,
                () -> runState("log error", failsOnOrder(P2P).with(SOME), o));
        AtomicLong runs = new AtomicLong();
        logs("not deterministic", Level.WARN, "mp-state: search NOT complete, the program behaved differently when an"
                        + " execution was repeated: 2 states, 1 transitions, 2 iterations", f,
                () -> runState("log drift", () -> Nondet.chooseIndex(runs.getAndIncrement() == 0 ? 2 : 3), o));
        logs("ended by the program", Level.WARN, "mp-state: search NOT complete, the program ended the check itself:"
                        + " 1 states, 1 transitions, 1 iterations", f,
                () -> runStateRaw("log halt", () -> MpProcess.runMain(() -> {
                    Nondet.chooseIndex(2);
                    throw HaltCheckerException.ok();
                }), o));
        report(f);
    }
}
