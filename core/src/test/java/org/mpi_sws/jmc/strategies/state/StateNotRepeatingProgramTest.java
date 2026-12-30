package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * mp-state explores by running the program again along the decisions it has recorded. A program whose behaviour
 * depends on something that changes from one execution to the next (a counter outside the check, here) does not
 * repeat itself, and the search cannot be trusted: the check fails and says that the program is not deterministic,
 * if the difference lies on a part of a path that is repeated. A difference that no repeated path meets is not seen
 * (the last but one test).
 */
class StateNotRepeatingProgramTest {

    record Num(int n) implements MpMessage {}

    /** What a check gave: the strategy, the report if the check passed, the message if it failed. */
    record Outcome(StateStrategy strategy, JmcModelCheckerReport report, String failure) {}

    private static Outcome check(Options options, Runnable program) {
        StateStrategy s = new StateStrategy(options);
        try {
            return new Outcome(s, new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                    .strategyType("mp-state").strategyConstructor(c -> s).numIterations(100).seed(1L)
                    .reportPath("build/test-results/state-not-repeating").build())
                    .check(new JmcFunctionalTestTarget("not-repeating", () -> MpProcess.runMain(program))), null);
        } catch (Throwable t) {
            return new Outcome(s, null, String.valueOf(t.getMessage()));
        }
    }

    private static void notDeterministic(String label, Outcome o) {
        assertTrue(o.failure() != null && o.failure().contains("mp-state: the program is not deterministic: "),
                label + ": " + o.failure());
        assertEquals(Search.Status.DRIFT, o.strategy().status(), label);
    }

    private static List<Options> modes() {
        List<Options> all = new java.util.ArrayList<>();
        for (Granularity g : Granularity.values()) {
            for (Store st : Store.values()) {
                all.add(Options.DEFAULT.with(g, st));
            }
        }
        return all;
    }

    private static String name(Options o) {
        return o.granularity() + "/" + o.store();
    }

    /** The second execution offers three values where the first offered two. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void moreOptionsInALaterExecution_failsTheCheck() {
        for (Options o : modes()) {
            AtomicInteger runs = new AtomicInteger();
            notDeterministic(name(o), check(o, () -> {
                int r = runs.getAndIncrement();
                Nondet.chooseBoolean();
                Nondet.chooseIndex(r == 0 ? 2 : 3);
            }));
            assertEquals(2, runs.get(), name(o) + ": executions");
        }
    }

    /** The second execution ends where the first one chose again. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void fewerEventsInALaterExecution_failsTheCheck() {
        for (Options o : modes()) {
            AtomicInteger runs = new AtomicInteger();
            notDeterministic(name(o), check(o, () -> {
                int r = runs.getAndIncrement();
                Nondet.chooseBoolean();
                if (r == 0) {
                    Nondet.chooseBoolean();
                }
            }));
            assertEquals(2, runs.get(), name(o) + ": executions");
        }
    }

    /** Every second execution chooses once more: found at the third execution, the first that repeats such a path. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void branchThatAlternates_failsTheCheck() {
        for (Options o : modes()) {
            AtomicInteger runs = new AtomicInteger();
            notDeterministic(name(o), check(o, () -> {
                int r = runs.getAndIncrement();
                Nondet.chooseBoolean();
                if (r % 2 == 1) {
                    Nondet.chooseBoolean();
                }
            }));
            assertEquals(3, runs.get(), name(o) + ": executions");
        }
    }

    /**
     * Main sends the number of the execution after its choice. A difference is seen only on the part of a path
     * that is repeated. With a decision for every event, the send lies on the repeated part of the second
     * execution and the check fails. With big steps the repeated part ends at the choice, the send belongs to the
     * new part of each execution, and the check passes: this difference is outside what the search can see.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void otherPayloadInALaterExecution_isSeenOnlyOnARepeatedPath() {
        for (Options o : modes()) {
            AtomicInteger runs = new AtomicInteger();
            Outcome out = check(o, () -> {
                int r = runs.getAndIncrement();
                MpProcess.Handle q = MpProcess.spawn("q", () -> Channel.recv(CommunicationModel.ASYN));
                Nondet.chooseBoolean();
                Channel.send(CommunicationModel.ASYN, q.tid(), new Num(r));
                q.await();
            });
            if (o.granularity() == Granularity.EVENT) {
                notDeterministic(name(o), out);
            } else {
                assertNull(out.failure(), name(o));
                assertEquals(Search.Status.COMPLETE, out.strategy().status(), name(o));
                assertEquals(2, out.report().getTotalIterations(), name(o));
            }
        }
    }

    /** A failure that only the fourth execution has is reported as that failure. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void failureOfALaterExecution_isReported() {
        for (Options o : modes()) {
            AtomicInteger runs = new AtomicInteger();
            Outcome out = check(o, () -> {
                int r = runs.getAndIncrement();
                Nondet.chooseBoolean();
                Nondet.chooseBoolean();
                if (r == 3) {
                    throw new AssertionError("bug in the fourth execution");
                }
            });
            assertTrue(out.failure() != null && out.failure().contains("bug in the fourth execution"),
                    name(o) + ": " + out.failure());
            assertEquals(Search.Status.ERROR, out.strategy().status(), name(o));
        }
    }
}
