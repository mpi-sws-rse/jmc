package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** A synchronized method that overrides a synchronized method and calls it by {@code super}. */
public class SynchronizedSuperCallTest {

    private static class Counter {
        protected int calls;
        protected boolean closed;

        synchronized long add(int by, long result) {
            calls += by;
            return result;
        }

        /** Fails if it is called. */
        synchronized void close() {
            throw new AssertionError("the method of the superclass");
        }
    }

    private static class Middle extends Counter {
        @Override
        synchronized long add(int by, long result) {
            calls += 10;
            return super.add(by, result) + 1;
        }

        /** Calls the method of the superclass once only. */
        @Override
        synchronized void close() {
            if (!closed) {
                closed = true;
                super.close();
            }
        }
    }

    private static class Last extends Middle {
        @Override
        synchronized long add(int by, long result) {
            calls += 100;
            return super.add(by, result) + 1;
        }
    }

    /** Not synchronized; what it calls is. */
    private static class Plain extends Counter {
        @Override
        long add(int by, long result) {
            calls += 10;
            return super.add(by, result) + 1;
        }
    }

    private static void check(String strategy, Runnable program) throws Exception {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(20)
                                .seed(1L)
                                .build())
                .check(new JmcFunctionalTestTarget("super", program::run));
    }

    private static Counter counter(String kind) {
        return switch (kind) {
            case "Counter" -> new Counter();
            case "Middle" -> new Middle();
            case "Last" -> new Last();
            case "Plain" -> new Plain();
            default -> throw new IllegalArgumentException(kind);
        };
    }

    /** Every method of the chain runs once, with the arguments, and gives its result back. */
    @ParameterizedTest
    @CsvSource({
        "trust, Counter, 2, 5", "trust, Plain, 12, 6", "random, Counter, 2, 5", "random, Plain, 12, 6",
        "random, Middle, 12, 6", "random, Last, 112, 7", "pct, Last, 112, 7"
    })
    public void everyMethodRunsOnce(String strategy, String kind, int calls, long result)
            throws Exception {
        check(
                strategy,
                () -> {
                    Counter counter = counter(kind);
                    assertEquals(result, counter.add(2, 5L), "result");
                    assertEquals(calls, counter.calls, "calls");
                });
    }

    /** The failure is in the method of the superclass: a check that runs another one passes. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    public void theMethodOfTheSuperclassRuns(String strategy) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class, () -> check(strategy, () -> new Middle().close()));
        assertTrue(thrown.getMessage().contains("the method of the superclass"), thrown.getMessage());
    }

    /** The call takes the lock of the object again, which trust does not support. */
    @ParameterizedTest
    @ValueSource(strings = {"Middle", "Last"})
    public void trustRefusesTheCall(String kind) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class, () -> check("trust", () -> counter(kind).add(2, 5L)));
        assertTrue(
                thrown.getMessage()
                        .startsWith("not supported: taking a lock or monitor again while holding it"),
                thrown.getMessage());
    }

    /** Two threads: the whole chain holds the lock of the object. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    public void twoThreads(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    Counter counter = new Last();
                    Thread thread = new Thread(() -> counter.add(2, 0L));
                    thread.start();
                    counter.add(2, 0L);
                    try {
                        thread.join();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    assertEquals(224, counter.calls, "calls");
                });
    }
}
