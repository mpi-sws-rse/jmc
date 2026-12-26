package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/**
 * An attempt to take a lock and the queries of a lock end the check under trust and must, wherever
 * the program makes them; the random strategy answers them.
 */
public class LockQueriesTest {

    // No fields: this class is instrumented, and an access between two checks is an error.
    private static List<String> queries() {
        return List.of("tryLock()", "isLocked()", "isHeldByCurrentThread()");
    }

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

    /** Asks in main or in a thread, may catch what the query throws, and fails if it goes on after it. */
    private static void program(String query, boolean inThread, boolean caught) {
        ReentrantLock lock = new ReentrantLock();
        boolean[] asked = new boolean[1];
        Runnable body =
                () -> {
                    try {
                        ask(query, lock);
                    } catch (RuntimeException e) {
                        if (!caught) {
                            throw e;
                        }
                    }
                    asked[0] = true;
                };
        if (inThread) {
            Thread thread = new Thread(body);
            thread.start();
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        } else {
            body.run();
        }
        if (asked[0]) {
            throw new AssertionError("asked");
        }
    }

    private static String result(String strategy, String query, boolean inThread, boolean caught) {
        JmcCheckerConfiguration.Builder configuration =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(20)
                        .seed(1L)
                        .reportPath("build/test-results/lock-queries");
        if (strategy.equals("coverage")) {
            configuration.strategyConstructor(
                    c ->
                            new MeasureGraphCoverageStrategy(
                                    new TrustStrategy(),
                                    MeasureGraphCoverageStrategyConfig.builder()
                                            .recordPath("build/test-results/lock-queries-coverage")
                                            .recordPerIteration()
                                            .build()));
        } else {
            configuration.strategyType(strategy);
        }
        return assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(configuration.build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "queries",
                                                        () -> program(query, inThread, caught))),
                        strategy + " " + query + " " + inThread + " " + caught)
                .getMessage();
    }

    private static void refused(String strategy, String name) {
        for (String query : queries()) {
            for (boolean inThread : new boolean[] {false, true}) {
                for (boolean caught : new boolean[] {false, true}) {
                    assertEquals(
                            "not supported: java.util.concurrent.locks.ReentrantLock."
                                    + query
                                    + " under "
                                    + name,
                            result(strategy, query, inThread, caught));
                }
            }
        }
    }

    @Test
    void refusedUnderTrust() {
        refused("trust", "trust");
    }

    /** The strategy is wrapped when the coverage of trust is measured. */
    @Test
    void refusedUnderTrustWithCoverage() {
        refused("coverage", "trust");
    }

    @Test
    void refusedUnderMust() {
        refused("must", "must");
    }

    @Test
    void answeredUnderRandom() {
        for (String query : queries()) {
            for (boolean inThread : new boolean[] {false, true}) {
                String message = result("random", query, inThread, false);
                assertTrue(message.endsWith("asked"), message);
            }
        }
    }
}
