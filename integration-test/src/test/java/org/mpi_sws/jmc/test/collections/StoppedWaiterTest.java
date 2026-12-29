package org.mpi_sws.jmc.test.collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A thread that a false assumption has stopped waits at a condition in its finally block. It is no waiting
 * thread: the one signal goes to the thread that really waits.
 */
public class StoppedWaiterTest {

    private static final int EXECUTIONS = 1000;

    private static void program(int[] woken) {
        ReentrantLock lock = new ReentrantLock();
        Condition changed = lock.newCondition();
        boolean[] ready = new boolean[1];
        boolean[] waited = new boolean[1];
        Thread stopped =
                new Thread(
                        () -> {
                            lock.lock();
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                try {
                                    changed.awaitUninterruptibly();
                                } finally {
                                    lock.unlock();
                                }
                            }
                        });
        Thread waits =
                new Thread(
                        () -> {
                            lock.lock();
                            while (!ready[0]) {
                                waited[0] = true;
                                changed.awaitUninterruptibly();
                            }
                            lock.unlock();
                        });
        stopped.start();
        waits.start();
        lock.lock();
        ready[0] = true;
        changed.signal();
        lock.unlock();
        try {
            waits.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        woken[waited[0] ? 1 : 0]++;
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    public void theSignalGoesToTheOther(String strategy) throws JmcCheckerException {
        int[] woken = new int[2];
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(EXECUTIONS)
                                .seed(1L)
                                .reportPath("build/test-results/stopped-waiter")
                                .build())
                .check(new JmcFunctionalTestTarget("stopped-waiter", () -> program(woken)));
        assertTrue(woken[1] > 0, "the thread never waited");
        assertEquals(EXECUTIONS, woken[0] + woken[1], "executions in which main came to its end");
    }
}
