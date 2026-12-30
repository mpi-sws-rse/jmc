package org.mpi_sws.jmc.mp.checkpoint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Ck;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointPrograms.Program;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointRecorder.Ask;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointRecorder.Entry;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

import java.util.ArrayList;
import java.util.List;

/**
 * The refusal of a call made while program code is evaluated for the strategy (plan/ind/cav/DESIGN-A.md Revision 5,
 * 2.1 step 2 and D14). Derived from that text before the changed implementation was read.
 *
 * <p>Expected, for a strategy that uses checkpoints: each call asks {@code refuseCallInEvaluation()} once, on the
 * calling thread, before any task lookup, before the stale check (CheckpointStaleTest) and before the event.
 * <ul>
 *   <li>Answer true: {@code HaltExecutionException} "checkpoint inside a guard", no event, no yield.
 *   <li>Answer false: one event, as without the question.
 * </ul>
 * With {@code usesCheckpoints()} false it is not asked. Under a strategy that is not {@code CheckpointAware} there is
 * no method to ask; {@link CheckpointNoEffectTest} covers the call.
 *
 * <p>TRANSPORT ONLY: the strategies here answer the question and record no refusal, so a run in which the program
 * swallows the exception ends normally. That is not the contract of a real strategy ("the run cannot end with a success
 * verdict"); {@link CheckpointContractTest} tests it with a strategy that obeys it.
 */
class CheckpointRefusalTest {

    private static final String REPORT = "build/test-results/checkpoint-refusal";
    private static final String REFUSED = "checkpoint inside a guard";
    private static final int N = 50;
    private static final long SEED = 7L;

    /** Refuses every call. */
    private static final class Refusing extends CheckpointRecorder {
        Refusing(boolean uses) {
            super(uses, SEED, REPORT);
        }

        @Override
        protected boolean evaluating() {
            return true;
        }
    }

    /** Refuses exactly the calls made inside an evaluation. */
    private static class GuardAware extends EvaluationRecorder {
        GuardAware() {
            super(true, SEED, REPORT);
        }
    }

    private static void run(CheckpointRecorder s, int iterations, Runnable body) throws Exception {
        assertEquals(iterations, new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random")
                .strategyConstructor(c -> s).numIterations(iterations).seed(SEED).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("checkpoint-refusal", body::run)).getTotalIterations(),
                "iterations");
    }

    private static List<String> texts(CheckpointRecorder s) {
        return s.log().stream().map(Entry::text).toList();
    }

    /** What one call did: "returned", or the exception's class and message. */
    private static String call(Object state) {
        try {
            MpProcess.checkpoint(state);
            return "returned";
        } catch (RuntimeException | Error e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private static void assertRefused(String outcome) {
        assertTrue(outcome.startsWith("HaltExecutionException: ") && outcome.contains(REFUSED), outcome);
    }

    /**
     * Transport only: refused at every position of main and of the processes, exceptions swallowed. No event and no
     * yield: the log is the plain one. The normal end of the run is due to the fixture, which records no refusal.
     */
    @Test
    void refused_exceptionAndNoEvent() throws Exception {
        Program p = CheckpointPrograms.nondet();
        List<String> outcomes = new ArrayList<>();
        List<Thread> callers = new ArrayList<>();
        Ck ck = () -> {
            callers.add(Thread.currentThread());
            outcomes.add(call("refused"));
        };
        Refusing s = new Refusing(true);
        run(s, N, () -> p.body().run(ck));
        assertTrue(outcomes.size() > N, "calls were made");
        outcomes.forEach(CheckpointRefusalTest::assertRefused);
        assertEquals(0, s.checkpoints().size(), "events");
        assertEquals(callers, s.asks().stream().map(Ask::thread).toList(), "asked once per call, by its thread");
        CheckpointRecorder plain = new CheckpointRecorder(true, SEED, REPORT);
        run(plain, N, () -> p.body().run(CheckpointPrograms.off()));
        assertEquals(texts(plain), texts(s), "the log is that of the program without calls");
    }

    /** Not swallowed by the program, the exception ends the run. */
    @Test
    void refused_uncaught_failsTheRun() {
        Refusing s = new Refusing(true);
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> run(s, 1, () -> MpProcess.checkpoint("refused")));
        assertTrue(String.valueOf(e.getMessage()).contains(REFUSED), "the run's failure: " + e);
        assertEquals(0, s.checkpoints().size(), "events");
    }

    /** Answer false: each call asks once, before its event, and the event comes as before. */
    @Test
    void notRefused_askedOnceBeforeEachEvent() throws Exception {
        Program p = CheckpointPrograms.nondet();
        List<String> outcomes = new ArrayList<>();
        CheckpointRecorder s = new CheckpointRecorder(true, SEED, REPORT);
        run(s, N, () -> p.body().run(() -> outcomes.add(call("kept"))));
        assertTrue(outcomes.size() > N, "calls were made");
        assertTrue(outcomes.stream().allMatch("returned"::equals), "every call returned: " + outcomes);
        assertEquals(outcomes.size(), s.checkpoints().size(), "one event per call");
        assertEquals(outcomes.size(), s.asks().size(), "asked once per call");
        for (int i = 0; i < outcomes.size(); i++) {
            assertEquals(i, s.asks().get(i).eventsBefore(), "events before question " + i);
            assertSame(s.checkpoints().get(i).thread(), s.asks().get(i).thread(), "thread of question " + i);
        }
    }

    /** {@code usesCheckpoints()} false: a strategy that would refuse everything is not asked. */
    @Test
    void notUsing_neverAsked() throws Exception {
        Program p = CheckpointPrograms.nondet();
        List<String> outcomes = new ArrayList<>();
        Refusing s = new Refusing(false);
        run(s, N, () -> p.body().run(() -> outcomes.add(call("ignored"))));
        assertTrue(outcomes.size() > N, "calls were made");
        assertTrue(outcomes.stream().allMatch("returned"::equals), "every call returned: " + outcomes);
        assertEquals(List.of(), s.asks(), "questions");
        assertEquals(0, s.checkpoints().size(), "events");
    }

    /** The active-run rule: asked for the call inside the run, not before its first iteration, not after its end. */
    @Test
    void outsideTheRun_neverAsked() throws Exception {
        List<String> outcomes = new ArrayList<>();
        CheckpointRecorder s = new RunScopedRecorder(SEED, REPORT) {
            @Override
            protected boolean evaluating() {
                return true;
            }

            @Override
            protected void beforeFirstIteration() {
                outcomes.add(call("before"));
            }
        };
        run(s, 1, () -> outcomes.add(call("inside")));
        outcomes.add(call("after"));
        assertEquals(3, outcomes.size(), "calls");
        assertEquals("returned", outcomes.get(0), "before the first iteration");
        assertRefused(outcomes.get(1));
        assertEquals("returned", outcomes.get(2), "after the run");
        assertEquals(1, s.asks().size(), "questions");
    }

    /**
     * Transport only. Calls inside a real receive guard, which swallows the exception. mp-random evaluates a guard on
     * the receiver's thread when a message waits, and on the sender's when the receiver is parked; both occur in 50
     * iterations. Every call in a guard is refused, every call outside one gives its event, also on the threads that
     * evaluated guards.
     */
    @Test
    void insideRealGuard_refused_outsideDelivered() throws Exception {
        List<String> inGuard = new ArrayList<>();
        List<Thread> evaluators = new ArrayList<>();
        List<Thread> receivers = new ArrayList<>();
        List<String> outside = new ArrayList<>();
        Program p = CheckpointPrograms.nsr(3, m -> {
            evaluators.add(Thread.currentThread());
            inGuard.add(call("in a guard"));
            return true;
        });
        GuardAware s = new GuardAware() {
            @Override
            public void updateEvent(JmcRuntimeEvent event) {
                if (event.getType() == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT) {
                    receivers.add(Thread.currentThread());
                }
                super.updateEvent(event);
            }
        };
        run(s, N, () -> p.body().run(() -> outside.add(call("outside"))));
        assertTrue(evaluators.stream().anyMatch(receivers::contains), "a guard ran on its receiver's thread");
        assertTrue(evaluators.stream().anyMatch(t -> !receivers.contains(t)), "a guard ran on a sender's thread");
        inGuard.forEach(CheckpointRefusalTest::assertRefused);
        assertTrue(outside.stream().allMatch("returned"::equals), "calls outside a guard returned: " + outside);
        assertEquals(outside.size(), s.checkpoints().size(), "events: one per call outside a guard");
        assertTrue(s.checkpoints().stream().allMatch(e -> "outside".equals(e.state())), "states received");
        assertEquals(inGuard.size() + outside.size(), s.asks().size(), "asked once per call");
    }

    /** The guard does not swallow the exception: the run fails with it. */
    @Test
    void insideRealGuard_uncaught_failsTheRun() {
        Program p = CheckpointPrograms.nsr(3, m -> {
            MpProcess.checkpoint("in a guard");
            return true;
        });
        GuardAware s = new GuardAware();
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> run(s, N, () -> p.body().run(CheckpointPrograms.off())));
        assertTrue(String.valueOf(e.getMessage()).contains(REFUSED), "the run's failure: " + e);
        assertEquals(0, s.checkpoints().size(), "events");
    }

    /**
     * Transport only. An evaluation inside a scheduling step, where there is no current task; the step runs on the
     * thread that asks for it, here main in its first yield. mp-random evaluates no
     * guard there, so the stub evaluates one itself in its first {@code nextTask()}. Expected: the call is refused with
     * the documented exception, not with the lookup's "No current task.", and the run succeeds: a lookup that fails
     * fails the run even if its exception is caught ({@link #insideAStep_theTaskLookupFailsTheRun}).
     */
    @Test
    void insideAStep_refusedBeforeTheTaskLookup() throws Exception {
        List<String> seen = new ArrayList<>();
        InAStep s = new InAStep() {
            @Override
            void inTheStep() {
                evaluate(m -> seen.add(call("inside a step")), null);
            }
        };
        run(s, 1, () -> MpProcess.checkpoint("inside"));
        assertSame(Thread.currentThread(), s.thread, "the step, and so the evaluation, was on the thread of main");
        assertEquals(1, seen.size(), "calls inside the step");
        assertRefused(seen.get(0));
        assertEquals(List.of("inside"), s.checkpoints().stream().map(Entry::state).toList(), "states received");
    }

    /** Control of the test above: at the same place there is no current task, and the runtime records the failure. */
    @Test
    void insideAStep_theTaskLookupFailsTheRun() {
        List<String> seen = new ArrayList<>();
        InAStep s = new InAStep() {
            @Override
            void inTheStep() {
                try {
                    seen.add("current task " + JmcRuntime.currentTask());
                } catch (HaltExecutionException e) {
                    seen.add("lookup failed");
                }
            }
        };
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> run(s, 1, () -> MpProcess.checkpoint("inside")));
        assertSame(Thread.currentThread(), s.thread, "the step was on the thread of main");
        assertEquals(List.of("lookup failed"), seen, "the lookup in the step");
        assertTrue(String.valueOf(e.getMessage()).contains("No current task"), "the run's failure: " + e);
    }

    /** Does something in its first scheduling step. */
    private abstract static class InAStep extends GuardAware {
        /** The thread of that step. */
        Thread thread;

        abstract void inTheStep();

        @Override
        public SchedulingChoice<?> nextTask() {
            if (thread == null) {
                thread = Thread.currentThread();
                inTheStep();
            }
            return super.nextTask();
        }
    }
}
