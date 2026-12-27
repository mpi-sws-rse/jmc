package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * {@code Future.get} with a time limit is refused, wherever it is called and whatever the program does
 * with the exception: a check would miss the executions in which the time runs out.
 */
@JmcIgnoreInstrumentation
public class TimedGetTest {

    private static final String REFUSED =
            "not supported: java.util.concurrent.Future.get with a time limit";

    /** The programs under check. */
    static final class Programs {

        private static ExecutorService pool(boolean scheduled) {
            return scheduled ? Executors.newScheduledThreadPool(2) : Executors.newFixedThreadPool(2);
        }

        static int submitted(boolean scheduled, long time) throws Exception {
            ExecutorService pool = pool(scheduled);
            int result = pool.submit(() -> 7).get(time, TimeUnit.SECONDS);
            pool.shutdown();
            return result;
        }

        static int scheduled() throws Exception {
            ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
            int result = pool.schedule(() -> 7, 1, TimeUnit.MILLISECONDS).get(1, TimeUnit.SECONDS);
            pool.shutdown();
            return result;
        }

        static int caught(boolean scheduled) throws Exception {
            ExecutorService pool = pool(scheduled);
            Future<Integer> future = pool.submit(() -> 7);
            int result = 0;
            try {
                result = future.get(1, TimeUnit.SECONDS);
            } catch (Exception e) {
                // As a program that goes on after a TimeoutException.
            }
            pool.shutdown();
            return result;
        }

        static int inATask(boolean scheduled) throws Exception {
            ExecutorService pool = pool(scheduled);
            Future<Integer> first = pool.submit(() -> 7);
            pool.submit(() -> first.get(1, TimeUnit.SECONDS));
            pool.shutdown();
            pool.awaitTermination(1, TimeUnit.SECONDS);
            return 0;
        }

        static int withoutLimit(boolean scheduled) throws Exception {
            ExecutorService pool = pool(scheduled);
            Future<Integer> future = pool.submit(() -> 7);
            int result = future.get();
            boolean before = pool.awaitTermination(1, TimeUnit.SECONDS);
            pool.shutdown();
            boolean after = pool.awaitTermination(1, TimeUnit.SECONDS);
            return result + (before ? 100 : 0) + (after ? 10 : 0);
        }
    }

    private interface Program {
        int run() throws Exception;
    }

    private static Set<Integer> results(String strategy, Program program) throws Exception {
        Set<Integer> results = new TreeSet<>();
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(20)
                                .seed(1L)
                                .reportPath(Files.createTempDirectory("jmc-timed-get").toString())
                                .debug(false)
                                .build());
        assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () ->
                        checker.check(
                                new JmcFunctionalTestTarget(
                                        "timed-get",
                                        () -> {
                                            try {
                                                results.add(program.run());
                                            } catch (RuntimeException e) {
                                                throw e;
                                            } catch (Exception e) {
                                                throw new IllegalStateException(e);
                                            }
                                        })));
        return results;
    }

    private static void refused(String strategy, Program program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> results(strategy, program));
        assertTrue(e.toString().contains(REFUSED), e.toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void ofASubmittedTask(String strategy) {
        for (boolean scheduled : new boolean[] {false, true}) {
            refused(strategy, () -> Programs.submitted(scheduled, 1));
            refused(strategy, () -> Programs.submitted(scheduled, 0));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void ofAScheduledTask(String strategy) {
        refused(strategy, Programs::scheduled);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void theProgramCatchesIt(String strategy) {
        refused(strategy, () -> Programs.caught(false));
        refused(strategy, () -> Programs.caught(true));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inATask(String strategy) {
        refused(strategy, () -> Programs.inATask(false));
        refused(strategy, () -> Programs.inATask(true));
    }

    /** get() has no limit; awaitTermination() is false before the shutdown and true after it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void withoutLimit(String strategy) throws Exception {
        assertEquals(Set.of(17), results(strategy, () -> Programs.withoutLimit(false)));
        assertEquals(Set.of(17), results(strategy, () -> Programs.withoutLimit(true)));
    }
}
