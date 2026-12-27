package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** Threads whose class extends {@code Thread} through another class of the program. */
public class ThreadSubclassTest {

    /** Extends {@code Thread} itself. */
    private static class Base extends Thread {
        final AtomicInteger x;

        Base(AtomicInteger x) {
            this.x = x;
        }

        @Override
        public void run() {
            x.incrementAndGet();
        }
    }

    /** Inherits the method. */
    private static class Inherits extends Base {
        Inherits(AtomicInteger x) {
            super(x);
        }
    }

    /** Has its own method. */
    private static class Overrides extends Base {
        Overrides(AtomicInteger x) {
            super(x);
        }

        @Override
        public void run() {
            x.incrementAndGet();
        }
    }

    /** Has its own method and calls the inherited one. */
    private static class CallsSuper extends Base {
        CallsSuper(AtomicInteger x) {
            super(x);
        }

        @Override
        public void run() {
            x.incrementAndGet();
            super.run();
        }
    }

    /** One class further down, with a synchronized method. */
    private static class Third extends CallsSuper {
        Third(AtomicInteger x) {
            super(x);
        }

        @Override
        public synchronized void run() {
            super.run();
        }
    }

    /** Between {@code Thread} and a class with the method is one without it. */
    private abstract static class Empty extends Thread {}

    private static class BelowEmpty extends Empty {
        private final AtomicInteger x;

        BelowEmpty(AtomicInteger x) {
            this.x = x;
        }

        @Override
        public void run() {
            x.incrementAndGet();
        }
    }

    /** The method and the one that it overrides are synchronized. */
    private static class BothSynchronized extends Third {
        BothSynchronized(AtomicInteger x) {
            super(x);
        }

        @Override
        public synchronized void run() {
            super.run();
        }
    }

    /** The compiler gives {@link PublicThread} a method {@code run()} that calls this one. */
    static class Hidden extends Base {
        Hidden(AtomicInteger x) {
            super(x);
        }

        @Override
        public void run() {
            x.incrementAndGet();
        }
    }

    public static class PublicThread extends Hidden {
        PublicThread(AtomicInteger x) {
            super(x);
        }
    }

    /** Calls the inherited method in a lambda. */
    private static class SuperInLambda extends Base {
        SuperInLambda(AtomicInteger x) {
            super(x);
        }

        @Override
        public void run() {
            Runnable inherited = () -> super.run();
            inherited.run();
        }
    }

    private static Thread thread(String kind, AtomicInteger x) {
        return switch (kind) {
            case "Inherits" -> new Inherits(x);
            case "Overrides" -> new Overrides(x);
            case "CallsSuper" -> new CallsSuper(x);
            case "Third" -> new Third(x);
            case "BothSynchronized" -> new BothSynchronized(x);
            case "PublicThread" -> new PublicThread(x);
            case "SuperInLambda" -> new SuperInLambda(x);
            case "BelowEmpty" -> new BelowEmpty(x);
            default -> throw new IllegalArgumentException(kind);
        };
    }

    /** Main reads the counter, waits for the thread, and compares the last value. */
    private static void program(String kind, int increments) {
        AtomicInteger x = new AtomicInteger();
        Thread thread = thread(kind, x);
        thread.start();
        x.get();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (x.get() != increments) {
            throw new AssertionError("increments: " + x.get());
        }
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws Exception {
        JmcModelChecker checker =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(50)
                                .seed(1L)
                                .build());
        return assertTimeoutPreemptively(
                Duration.ofSeconds(30),
                () -> checker.check(new JmcFunctionalTestTarget("subclass", program::run)));
    }

    /** Main's first read sees the counter before or after each increment. */
    @ParameterizedTest
    @CsvSource({
        "Inherits, 1", "Overrides, 1", "CallsSuper, 2", "Third, 2", "BelowEmpty, 1", "PublicThread, 1",
        "SuperInLambda, 1", "BothSynchronized, 2"
    })
    public void trustExploresEveryExecution(String kind, int increments) throws Exception {
        JmcModelCheckerReport report = check("trust", () -> program(kind, increments));
        assertEquals(increments + 1, report.getTotalIterations(), "executions");
        assertEquals(0, report.getBlockedIterations(), "blocked executions");
    }

    @ParameterizedTest
    @CsvSource({
        "random, Overrides, 1", "random, CallsSuper, 2", "random, Third, 2",
        "random, BothSynchronized, 2", "random, PublicThread, 1", "random, SuperInLambda, 1",
        "pct, BothSynchronized, 2",
        "pct, Overrides, 1", "pct, CallsSuper, 2", "pct, Third, 2"
    })
    public void theCheckEnds(String strategy, String kind, int increments) throws Exception {
        JmcModelCheckerReport report = check(strategy, () -> program(kind, increments));
        assertEquals(50, report.getTotalIterations(), "iterations");
    }

    /** The failure of such a thread fails the check. */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    public void aFailureIsReported(String strategy) {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class, () -> check(strategy, ThreadSubclassTest::failing));
        assertTrue(thrown.getMessage().contains("in a subclass"), thrown.getMessage());
    }

    private static void failing() {
        Thread thread =
                new Overrides(new AtomicInteger()) {
                    @Override
                    public void run() {
                        super.run();
                        throw new AssertionError("in a subclass");
                    }
                };
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static class NoArguments extends Thread {
        @Override
        public void run() {}
    }

    /** The agent leaves this class out, but not its superclass. */
    @JmcIgnoreInstrumentation
    private static class LeftOut extends NoArguments {
        @Override
        public void run() {
            super.run();
            throw new AssertionError("in a class that is left out");
        }
    }

    private static class BelowLeftOut extends LeftOut {
        @Override
        public void run() {
            super.run();
        }
    }

    private static void refused(String strategy, Runnable program) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program));
        assertTrue(
                thrown.getMessage()
                        .startsWith("not supported: a thread with the method run() of " + LeftOut.class.getName()),
                thrown.getMessage());
    }

    /** Its method would run outside the task, and its failure would be missed. */
    @ParameterizedTest
    @CsvSource({"trust, false", "trust, true", "random, false", "random, true", "pct, false"})
    public void aClassThatIsLeftOutIsRefused(String strategy, boolean below) {
        refused(strategy, () -> (below ? new BelowLeftOut() : new LeftOut()).start());
    }

    /** The program catches the refusal. */
    @Test
    public void aCaughtRefusalEndsTheCheck() {
        refused(
                "random",
                () -> {
                    try {
                        new LeftOut().start();
                    } catch (RuntimeException e) {
                        // The check must not pass.
                    }
                });
    }

    /** A pool would not run the method. */
    @ParameterizedTest
    @CsvSource({
        "trust, execute", "random, execute", "random, submit", "random, submitWithResult"
    })
    public void aPoolRefusesAClassThatIsLeftOut(String strategy, String call) {
        refused(
                strategy,
                () -> {
                    Thread thread = new LeftOut();
                    ExecutorService pool = Executors.newSingleThreadExecutor();
                    switch (call) {
                        case "execute" -> pool.execute(thread);
                        case "submit" -> pool.submit(thread);
                        case "submitWithResult" -> pool.submit(thread, 1);
                        default -> throw new IllegalArgumentException(call);
                    }
                    pool.shutdown();
                });
    }

    /** Not visible outside this package, so the compiler gives {@link LeftOutWithBridge} a method. */
    static class HiddenNoArguments extends Thread {
        static int runs;

        @Override
        public void run() {
            runs++;
        }
    }

    @JmcIgnoreInstrumentation
    public static class LeftOutWithBridge extends HiddenNoArguments {}

    /** The method that the compiler has added only calls the one of the superclass. */
    @ParameterizedTest
    @ValueSource(strings = {"trust", "random"})
    public void aClassThatIsLeftOutWithoutAMethodRuns(String strategy) throws Exception {
        check(
                strategy,
                () -> {
                    HiddenNoArguments.runs = 0;
                    Thread thread = new LeftOutWithBridge();
                    thread.start();
                    try {
                        thread.join();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    assertEquals(1, HiddenNoArguments.runs, "runs");
                });
    }

    /** A class that is no thread keeps its method {@code run()}, also when it calls {@code super.run()}. */
    @Test
    public void otherClassesKeepTheirMethod() throws Exception {
        class First implements Runnable {
            int calls;

            @Override
            public void run() {
                calls++;
            }
        }
        class Second extends First {
            @Override
            public void run() {
                calls++;
                super.run();
            }
        }
        check(
                "trust",
                () -> {
                    Second second = new Second();
                    second.run();
                    if (second.calls != 2) {
                        throw new AssertionError("calls: " + second.calls);
                    }
                });
    }
}
