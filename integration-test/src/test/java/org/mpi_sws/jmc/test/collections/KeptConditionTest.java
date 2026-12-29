package org.mpi_sws.jmc.test.collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.Random;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A condition that all executions of a check use. A thread that waited at the end of one execution must
 * not receive a signal of the next.
 */
public class KeptConditionTest {

    private static class Gate {
        boolean open;
    }

    /** Main ends while the thread asks or waits, or opens the gate and joins the thread. */
    private static boolean program(ReentrantLock lock, Condition opened) {
        Gate gate = new Gate();
        Thread waits =
                new Thread(
                        () -> {
                            lock.lock();
                            while (!gate.open) {
                                opened.awaitUninterruptibly();
                            }
                            lock.unlock();
                        });
        waits.start();
        if (new Random().nextBoolean()) {
            // gives the thread time to reach its wait
            lock.lock();
            lock.unlock();
            return false;
        }
        lock.lock();
        gate.open = true;
        opened.signal();
        lock.unlock();
        try {
            waits.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return true;
    }

    /** No execution is blocked: a thread that waits gets the one signal. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    public void aSignalGoesToAThreadOfItsOwnExecution(String strategy) throws JmcCheckerException {
        ReentrantLock[] lock = new ReentrantLock[1];
        Condition[] opened = new Condition[1];
        int[] signals = new int[1];
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .numIterations(2000)
                                        .seed(1L)
                                        .reportPath("build/test-results/kept-condition")
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "kept-condition",
                                        () -> {
                                            if (lock[0] == null) {
                                                lock[0] = new ReentrantLock();
                                                opened[0] = lock[0].newCondition();
                                            }
                                            if (program(lock[0], opened[0])) {
                                                signals[0]++;
                                            }
                                        }));
        assertTrue(signals[0] > 0, "no execution came to its signal");
        assertEquals(0, report.getBlockedIterations(), "executions in which the signal was lost");
    }
}
