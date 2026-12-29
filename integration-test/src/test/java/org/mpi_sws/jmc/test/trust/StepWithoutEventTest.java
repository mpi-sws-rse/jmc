package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * A call that takes a step without an event in the execution graph does not confuse trust, and neither does
 * a notification that nobody waits for.
 */
@JmcIgnoreInstrumentation
public class StepWithoutEventTest {

    private static JmcCheckerConfiguration.Builder config(String strategy) {
        return new JmcCheckerConfiguration.Builder()
                .strategyType(strategy)
                .numIterations(200)
                .seed(1L);
    }

    private static JmcModelCheckerReport check(
            JmcCheckerConfiguration.Builder config, String call, boolean byMain, List<Integer> ends)
            throws Exception {
        return new JmcModelChecker(config.build())
                .check(
                        new JmcFunctionalTestTarget(
                                "step",
                                () -> StepWithoutEventProgram.run(call, byMain, ends::add)));
    }

    /** Either thread is first at the monitor: two executions, as without the call. */
    @ParameterizedTest
    @CsvSource({
        "none, FIFO", "none, LIFO", "none, RANDOM",
        "notify, FIFO", "notify, LIFO", "notify, RANDOM",
        "notifyAll, FIFO", "notifyAll, LIFO", "notifyAll, RANDOM",
        "pool isTerminated, FIFO", "pool isTerminated, LIFO",
        "pool awaitTermination, FIFO", "pool awaitTermination, LIFO",
        "scheduled isTerminated, FIFO", "scheduled isTerminated, LIFO",
        "scheduled awaitTermination, FIFO", "scheduled awaitTermination, LIFO"
    })
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void byMainBeforeTheThreads(String call, TrustStrategy.SchedulingPolicy policy)
            throws Exception {
        List<Integer> ends = new ArrayList<>();
        JmcModelCheckerReport report =
                check(config("trust").schedulingPolicy(policy), call, true, ends);
        assertEquals(List.of(0, 1), ends.stream().sorted().toList());
        assertEquals(2, report.getTotalIterations());
    }

    /**
     * Each thread takes the monitor twice, to add and to notify: there are six orders of the four
     * times, and in half of them the first thread adds first.
     */
    @ParameterizedTest
    @CsvSource({
        "notify, FIFO", "notify, LIFO", "notify, RANDOM",
        "notifyAll, FIFO", "notifyAll, LIFO", "notifyAll, RANDOM"
    })
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void byTheThreads(String call, TrustStrategy.SchedulingPolicy policy) throws Exception {
        List<Integer> ends = new ArrayList<>();
        JmcModelCheckerReport report =
                check(config("trust").schedulingPolicy(policy), call, false, ends);
        assertEquals(List.of(0, 0, 0, 1, 1, 1), ends.stream().sorted().toList());
        assertEquals(6, report.getTotalIterations());
    }

    private static void notifies(String strategy, int times) throws Exception {
        new JmcModelChecker(config(strategy).numIterations(3).maxEvents(800).build())
                .check(
                        new JmcFunctionalTestTarget(
                                "notifies", () -> StepWithoutEventProgram.notifies(times)));
    }

    /** A notification is one event for the bound: 500 of them and the few others are below 800. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aNotificationIsCountedOnce(String strategy) throws Exception {
        notifies(strategy, 500);
    }

    /** A loop of notifications ends with the bound. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endlessNotificationsEndWithTheBound(String strategy) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> notifies(strategy, -1));
        assertTrue(e.getMessage().contains("has more than 800 events"), e.getMessage());
    }

    /** The same loop in a thread that main waits for. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void endlessNotificationsOfAThreadEndWithTheBound(String strategy) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(config(strategy).numIterations(3).maxEvents(800).build());
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget("thread", StepWithoutEventProgram::aThreadNotifies);
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> checker.check(target));
        assertTrue(e.getMessage().contains("has more than 800 events"), e.getMessage());
    }

    /**
     * Trust runs the second execution by the events of the first. It passes the bound before they are
     * done, and the check reports the bound, not a step that differs from the first execution.
     */
    @ParameterizedTest
    @ValueSource(strings = {"FIFO", "LIFO", "RANDOM"})
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void aRepeatedExecutionEndsWithTheBound(TrustStrategy.SchedulingPolicy policy)
            throws Exception {
        int[] executions = new int[1];
        JmcModelChecker checker =
                new JmcModelChecker(
                        config("trust").schedulingPolicy(policy).maxEvents(800).build());
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "later",
                        () ->
                                StepWithoutEventProgram.entersForEverLater(
                                        ++executions[0] == 1));
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> checker.check(target));
        assertTrue(e.getMessage().contains("has more than 800 events"), e.getMessage());
        assertEquals(2, executions[0]);
    }

    /** Main is stopped in the deadlock, also if it goes on to notify: one of two executions. */
    @ParameterizedTest
    @ValueSource(strings = {"FIFO", "LIFO", "RANDOM"})
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void notificationsAfterADeadlockEnd(TrustStrategy.SchedulingPolicy policy) throws Exception {
        JmcModelCheckerReport report =
                new JmcModelChecker(config("trust").schedulingPolicy(policy).build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "deadlock",
                                        StepWithoutEventProgram::notifiesAfterADeadlock));
        assertEquals(2, report.getTotalIterations());
        assertEquals(1, report.getBlockedIterations());
    }

    /** The estimators run the graphs of trust again, too. */
    @ParameterizedTest
    @CsvSource({"trust-estimation", "wg-trust-estimation", "testor"})
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void underAnEstimator(String strategy) throws Exception {
        List<Integer> ends = new ArrayList<>();
        check(config(strategy), "notifyAll", true, ends);
        assertEquals(List.of(0, 1), ends.stream().distinct().sorted().toList());
    }
}
