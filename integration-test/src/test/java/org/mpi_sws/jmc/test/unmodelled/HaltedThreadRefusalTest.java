package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A thread that an assumption has halted runs its {@code finally} blocks while the others go on. A call that JMC
 * does not support there ends the check: the thread does not do what it does in Java after it, and the others can see that.
 */
public class HaltedThreadRefusalTest {

    /** The write after the call is missing in JMC, so main does not see the wrong value. */
    private static void haltedThreadCalls(Runnable call) {
        AtomicInteger x = new AtomicInteger();
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                call.run();
                                x.set(1);
                            }
                        });
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (x.get() == 1) {
            throw new AssertionError("one");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void theFailureIsFoundWithoutTheCall(String strategy) {
        JmcCheckerException e = failure(strategy, () -> haltedThreadCalls(() -> {}));
        assertTrue(String.valueOf(e.getCause()).contains("one"), String.valueOf(e.getCause()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aSemaphoreIsRefused(String strategy) {
        JmcCheckerException e = failure(strategy, () -> haltedThreadCalls(() -> new Semaphore(1)));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void parkIsRefused(String strategy) {
        JmcCheckerException e = failure(strategy, () -> haltedThreadCalls(() -> LockSupport.parkNanos(1)));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    private static JmcCheckerException failure(String strategy, Runnable program) {
        return assertThrows(
                JmcCheckerException.class,
                () ->
                        new JmcModelChecker(
                                        new JmcCheckerConfiguration.Builder()
                                                .strategyType(strategy)
                                                .numIterations(20)
                                                .seed(1L)
                                                .reportPath("build/test-results/halted-refusal")
                                                .build())
                                .check(new JmcFunctionalTestTarget("halted", program::run)));
    }
}
