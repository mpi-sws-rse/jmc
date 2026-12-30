package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * A thread pool made by code that the agent leaves as it is runs its tasks on threads that JMC does
 * not control, so a task that fails would be lost. The use of such a pool through its class ends the
 * check, as it does through an interface.
 */
public class LibraryPoolTest {

    /**
     * The agent leaves this class as it is, so these are pools of the JDK. They are not in an
     * enum: a use of such a field of an enum is refused.
     */
    @JmcIgnoreInstrumentation
    private static final class Pools {
        static final ThreadPoolExecutor pool =
                new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        static final ScheduledThreadPoolExecutor scheduled = new ScheduledThreadPoolExecutor(1);
    }

    /**
     * The same pool in a field of the constant, which every execution would find as it was left.
     */
    private enum PoolOfConstant {
        ONE;

        final ExecutorService pool =
                new ThreadPoolExecutor(1, 1, 1, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(20)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/library-pool")
                                .build())
                .check(new JmcFunctionalTestTarget("pool", program::run));
    }

    private static void refused(String strategy, String call, Runnable program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program), call);
        assertEquals("not supported: java.util.concurrent." + call, e.getMessage());
    }

    private static void fail() {
        throw new AssertionError("the task has failed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void useThroughTheClass(String strategy) {
        refused(
                strategy,
                "ThreadPoolExecutor.execute(Runnable)",
                () -> Pools.pool.execute(LibraryPoolTest::fail));
        refused(
                strategy,
                "ThreadPoolExecutor.submit(Runnable)",
                () -> Pools.pool.submit(LibraryPoolTest::fail));
        refused(
                strategy,
                "ThreadPoolExecutor.getActiveCount()",
                () -> Pools.pool.getActiveCount());
        refused(
                strategy,
                "ScheduledThreadPoolExecutor.schedule(Runnable, long, TimeUnit)",
                () -> Pools.scheduled.schedule(LibraryPoolTest::fail, 1, TimeUnit.SECONDS));
        refused(
                strategy,
                "ThreadPoolExecutor.execute(Runnable)",
                () -> {
                    Consumer<Runnable> execute = Pools.pool::execute;
                    List.<Runnable>of(LibraryPoolTest::fail).forEach(execute);
                });
    }

    /** The read of the field comes before the call, so the message names the enum. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void poolInAFieldOfAConstant(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                check(
                                        strategy,
                                        () ->
                                                PoolOfConstant.ONE.pool.execute(
                                                        LibraryPoolTest::fail)));
        assertEquals(
                "not supported: enum "
                        + PoolOfConstant.class.getName()
                        + " has the field pool that can change (its type"
                        + " java.util.concurrent.ExecutorService can be changed): an enum"
                        + " constant is not created again in every execution, so a change in one"
                        + " execution is seen by the next",
                e.getMessage());
    }

    /** A pool that the program makes itself is JMC's, also through its class. */
    @Test
    public void poolOfTheProgram() throws Exception {
        for (String strategy : List.of("random", "pct", "trust")) {
            int[] ended = new int[1];
            JmcModelCheckerReport report =
                    check(
                            strategy,
                            () -> {
                                ThreadPoolExecutor pool =
                                        (ThreadPoolExecutor) Executors.newFixedThreadPool(1);
                                int[] n = new int[1];
                                try {
                                    pool.submit(() -> n[0] = 1).get();
                                } catch (Exception e) {
                                    throw new IllegalStateException(e);
                                }
                                pool.shutdown();
                                ended[0] += n[0];
                            });
            assertEquals(report.getTotalIterations(), ended[0], strategy);
        }
    }

    /** A replacement that is held as its superclass; what it does not model is refused. */
    @Test
    public void scheduledPoolOfTheProgram() throws Exception {
        for (String strategy : List.of("random", "pct", "trust")) {
            check(
                    strategy,
                    () -> {
                        ThreadPoolExecutor pool =
                                (ThreadPoolExecutor) Executors.newScheduledThreadPool(1);
                        pool.execute(() -> {});
                        pool.shutdown();
                    });
            refused(
                    strategy,
                    "ThreadPoolExecutor.getActiveCount()",
                    () ->
                            ((ThreadPoolExecutor) Executors.newScheduledThreadPool(1))
                                    .getActiveCount());
        }
    }
}
