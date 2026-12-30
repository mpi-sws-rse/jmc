package org.mpi_sws.jmc.mp.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Ck;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Program;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointRecorder.Entry;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.fixtures.export.J1Fixture.V;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.CheckpointAware;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@code MpProcess.checkpoint} with a strategy that obeys the contract of {@code CheckpointAware}
 * ({@link LatchingRecorder}), and the commit-2 cases of plan/ind/cav/DESIGN-A.md 10.3 about wrapping and stop-all mode.
 * Derived from Revision 6, 2.1 to 2.4 and 10.3.
 *
 * <p>Expected of a call during an evaluation (D14), on whatever thread: the refusal is recorded when the exception
 * reaches the program, there is no event, and the run fails, also if the program swallows the exception. Each failing
 * run here has one iteration, the case in which the checker is about to report the exhausted budget as success.
 * Expected of a state without a key (D7): the call returns, and the run fails.
 */
class CheckpointContractTest {

    private static final String REPORT = "build/test-results/checkpoint-contract";
    private static final String REFUSED = "HaltExecutionException: checkpoint inside a guard";
    private static final long SEED = 7L;

    private static JmcModelCheckerReport check(SchedulingStrategy s, int iterations, Runnable body)
            throws JmcCheckerException {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random")
                .strategyConstructor(c -> s).numIterations(iterations).seed(SEED).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("checkpoint-contract", body::run));
    }

    private static String text(Throwable t) {
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    /** What one call did: "returned", or the exception, which is swallowed. */
    private static String call(Object state) {
        try {
            MpProcess.checkpoint(state);
            return "returned";
        } catch (Throwable t) {
            return text(t);
        }
    }

    /** The run fails, and with the refusal that the strategy recorded, not with the program's exception. */
    private static void assertFailsWith(String refusal, LatchingRecorder s, Runnable body) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(s, 1, body));
        assertEquals(refusal, s.refusal(), "the recorded refusal");
        assertTrue(String.valueOf(e.getMessage()).contains(refusal), "the run's failure: " + e);
    }

    // ------------------------------------------------------------------ a swallowed refusal

    /**
     * Every call of the program is refused and swallowed. The program reaches its end, with as many calls as in the
     * control, where nothing is refused and the run succeeds; the run fails all the same.
     */
    @Test
    void swallowedByTheProgram_runFails() throws Exception {
        Program p = CheckpointPrograms.nondet();
        List<String> kept = new ArrayList<>();
        LatchingRecorder control = new LatchingRecorder(true, SEED, REPORT);
        assertEquals(1, check(control, 1, () -> p.body().run(() -> kept.add(call("s")))).getTotalIterations());
        assertNull(control.refusal(), "control: nothing refused");
        assertEquals(Collections.nCopies(kept.size(), "returned"), kept, "control: the calls");

        List<String> outcomes = new ArrayList<>();
        LatchingRecorder s = new LatchingRecorder(true, SEED, REPORT) {
            @Override
            protected boolean evaluating() {
                return true;
            }
        };
        assertFailsWith(LatchingRecorder.CALL, s, () -> p.body().run(() -> outcomes.add(call("s"))));
        assertTrue(kept.size() > 1, "calls were made");
        assertEquals(Collections.nCopies(kept.size(), REFUSED), outcomes, "the calls");
        assertEquals(0, s.checkpoints().size(), "events");
    }

    // ------------------------------------------------------------------ evaluations on each kind of thread

    private enum Where { RECEIVER, SENDER, SCHEDULER, CHECK }

    /**
     * One evaluation that calls checkpoint, on the given kind of thread. RECEIVER and SENDER: {@link #probe} is the
     * guard of the only receive. The schedule makes the message wait for the request (main first, then the highest id:
     * the sender), or the request for the message (lowest id first: main, the receiver). SCHEDULER and CHECK: mp-random
     * evaluates no guard there, so the strategy evaluates the probe itself, in its first {@code nextTask()} and at the
     * reset, and like an engine it lets no exception of it escape.
     */
    private static final class Probing extends LatchingRecorder {
        private final Where where;
        private final boolean swallow;
        private final Thread check = Thread.currentThread();
        private final List<String> outcomes = new ArrayList<>();
        private final List<String> recorded = new ArrayList<>();
        private final List<Thread> evaluators = new ArrayList<>();
        private Thread receiver;
        private Thread sender;
        private Thread scheduler;

        Probing(Where where, boolean swallow, boolean uses) {
            super(uses, SEED, REPORT);
            this.where = where;
            this.swallow = swallow;
        }

        boolean probe(MpMessage m) {
            evaluators.add(Thread.currentThread());
            try {
                MpProcess.checkpoint("evaluated");
                outcomes.add("returned");
            } catch (Throwable t) {
                recorded.add(String.valueOf(refusal()));
                outcomes.add(text(t));
                if (!swallow) {
                    throw t;
                }
            }
            return true;
        }

        private void probeHere() {
            try {
                evaluate(this::probe, null);
            } catch (Throwable t) {
                // As an engine does. No assertion here: an error would end the scheduler thread and hang the run.
            }
        }

        void program() {
            boolean guard = where == Where.RECEIVER || where == Where.SENDER;
            CheckpointPrograms.nsr(1, guard ? this::probe : m -> true).body().run(CheckpointPrograms.off());
        }

        Thread expected() {
            return switch (where) {
                case RECEIVER -> receiver;
                case SENDER -> sender;
                case SCHEDULER -> scheduler;
                case CHECK -> check;
            };
        }

        @Override
        protected long chooseTask(List<Long> runnable) {
            boolean lowest = where == Where.SENDER || runnable.contains(1L);
            return lowest ? Collections.min(runnable) : Collections.max(runnable);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            if (event.getType() == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT) {
                receiver = Thread.currentThread();
            } else if (event.getType() == JmcRuntimeEvent.Type.MP_SEND_EVENT) {
                sender = Thread.currentThread();
            }
            super.updateEvent(event);
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            if (scheduler == null) {
                scheduler = Thread.currentThread();
                if (where == Where.SCHEDULER) {
                    probeHere();
                }
            }
            return super.nextTask();
        }

        @Override
        protected void atReset() {
            if (where == Where.CHECK) {
                probeHere();
            }
        }
    }

    private static void assertEvaluatedAsPlanned(Probing s) {
        assertTrue(s.evaluators.size() > 0, "the probe was evaluated");
        assertTrue(s.expected() != null && s.evaluators.stream().allMatch(t -> t == s.expected()),
                "evaluated on the thread " + s.where);
        assertEquals(0, s.checkpoints().size(), "events");
    }

    private static void refusedOn(Where where) throws Exception {
        for (boolean swallow : List.of(true, false)) {
            Probing s = new Probing(where, swallow, true);
            if (swallow) {
                assertFailsWith(LatchingRecorder.CALL, s, s::program);
            } else {
                // The guard's own exception may end the run first; it fails in any case.
                assertThrows(JmcCheckerException.class, () -> check(s, 1, s::program));
                assertEquals(LatchingRecorder.CALL, s.refusal(), "the recorded refusal");
            }
            assertEvaluatedAsPlanned(s);
            int n = s.evaluators.size();
            assertEquals(Collections.nCopies(n, REFUSED), s.outcomes, "the calls, swallowed: " + swallow);
            assertEquals(Collections.nCopies(n, LatchingRecorder.CALL), s.recorded, "recorded before the throw");
        }
        Probing off = new Probing(where, true, false);
        assertEquals(1, check(off, 1, off::program).getTotalIterations(), "mode off: the run succeeds");
        assertEvaluatedAsPlanned(off);
        assertEquals(Collections.nCopies(off.evaluators.size(), "returned"), off.outcomes, "mode off: the calls");
        assertEquals(0, off.asks().size(), "mode off: questions");
        assertNull(off.refusal(), "mode off: refusal");
    }

    @Test
    void guardOnTheReceiversThread_runFails() throws Exception {
        refusedOn(Where.RECEIVER);
    }

    @Test
    void guardOnTheSendersThread_runFails() throws Exception {
        refusedOn(Where.SENDER);
    }

    @Test
    void evaluationOnTheSchedulerThread_runFails() throws Exception {
        refusedOn(Where.SCHEDULER);
    }

    @Test
    void evaluationOnTheCheckThread_runFails() throws Exception {
        refusedOn(Where.CHECK);
    }

    // ------------------------------------------------------------------ key operations

    /** A state whose {@code hashCode} or {@code equals} calls checkpoint. */
    private static final class Calling {
        private final boolean inHash;
        private final boolean swallow;
        private final List<String> outcomes;

        Calling(boolean inHash, boolean swallow, List<String> outcomes) {
            this.inHash = inHash;
            this.swallow = swallow;
            this.outcomes = outcomes;
        }

        private void nested() {
            try {
                MpProcess.checkpoint("nested");
                outcomes.add("returned");
            } catch (Throwable t) {
                outcomes.add(text(t));
                if (!swallow) {
                    throw t;
                }
            }
        }

        @Override
        public int hashCode() {
            if (inHash) {
                nested();
            }
            return 1;
        }

        @Override
        public boolean equals(Object o) {
            if (!inHash) {
                nested();
            }
            return o instanceof Calling;
        }
    }

    /**
     * The strategy makes a key of each state ({@code hashCode}) and compares it with the one before ({@code equals}).
     * Two declarations by a process. The nested call is refused; the outer calls return, also if the state lets the
     * nested exception escape into the strategy; both outer events arrive, no nested one; the run fails.
     */
    private static void refusedInKeyOperation(boolean inHash) {
        for (boolean swallow : List.of(true, false)) {
            List<String> nested = new ArrayList<>();
            List<String> outer = new ArrayList<>();
            LatchingRecorder s = new LatchingRecorder(true, SEED, REPORT);
            assertFailsWith(LatchingRecorder.CALL, s, () -> MpProcess.spawn("p", () -> {
                outer.add(call(new Calling(inHash, swallow, nested)));
                outer.add(call(new Calling(inHash, swallow, nested)));
            }).await());
            assertEquals(List.of(REFUSED), nested, "the nested call; after a refusal no further key is taken");
            assertEquals(List.of("returned", "returned"), outer, "the outer calls");
            assertEquals(2, s.checkpoints().size(), "events: the outer calls");
        }
    }

    @Test
    void callInHashCode_runFails() {
        refusedInKeyOperation(true);
    }

    @Test
    void callInEquals_runFails() {
        refusedInKeyOperation(false);
    }

    /** A state whose {@code hashCode} fails: the strategy finds no key. */
    private static final class Keyless {
        @Override
        public int hashCode() {
            throw new IllegalArgumentException("no hash code");
        }

        @Override
        public boolean equals(Object o) {
            return this == o;
        }
    }

    /** D7: every call returns, by main and by a process, the one without a key and the later ones; the run fails. */
    @Test
    void stateWithoutKey_callReturns_runFails() {
        List<String> outcomes = new ArrayList<>();
        LatchingRecorder s = new LatchingRecorder(true, SEED, REPORT);
        assertFailsWith(LatchingRecorder.NO_KEY, s, () -> {
            outcomes.add(call("with a key"));
            MpProcess.spawn("p", () -> outcomes.add(call(new Keyless()))).await();
            outcomes.add(call("later"));
        });
        assertEquals(List.of("returned", "returned", "returned"), outcomes, "the calls");
        assertEquals(3, s.checkpoints().size(), "events");
    }

    // ------------------------------------------------------------------ characterisations

    /** Stops all tasks once, at the first choice after it was armed. */
    private static final class StopOnce extends CheckpointRecorder {
        private volatile boolean armed;
        private volatile boolean stopped;

        StopOnce() {
            super(true, SEED, REPORT);
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            if (armed && !stopped) {
                stopped = true;
                return SchedulingChoice.blockExecution();
            }
            return super.nextTask();
        }

        /**
         * mp-random is not made for stop-all mode: the end of the stopped process (task 2) is dropped too, and the
         * reset would refuse the iteration for a live process. So its end is reported here.
         */
        @Override
        public void resetIteration(int iteration) {
            if (iteration == 0) {
                updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.FINISH_EVENT).taskId(2L).build());
            }
            super.resetIteration(iteration);
        }
    }

    /** One process receives one message and passes {@code ck} in its {@code finally}; it is stopped in iteration 0. */
    private static StopOnce stopAll(Ck ck) throws Exception {
        StopOnce s = new StopOnce();
        JmcModelCheckerReport r = check(s, 1, () -> {
            MpProcess.Handle p = MpProcess.spawn("p", () -> {
                try {
                    s.armed = true;
                    Channel.recv(CommunicationModel.P2P);
                } finally {
                    ck.at();
                }
            });
            Channel.send(CommunicationModel.P2P, p.tid(), new V(1));
            p.await();
        });
        assertTrue(s.stopped, "the execution was stopped");
        assertEquals(2, r.getTotalIterations(), "the stopped iteration and its repetition");
        return s;
    }

    /**
     * CHARACTERISATION of stop-all mode (DESIGN-A 2.1): the scheduler drops every event while it stops the tasks. By
     * hand: {@code blockExecution()} stops the highest task, the process, in its receive; its {@code finally} calls
     * checkpoint while the mode is on; the call returns and its event is dropped. Main is stopped, the checker repeats
     * the iteration, and there the call gives its event. The rest of the log is that of the run without calls.
     */
    @Test
    void characterisation_stopAll_eventDropped() throws Exception {
        List<String> outcomes = new ArrayList<>();
        StopOnce s = stopAll(() -> outcomes.add(call("call " + outcomes.size())));
        assertEquals(List.of("returned", "returned"), outcomes, "the calls");
        assertEquals(List.of("call 1"), s.checkpoints().stream().map(Entry::state).toList(), "states received");
        StopOnce plain = stopAll(CheckpointPrograms.off());
        assertEquals(plain.log().stream().map(Entry::text).toList(),
                s.log().stream().filter(e -> !e.isCheckpoint()).map(Entry::text).toList(), "the rest of the log");
    }

    /** Two threads and main, no message: the wrapper's simulator refuses the events of message passing. */
    private static void threads(Ck ck) {
        ck.at();
        JmcThread a = new JmcThread(ck::at);
        JmcThread b = new JmcThread(ck::at);
        a.start();
        ck.at();
        b.start();
        ck.at();
        try {
            a.join1();
            b.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        ck.at();
    }

    private static List<String> wrapped(CheckpointRecorder inner, Ck ck) throws Exception {
        MeasureGraphCoverageStrategy w = new MeasureGraphCoverageStrategy(inner, MeasureGraphCoverageStrategyConfig
                .builder().recordPath(REPORT + "-coverage").recordPerIteration().build());
        JmcModelCheckerReport r = check(w, 5, () -> threads(ck));
        assertSame(w, JmcRuntime.strategy(), "the runtime sees the wrapper");
        assertFalse((Object) w instanceof CheckpointAware, "the wrapper uses checkpoints");
        assertEquals(5, r.getTotalIterations(), "iterations");
        return inner.log().stream().map(Entry::text).toList();
    }

    /**
     * CHARACTERISATION of the wrapper (DESIGN-A 2.3): {@code MeasureGraphCoverageStrategy} is not
     * {@code CheckpointAware}, so checkpoints are silently off, whatever it wraps. The wrapped strategy uses them: run
     * without the wrapper, the control, it gets one event for each of the 6 calls per iteration. Wrapped, it is not
     * asked, gets none, and its log is that of the run without calls.
     */
    @Test
    void characterisation_coverageWrapper_checkpointsOff() throws Exception {
        List<String> outcomes = new ArrayList<>();
        Ck ck = () -> outcomes.add(call("s"));
        CheckpointRecorder bare = new CheckpointRecorder(true, SEED, REPORT);
        check(bare, 5, () -> threads(ck));
        assertEquals(30, bare.checkpoints().size(), "control: events without the wrapper");
        outcomes.clear();
        CheckpointRecorder inner = new CheckpointRecorder(true, SEED, REPORT);
        List<String> with = wrapped(inner, ck);
        assertEquals(Collections.nCopies(30, "returned"), outcomes, "the calls");
        assertEquals(0, inner.checkpoints().size(), "events");
        assertEquals(0, inner.asks().size(), "questions");
        assertEquals(wrapped(new CheckpointRecorder(true, SEED, REPORT), CheckpointPrograms.off()), with, "the log");
    }
}
