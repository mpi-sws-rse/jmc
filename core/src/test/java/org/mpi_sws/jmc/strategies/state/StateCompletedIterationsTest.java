package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * The number of completed iterations in the report of a check under {@code mp-state}.
 *
 * <p>An iteration of {@code mp-state} ends in one of three ways: at a terminal state that is complete, at a terminal
 * state that is blocked, or before the end of an execution, at a state that was visited before. Only the first is a
 * completed iteration. The report must not count the third as completed, which the difference of the total and the
 * blocked iterations would do.
 */
class StateCompletedIterationsTest {

    record Num(int n) implements MpMessage {}

    /**
     * Two processes send one message each to a third, which receives two messages. The two orders of the sends
     * lead to the same states, so a search with a store stops some iterations at a state it has visited.
     */
    private static void twoSenders(boolean receiverBlocks) {
        MpProcess.Handle q = MpProcess.spawn("q", () -> {
            Channel.recv(CommunicationModel.ASYN);
            Channel.recv(CommunicationModel.ASYN);
            if (receiverBlocks) {
                Channel.recv(CommunicationModel.ASYN);
            }
        });
        MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.send(CommunicationModel.ASYN, q.tid(), new Num(0)));
        MpProcess.Handle b = MpProcess.spawn("b", () -> Channel.send(CommunicationModel.ASYN, q.tid(), new Num(0)));
        a.await();
        b.await();
        q.await();
    }

    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @SuppressWarnings("checkstyle:MethodName")
    void iterationsCutAtAVisitedState_areNotCompleted() throws Exception {
        boolean cutSeen = false;
        for (boolean blocks : new boolean[] {false, true}) {
            // Big steps only: with every step a decision and no store, this program has several hundred thousand
            // iterations, and none of them shows more than the ones here.
            for (Granularity g : new Granularity[] {Granularity.BIG_STEP}) {
                for (Store s : Store.values()) {
                    String label = (blocks ? "receiver blocks " : "receiver ends ") + g + "/" + s;
                    StateStrategy[] made = new StateStrategy[1];
                    JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                            .strategyType("mp-state").numIterations(0).timeout(Duration.ofMinutes(4))
                            .strategyConstructor(c -> made[0] = new StateStrategy(Options.DEFAULT.with(g, s)))
                            .reportPath("build/test-results/state-completed").build())
                            .check(new JmcFunctionalTestTarget("completed",
                                    () -> MpProcess.runMain(() -> twoSenders(blocks))));
                    assertNull(report.getErrorMessage(), label);
                    int total = report.getTotalIterations();
                    int completed = report.getCompletedIterations();
                    int blocked = report.getBlockedIterations();
                    long cuts = made[0].search().cuts();
                    System.out.println("COMPLETED " + label + ": total=" + total + " completed=" + completed
                            + " blocked=" + blocked + " cuts=" + cuts);
                    assertEquals(total, completed + blocked + cuts, label + ": every iteration ends in one way");
                    assertEquals(blocks ? 0 : total - cuts, completed, label + ": completed");
                    assertEquals(blocks ? total - cuts : 0, blocked, label + ": blocked");
                    if (s == Store.OFF) {
                        assertEquals(0, cuts, label + ": without a store no iteration is cut");
                    }
                    cutSeen |= cuts > 0;
                }
            }
        }
        assertTrue(cutSeen, "some mode must cut an iteration, or the test shows nothing");
    }
}
