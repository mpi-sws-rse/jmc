package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/** What trust reports of threads that main has not joined. The expected numbers are derived by hand. */
@JmcIgnoreInstrumentation
public class UnjoinedThreadsTest {

    private static JmcModelCheckerReport check(
            SchedulingPolicy policy, Consumer<UnjoinedThreadsProgram> body) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(1000)
                                .seed(1L)
                                .build());
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "unjoined", () -> body.accept(new UnjoinedThreadsProgram()));
        return assertTimeoutPreemptively(Duration.ofSeconds(60), () -> checker.check(target));
    }

    private static void counts(
            int completed, int blocked, SchedulingPolicy policy, Consumer<UnjoinedThreadsProgram> body)
            throws Exception {
        JmcModelCheckerReport report = check(policy, body);
        assertEquals(blocked, report.getBlockedIterations(), "blocked executions");
        assertEquals(completed + blocked, report.getTotalIterations(), "executions");
    }

    /** The failure of the thread is found, also if it comes after the end of main. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void threadFailsIfFirst(SchedulingPolicy policy) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(policy, UnjoinedThreadsProgram::threadFailsIfFirst));
        assertTrue(thrown.getMessage().startsWith("Task 2 failed"), thrown.getMessage());
        assertTrue(thrown.getMessage().contains("the thread was first"), thrown.getMessage());
    }

    /** Either thread takes both locks first, or each has one: that is a deadlock. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void deadlockAfterMain(SchedulingPolicy policy) throws Exception {
        counts(2, 1, policy, UnjoinedThreadsProgram::oppositeLocks);
    }

    /** The thread is before main, or it waits for the lock of the halted main. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void mainHaltedWithTheLock(SchedulingPolicy policy) throws Exception {
        counts(0, 2, policy, UnjoinedThreadsProgram::mainHaltedWithTheLock);
    }

    /** A wait that never ends is stopped by the bound on the events. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void waitsForARemovedTask(SchedulingPolicy policy) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(policy, UnjoinedThreadsProgram::waitsForARemovedTask));
        assertTrue(thrown.getMessage().startsWith("The check is incomplete"), thrown.getMessage());
    }

    /** The same wait does not keep a thread that is stopped at a deadlock. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void stoppedThenWaitsForARemovedTask(SchedulingPolicy policy) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(policy, UnjoinedThreadsProgram::stoppedThenWaitsForARemovedTask));
        assertTrue(
                thrown.getMessage()
                        .startsWith("not supported: java.util.concurrent.ExecutorService.shutdownNow"),
                thrown.getMessage());
    }

    /** What trust refuses in a thread ends the check, also after the end of main. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void refusalAfterMain(SchedulingPolicy policy) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(policy, UnjoinedThreadsProgram::threadWaitsOnAThread));
        assertEquals(
                "not supported: java.lang.Object.wait() on a thread, under trust",
                thrown.getMessage());
    }

    /** A thread that waits for ever after the end of main blocks the only execution. */
    @ParameterizedTest
    @EnumSource(SchedulingPolicy.class)
    public void waitsForEverAfterMain(SchedulingPolicy policy) throws Exception {
        counts(0, 1, policy, UnjoinedThreadsProgram::threadWaits);
    }
}
