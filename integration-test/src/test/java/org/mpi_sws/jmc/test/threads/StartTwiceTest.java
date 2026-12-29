package org.mpi_sws.jmc.test.threads;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/** The second start of a thread throws, and a program that catches the exception goes on. */
class StartTwiceTest {

    static class Cell {
        int n;
    }

    static void twice() {
        Cell c = new Cell();
        Thread t = new Thread(() -> c.n++);
        t.start();
        startAgain(t);
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        startAgain(t);
        if (c.n != 1) {
            throw new AssertionError("run " + c.n + " times");
        }
    }

    private static void startAgain(Thread t) {
        boolean thrown = false;
        try {
            t.start();
        } catch (IllegalThreadStateException e) {
            thrown = true;
        }
        if (!thrown) {
            throw new AssertionError("started again");
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void correct(String strategy) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10)
                        .timeout(Duration.ofSeconds(60))
                        .reportPath("build/test-results/start-twice")
                        .build();
        new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("twice", StartTwiceTest::twice));
    }
}
