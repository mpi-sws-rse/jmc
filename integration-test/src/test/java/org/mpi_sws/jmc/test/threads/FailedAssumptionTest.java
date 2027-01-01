package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/** A task whose assumption fails stops there for good, and its clean-up counts for nothing. */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class FailedAssumptionTest {

    private static final int ITERATIONS = 20;

    static class Shared {
        int x;
        volatile boolean set;
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(ITERATIONS)
                                .seed(1L)
                                .maxEvents(2000L)
                                .reportPath("build/test-results/failed-assumption")
                                .build())
                .check(new JmcFunctionalTestTarget("assumption", program::run));
    }

    private static void allBlocked(String strategy, Runnable program) throws JmcCheckerException {
        JmcModelCheckerReport report = check(strategy, program);
        if (!strategy.equals("trust")) {
            assertEquals(ITERATIONS, report.getTotalIterations());
        }
        assertEquals(report.getTotalIterations(), report.getBlockedIterations());
    }

    private static Thread start(Runnable body) {
        Thread thread = new Thread(body);
        thread.start();
        return thread;
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void seen(boolean wrong) {
        if (wrong) {
            throw new AssertionError("seen");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aWriteOfTheCleanUpIsNotSeen(String strategy) throws Exception {
        allBlocked(
                strategy,
                () -> {
                    Shared s = new Shared();
                    start(
                            () -> {
                                try {
                                    JmcAssume.assume(false);
                                } finally {
                                    s.x = 1;
                                }
                            });
                    Thread other = start(() -> seen(s.x == 1));
                    join(other);
                    JmcAssume.assume(false);
                });
    }

    static class Statics {
        static int set = 0;
    }

    /** The other task fails because of what the stopped one did before its assumption. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aFailureOfAnotherTaskIsFound(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        strategy,
                                        () -> {
                                            Shared s = new Shared();
                                            start(
                                                    () -> {
                                                        s.set = true;
                                                        JmcAssume.assume(false);
                                                    });
                                            join(start(() -> seen(s.set)));
                                        }));
        assertTrue(e.getMessage().contains("seen"), e.getMessage());
    }

    static class Bare {
        static String last;
    }

    /** The clean-up runs when the other threads have ended; the initializer sets the field again. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aStaticWriteOfTheCleanUpIsNotSeen(String strategy) throws Exception {
        allBlocked(
                strategy,
                () -> {
                    start(
                            () -> {
                                try {
                                    JmcAssume.assume(false);
                                } finally {
                                    Statics.set = 1;
                                }
                            });
                    Thread other = start(() -> seen(Statics.set == 1));
                    join(other);
                    JmcAssume.assume(false);
                });
    }

    /**
     * Pins a limit: a field that no initializer sets keeps its value for the next execution, as after any write. With
     * managed statics it does not, since every execution begins with the first value of the field.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aStaticFieldWithoutAnInitializerKeepsTheValueOfTheCleanUp(String strategy) {
        // The name, since the checks of the other strategies in this JVM leave a value too.
        Executable check =
                () ->
                        allBlocked(
                                strategy,
                                () -> {
                                    start(
                                            () -> {
                                                try {
                                                    JmcAssume.assume(false);
                                                } finally {
                                                    Bare.last = strategy;
                                                }
                                            });
                                    join(start(() -> seen(strategy.equals(Bare.last))));
                                    JmcAssume.assume(false);
                                });
        if ("on".equals(System.getProperty("jmc.managedStatics"))) {
            assertDoesNotThrow(check);
            return;
        }
        Throwable e = assertThrows(Throwable.class, check);
        assertTrue(String.valueOf(e.getMessage()).contains("seen"), String.valueOf(e));
    }

    /** In Java the time runs out and the thread fails, also after the end of main. JMC has no such execution. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWaitWithALimitForTheStoppedTaskIsRefusedAfterMain(boolean joined) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        "trust",
                                        () -> {
                                            ExecutorService pool = Executors.newFixedThreadPool(1);
                                            pool.execute(() -> JmcAssume.assume(false));
                                            pool.shutdown();
                                            Thread waiting =
                                                    start(
                                                            () -> {
                                                                try {
                                                                    pool.awaitTermination(1, TimeUnit.SECONDS);
                                                                } catch (InterruptedException i) {
                                                                    throw new IllegalStateException(i);
                                                                }
                                                                seen(true);
                                                            });
                                            if (joined) {
                                                join(waiting);
                                            }
                                        }));
        assertTrue(e.getMessage().contains("awaitTermination"), e.getMessage());
    }

    /** The strategy that measures the coverage asks the measured one how an execution ends that nobody can continue. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void aLockOfTheStoppedTaskUnderTheCoverageStrategy(String strategy, @TempDir Path reports) throws Exception {
        MeasureGraphCoverageStrategyConfig measure =
                MeasureGraphCoverageStrategyConfig.builder()
                        .debug(false)
                        .recordPath(reports.toString())
                        .recordPerIteration()
                        .build();
        SchedulingStrategy measured =
                strategy.equals("trust")
                        ? new TrustStrategy(
                                1L, TrustStrategy.SchedulingPolicy.FIFO, false, reports.toString())
                        : new RandomSchedulingStrategy(1L, reports.toString());
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyConstructor(c -> new MeasureGraphCoverageStrategy(measured, measure))
                                        .numIterations(ITERATIONS)
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "assumption",
                                        () -> {
                                            ReentrantLock lock = new ReentrantLock();
                                            join(
                                                    start(
                                                            () -> {
                                                                lock.lock();
                                                                JmcAssume.assume(false);
                                                            }));
                                            seen(true);
                                        }));
        assertTrue(report.getTotalIterations() > 0);
        assertEquals(report.getTotalIterations(), report.getBlockedIterations());
    }

    /** No task waits, so nothing that shutdownNow() interrupts in Java could go on. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void shutdownNowBeforeTheAssumptionIsNotRefused(String strategy) throws Exception {
        allBlocked(
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.shutdownNow();
                    JmcAssume.assume(false);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aFailureBeforeTheAssumptionIsFound(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        strategy,
                                        () -> {
                                            Shared s = new Shared();
                                            start(
                                                    () -> {
                                                        s.x = 1;
                                                        JmcAssume.assume(false);
                                                    });
                                            seen(s.x == 1);
                                        }));
        assertTrue(e.getMessage().contains("seen"), e.getMessage());
    }

    /** The clean-up of the thread that is stopped first waits for the one that is stopped after it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aJoinInTheCleanUpDoesNotHang(String strategy) throws Exception {
        allBlocked(
                strategy,
                () -> {
                    Thread first = start(() -> JmcAssume.assume(false));
                    Thread second =
                            start(
                                    () -> {
                                        try {
                                            JmcAssume.assume(false);
                                        } finally {
                                            join(first);
                                        }
                                    });
                    join(second);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLoopThatCatchesTheStopEnds(String strategy) throws Exception {
        allBlocked(
                strategy,
                () -> {
                    Shared s = new Shared();
                    join(
                            start(
                                    () -> {
                                        while (true) {
                                            try {
                                                s.x++;
                                                JmcAssume.assume(false);
                                            } catch (RuntimeException e) {
                                                // tries again
                                            }
                                        }
                                    }));
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLoopOfMainThatCatchesTheStopEnds(String strategy) throws Exception {
        allBlocked(
                strategy,
                () -> {
                    Shared s = new Shared();
                    while (true) {
                        try {
                            s.x++;
                            JmcAssume.assume(false);
                        } catch (RuntimeException e) {
                            // tries again
                        }
                    }
                });
    }

    /** The second task has no worker in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aTaskBehindTheStoppedOneDoesNotHang(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    Shared s = new Shared();
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.execute(() -> JmcAssume.assume(false));
                    pool.execute(
                            () -> {
                                while (!s.set) {
                                    // nobody sets it
                                }
                            });
                    pool.shutdown();
                });
    }
}
