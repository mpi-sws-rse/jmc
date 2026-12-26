package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * An attempt to take a lock and the queries of a lock end the check under trust and must, wherever
 * the program makes them and whatever it does with the exception they throw, also when the coverage
 * of trust is measured. The estimators built on trust end the check in the same way, and their
 * refusal names trust. The strategies random and pct answer the calls.
 *
 * <p>This class is not instrumented; the program under check is {@link Program}.
 */
@JmcIgnoreInstrumentation
public class LockQueriesTest {

    /** The calls, as the message of a refusal names them. */
    private static final List<String> QUERIES =
            List.of("tryLock()", "isLocked()", "isHeldByCurrentThread()");

    /** What the program does with the exception of the call. */
    private static final List<String> HANDLINGS = List.of("escapes", "caught", "wrapped");

    /** Ends a check in which no task can run. */
    private static final Duration LIMIT = Duration.ofSeconds(30);

    /** What one program did. Not instrumented, so a mark is no event of the check. */
    @JmcIgnoreInstrumentation
    private static final class Marks {
        private volatile int reached;
        private volatile boolean answered;
        private volatile Throwable thrown;
        private volatile boolean wentOn;

        /** The next thing the program does is the call. */
        void reach() {
            reached++;
        }

        /** The call returned. */
        void answer() {
            answered = true;
        }

        /** The call threw the exception. */
        void fail(Throwable e) {
            thrown = e;
        }

        /** The program goes on after the call or after the catch of its exception. */
        void goOn() {
            wentOn = true;
        }

        /** Whether the call returned. */
        boolean isAnswered() {
            return answered;
        }
    }

    /** The program under check. */
    static final class Program {

        private Program() {}

        private static void ask(String query, ReentrantLock lock) {
            switch (query) {
                case "tryLock()" -> {
                    if (lock.tryLock()) {
                        lock.unlock();
                    }
                }
                case "isLocked()" -> lock.isLocked();
                default -> lock.isHeldByCurrentThread();
            }
        }

        /** Makes the call; lets its exception escape, catches it, or throws another one for it. */
        private static void body(String query, String handling, ReentrantLock lock, Marks marks) {
            marks.reach();
            try {
                ask(query, lock);
                marks.answer();
            } catch (RuntimeException e) {
                marks.fail(e);
                if (handling.equals("escapes")) {
                    throw e;
                }
                if (handling.equals("wrapped")) {
                    throw new IllegalStateException("of the program", e);
                }
            }
            marks.goOn();
        }

        /**
         * Makes the call in main, in a worker that main joins, or in the run method of a thread
         * object that main calls itself. Fails an assertion if the call is answered, and does not
         * fail if its exception is caught.
         */
        static void run(String query, String place, String handling, Marks marks) {
            ReentrantLock lock = new ReentrantLock();
            Runnable body = () -> body(query, handling, lock, marks);
            switch (place) {
                case "main" -> body.run();
                case "inline" -> new Thread(body).run();
                default -> {
                    Thread worker = new Thread(body);
                    worker.start();
                    try {
                        worker.join();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
            if (marks.isAnswered()) {
                throw new AssertionError("asked");
            }
        }
    }

    /** Wraps a strategy to measure its coverage; the files go to the directory. */
    private static SchedulingStrategy measured(SchedulingStrategy strategy, Path directory) {
        return new MeasureGraphCoverageStrategy(
                strategy,
                MeasureGraphCoverageStrategyConfig.builder()
                        .recordPath(directory.toString())
                        .recordPerIteration()
                        .build());
    }

    /**
     * The configuration of a check.
     *
     * <p>A thread object whose run method main calls is a task of its own, and main cannot run
     * until that task has ended: trust then has to choose the youngest task (LIFO). One iteration
     * is enough for that program, which has one order.
     *
     * @param strategy the name of the strategy
     * @param wrappers how many times trust is wrapped to measure its coverage; 0 for the others
     * @param place where the program makes the call
     * @param directory an empty directory for the files of this check
     */
    private static JmcCheckerConfiguration configuration(
            String strategy, int wrappers, String place, Path directory) throws Exception {
        boolean inline = place.equals("inline");
        TrustStrategy.SchedulingPolicy policy =
                inline ? TrustStrategy.SchedulingPolicy.LIFO : TrustStrategy.SchedulingPolicy.FIFO;
        String report = directory.resolve("report").toString();
        JmcCheckerConfiguration.Builder configuration =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(inline ? 1 : 20)
                        .seed(1L)
                        .strategyType(strategy)
                        .schedulingPolicy(policy)
                        .reportPath(report);
        if (wrappers > 0) {
            assertEquals("trust", strategy, "the strategy whose coverage is measured");
            configuration.strategyConstructor(
                    c -> {
                        SchedulingStrategy wrapped = new TrustStrategy(1L, policy, false, report);
                        for (int i = 0; i < wrappers; i++) {
                            wrapped = measured(wrapped, directory.resolve("coverage-" + i));
                        }
                        return wrapped;
                    });
        }
        return configuration.build();
    }

    /** Checks the program, which must fail, and returns what the check ended with. */
    private static JmcCheckerException failure(
            JmcCheckerConfiguration configuration,
            String query,
            String place,
            String handling,
            Marks marks,
            String row) {
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "queries", () -> Program.run(query, place, handling, marks));
        return assertTimeoutPreemptively(
                LIMIT,
                () -> {
                    return assertThrows(
                            JmcCheckerException.class,
                            () -> new JmcModelChecker(configuration).check(target),
                            row);
                },
                row);
    }

    /**
     * Every call is refused at the place, whatever the program does with the exception. The program
     * reaches the call once, gets the refusal from it, goes on only if it catches that, and the
     * check ends with the refusal.
     */
    private static void refused(String strategy, int wrappers, String place, Path directory)
            throws Exception {
        refused(strategy, strategy, wrappers, place, directory);
    }

    /** The same for an estimator built on trust, whose refusal names trust. */
    private static void refusedAsTrust(String estimator, String place, Path directory)
            throws Exception {
        refused(estimator, "trust", 0, place, directory);
    }

    /** As above; the refusal names the strategy {@code named}. */
    private static void refused(
            String strategy, String named, int wrappers, String place, Path directory)
            throws Exception {
        for (String query : QUERIES) {
            for (String handling : HANDLINGS) {
                String row = String.join(" ", strategy, "" + wrappers, query, place, handling);
                Marks marks = new Marks();
                JmcCheckerException thrown =
                        failure(
                                configuration(
                                        strategy,
                                        wrappers,
                                        place,
                                        Files.createTempDirectory(directory, "check")),
                                query,
                                place,
                                handling,
                                marks,
                                row);
                assertEquals(1, marks.reached, row + ": times the call was reached");
                assertFalse(marks.answered, row + ": the call returned");
                assertNotNull(marks.thrown, row + ": the call threw nothing");
                assertEquals(JmcUnsupportedFeatureException.class, marks.thrown.getClass(), row);
                assertEquals(handling.equals("caught"), marks.wentOn, row + ": went on");
                assertEquals(
                        "not supported: java.util.concurrent.locks.ReentrantLock."
                                + query
                                + " under "
                                + named,
                        thrown.getMessage(),
                        row);
                assertNotNull(thrown.getCause(), row + ": no cause");
                assertEquals(
                        JmcUnsupportedFeatureException.class, thrown.getCause().getClass(), row);
            }
        }
    }

    /** Every call is answered in main and in a worker, and the program goes on after it. */
    private static void answered(String strategy, Path directory) throws Exception {
        for (String query : QUERIES) {
            for (String place : List.of("main", "worker")) {
                String row = String.join(" ", strategy, query, place);
                Marks marks = new Marks();
                JmcCheckerException thrown =
                        failure(
                                configuration(
                                        strategy,
                                        0,
                                        place,
                                        Files.createTempDirectory(directory, "check")),
                                query,
                                place,
                                "escapes",
                                marks,
                                row);
                assertEquals(1, marks.reached, row + ": times the call was reached");
                assertTrue(marks.answered, row + ": the call did not return");
                assertTrue(marks.wentOn, row + ": the program did not go on");
                assertTrue(thrown.getMessage().endsWith("asked"), row + ": " + thrown);
            }
        }
    }

    /** Main makes the call under trust. */
    @Test
    void refusedInMainUnderTrust(@TempDir Path directory) throws Exception {
        refused("trust", 0, "main", directory);
    }

    /** A worker makes the call under trust. */
    @Test
    void refusedInAWorkerUnderTrust(@TempDir Path directory) throws Exception {
        refused("trust", 0, "worker", directory);
    }

    /** Main runs a thread object itself, whose body makes the call under trust. */
    @Test
    void refusedInAnInlineRunUnderTrust(@TempDir Path directory) throws Exception {
        refused("trust", 0, "inline", directory);
    }

    /** Main makes the call when the coverage of trust is measured. */
    @Test
    void refusedInMainUnderMeasuredTrust(@TempDir Path directory) throws Exception {
        refused("trust", 1, "main", directory);
    }

    /** A worker makes the call when the coverage of trust is measured. */
    @Test
    void refusedInAWorkerUnderMeasuredTrust(@TempDir Path directory) throws Exception {
        refused("trust", 1, "worker", directory);
    }

    /** The body of an inline run makes the call when the coverage of trust is measured. */
    @Test
    void refusedInAnInlineRunUnderMeasuredTrust(@TempDir Path directory) throws Exception {
        refused("trust", 1, "inline", directory);
    }

    /** Main makes the call when trust is wrapped twice to measure its coverage. */
    @Test
    void refusedInMainUnderTrustMeasuredTwice(@TempDir Path directory) throws Exception {
        refused("trust", 2, "main", directory);
    }

    /** A worker makes the call when trust is wrapped twice to measure its coverage. */
    @Test
    void refusedInAWorkerUnderTrustMeasuredTwice(@TempDir Path directory) throws Exception {
        refused("trust", 2, "worker", directory);
    }

    /** The body of an inline run makes the call when trust is wrapped twice. */
    @Test
    void refusedInAnInlineRunUnderTrustMeasuredTwice(@TempDir Path directory) throws Exception {
        refused("trust", 2, "inline", directory);
    }

    /** Main makes the call under trust-estimation. */
    @Test
    void refusedInMainUnderTrustEstimation(@TempDir Path directory) throws Exception {
        refusedAsTrust("trust-estimation", "main", directory);
    }

    /** A worker makes the call under trust-estimation. */
    @Test
    void refusedInAWorkerUnderTrustEstimation(@TempDir Path directory) throws Exception {
        refusedAsTrust("trust-estimation", "worker", directory);
    }

    /** The body of an inline run makes the call under trust-estimation. */
    @Test
    void refusedInAnInlineRunUnderTrustEstimation(@TempDir Path directory) throws Exception {
        refusedAsTrust("trust-estimation", "inline", directory);
    }

    /** Main makes the call under wg-trust-estimation. */
    @Test
    void refusedInMainUnderWgTrustEstimation(@TempDir Path directory) throws Exception {
        refusedAsTrust("wg-trust-estimation", "main", directory);
    }

    /** A worker makes the call under wg-trust-estimation. */
    @Test
    void refusedInAWorkerUnderWgTrustEstimation(@TempDir Path directory) throws Exception {
        refusedAsTrust("wg-trust-estimation", "worker", directory);
    }

    /** The body of an inline run makes the call under wg-trust-estimation. */
    @Test
    void refusedInAnInlineRunUnderWgTrustEstimation(@TempDir Path directory) throws Exception {
        refusedAsTrust("wg-trust-estimation", "inline", directory);
    }

    /** Main makes the call under testor. */
    @Test
    void refusedInMainUnderTestor(@TempDir Path directory) throws Exception {
        refusedAsTrust("testor", "main", directory);
    }

    /** A worker makes the call under testor. */
    @Test
    void refusedInAWorkerUnderTestor(@TempDir Path directory) throws Exception {
        refusedAsTrust("testor", "worker", directory);
    }

    /** The body of an inline run makes the call under testor. */
    @Test
    void refusedInAnInlineRunUnderTestor(@TempDir Path directory) throws Exception {
        refusedAsTrust("testor", "inline", directory);
    }

    /** Main makes the call under must. */
    @Test
    void refusedInMainUnderMust(@TempDir Path directory) throws Exception {
        refused("must", 0, "main", directory);
    }

    /** A worker makes the call under must. */
    @Test
    void refusedInAWorkerUnderMust(@TempDir Path directory) throws Exception {
        refused("must", 0, "worker", directory);
    }

    /**
     * Main runs a thread object itself, whose body makes the call under must. The strategy must
     * schedules no task after main calls {@code run()} of a thread object directly, so the program
     * does not reach the call and the check does not end.
     */
    @Test
    @Disabled(
            "The strategy must schedules no task after main calls run() of a thread object"
                    + " directly, so the program stops before the call and the check does not end.")
    void refusedInAnInlineRunUnderMust(@TempDir Path directory) throws Exception {
        refused("must", 0, "inline", directory);
    }

    /** The strategy random answers the calls. */
    @Test
    void answeredUnderRandom(@TempDir Path directory) throws Exception {
        answered("random", directory);
    }

    /** The strategy pct answers the calls. */
    @Test
    void answeredUnderPct(@TempDir Path directory) throws Exception {
        answered("pct", directory);
    }
}
