package org.mpi_sws.jmc.test.deadlock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.runtime.HaltCheckerException;

import java.util.concurrent.locks.ReentrantLock;

/**
 * A program of threads and locks that deadlocks in every execution, without a call that the checker refuses: one
 * thread ends with a lock held, and another thread waits for that lock while main waits for it at a join.
 *
 * <p>A strategy that picks one schedule at a time ends each such execution, counts it as blocked and goes on to the
 * next one. The check must end; the time limit is there for a strategy that leaves the execution waiting.
 */
public class PlainDeadlockTest {

    private static final int EXECUTIONS = 5;

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A thread takes the lock and ends; a second thread then waits for the lock, and main for that thread. */
    private static void heldLock() {
        ReentrantLock lock = new ReentrantLock();
        Thread keeps = new Thread(lock::lock);
        keeps.start();
        join(keeps);
        Thread wants = new Thread(() -> {
            lock.lock();
            lock.unlock();
        });
        wants.start();
        join(wants);
    }

    /** Two threads take two locks in opposite orders; some schedules deadlock, the others end. */
    private static void twoLocks() {
        ReentrantLock first = new ReentrantLock();
        ReentrantLock second = new ReentrantLock();
        Thread one = new Thread(() -> {
            first.lock();
            second.lock();
            second.unlock();
            first.unlock();
        });
        Thread two = new Thread(() -> {
            second.lock();
            first.lock();
            first.unlock();
            second.unlock();
        });
        one.start();
        two.start();
        join(one);
        join(two);
    }

    private static JmcModelCheckerReport check(String strategy, String name, int executions, Runnable program)
            throws Exception {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy)
                .numIterations(executions).seed(1L).reportPath("build/test-results/jmc-report-plain-deadlock")
                .build()).check(new JmcFunctionalTestTarget(name, program::run));
    }

    /** Every execution deadlocks: each one ends and is counted as blocked, and the check reports no error. */
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @ParameterizedTest
    @ValueSource(strings = {"random", "mp-random"})
    @SuppressWarnings("checkstyle:MethodName")
    public void deadlockInEveryExecution_endsEachOneAsBlocked(String strategy) throws Exception {
        JmcModelCheckerReport report = check(strategy, "held-lock", EXECUTIONS, PlainDeadlockTest::heldLock);
        assertEquals(EXECUTIONS, report.getTotalIterations(), "executions");
        assertEquals(EXECUTIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** Main cannot end the check any more when the execution has ended in a deadlock: the check goes on. */
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @ParameterizedTest
    @ValueSource(strings = {"random", "mp-random"})
    @SuppressWarnings("checkstyle:MethodName")
    public void deadlockThenMainEndsTheCheck_theCheckGoesOn(String strategy) throws Exception {
        JmcModelCheckerReport report = check(strategy, "held-lock-then-end", EXECUTIONS, () -> {
            try {
                heldLock();
            } catch (Throwable t) {
                throw HaltCheckerException.ok();
            }
        });
        assertEquals(EXECUTIONS, report.getTotalIterations(), "executions");
        assertEquals(EXECUTIONS, report.getBlockedIterations(), "blocked executions");
        assertNull(report.getIncomplete());
    }

    /**
     * Some executions deadlock and some do not: the check runs all of them and counts some, not all, as blocked.
     */
    @Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @ParameterizedTest
    @ValueSource(strings = {"random", "mp-random"})
    @SuppressWarnings("checkstyle:MethodName")
    public void deadlockInSomeExecutions_theCheckGoesOn(String strategy) throws Exception {
        JmcModelCheckerReport report = check(strategy, "two-locks", 200, PlainDeadlockTest::twoLocks);
        assertEquals(200, report.getTotalIterations(), "executions");
        int blocked = report.getBlockedIterations();
        assertTrue(blocked > 0 && blocked < 200, "blocked executions: " + blocked);
    }

    /**
     * A process waits for a message that nobody sends, and the threads deadlock: {@code mp-random} first ends the
     * waiting process as blocked and then meets the deadlock. The execution is counted as blocked once.
     */
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void blockedReceiveAndDeadlock_countOnce() throws Exception {
        JmcModelCheckerReport report = check("mp-random", "receive-and-held-lock", EXECUTIONS,
                () -> MpProcess.runMain(() -> {
                    MpProcess.spawn(() -> Channel.recv(CommunicationModel.P2P));
                    heldLock();
                }));
        assertEquals(EXECUTIONS, report.getTotalIterations(), "executions");
        assertEquals(EXECUTIONS, report.getBlockedIterations(), "blocked executions");
    }

    /** A process fails and the threads deadlock: the failure is the result of the check, not a blocked execution. */
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void processFailureAndDeadlock_theFailureIsReported() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check("mp-random", "failure-and-held-lock", EXECUTIONS, () -> MpProcess.runMain(() -> {
                    MpProcess.spawn(() -> {
                        throw new AssertionError("bug of the process");
                    });
                    heldLock();
                })));
        assertTrue(String.valueOf(e.getMessage()).contains("bug of the process"), e.getMessage());
    }
}
