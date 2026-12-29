package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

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
        throwsAsStarted(() -> t.start());
    }

    private static void throwsAsStarted(Runnable start) {
        boolean thrown = false;
        try {
            start.run();
        } catch (IllegalThreadStateException e) {
            thrown = true;
        }
        if (!thrown) {
            throw new AssertionError("started again");
        }
    }

    /** In Java the start of either thread can be the one that fails. */
    static void twoStarters() {
        Thread h = new Thread(() -> {});
        Thread a = new Thread(() -> startOrCatch(h));
        a.start();
        startOrCatch(h);
        try {
            a.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    private static void startOrCatch(Thread t) {
        try {
            t.start();
        } catch (IllegalThreadStateException e) {
            // the other was first
        }
    }

    static void startsItself() {
        Thread t = new Thread(() -> throwsAsStarted(() -> Thread.currentThread().start()));
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    static void processes() {
        MpThread p = new MpThread(() -> {}, "p");
        p.start();
        throwsAsStarted(() -> p.start());
        try {
            p.join1();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        throwsAsStarted(() -> p.start());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void correct(String strategy) throws Exception {
        check(strategy, StartTwiceTest::twice);
        check(strategy, StartTwiceTest::startsItself);
    }

    @ParameterizedTest
    @ValueSource(strings = {"must", "mp-state"})
    void correctProcesses(String strategy) throws Exception {
        check(strategy, StartTwiceTest::processes);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void startsOfTwoTasksAreRefused(String strategy) {
        String message =
                assertThrows(
                                JmcCheckerException.class,
                                () -> check(strategy, StartTwiceTest::twoStarters))
                        .getMessage();
        assertTrue(
                message.contains(
                        "not supported: java.lang.Thread.start() of a thread that another thread has"
                                + " started"),
                message);
    }

    private static void check(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10)
                        .timeout(Duration.ofSeconds(60))
                        .reportPath("build/test-results/start-twice")
                        .build();
        new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("twice", program));
    }
}
