package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** The agent makes no events in a class with a finalizer: the result of a check that uses one says so. */
public class FinalizerClassTest {

    /** A counter without a lock. */
    static class Counter {
        int n;

        void add() {
            int old = n;
            n = old + 1;
        }
    }

    /** The same with a finalizer. */
    static class WithFinalizer {
        int n;

        void add() {
            int old = n;
            n = old + 1;
        }

        @SuppressWarnings({"checkstyle:NoFinalizer", "deprecation", "removal"})
        @Override
        protected void finalize() {}
    }

    /** A method: a test class with a static initializer cannot run with managed static initialization. */
    private static String reason() {
        return "the code of the class " + WithFinalizer.class.getName() + " is not tracked, because it has a finalizer";
    }

    private static void twice(Runnable add) {
        Thread other = new Thread(add);
        other.start();
        add.run();
        try {
            other.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JmcModelCheckerReport check(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(100).seed(1L).build();
        return new JmcModelChecker(config).check(new JmcFunctionalTestTarget("finalizer", program));
    }

    private static void says(boolean used, String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        JmcModelCheckerReport report = check(strategy, program);
        assertEquals(used, report.getLimits().contains(reason()), report.getLimits().toString());
        assertEquals(used && strategy.equals("trust") ? reason() : null, report.getIncomplete());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void theResultNamesTheClass(String strategy) throws JmcCheckerException {
        says(true, strategy, () -> twice(new WithFinalizer()::add));
        WithFinalizer before = new WithFinalizer();
        says(true, strategy, () -> twice(before::add));
        // Its constructor does nothing.
        says(false, strategy, WithFinalizer::new);
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void withoutTheClassNothingIsSaid(String strategy) throws JmcCheckerException {
        says(false, strategy, () -> twice(() -> {}));
        assertThrows(
                JmcCheckerException.class,
                () ->
                        check(
                                strategy,
                                () -> {
                                    Counter counter = new Counter();
                                    twice(counter::add);
                                    if (counter.n != 2) {
                                        throw new AssertionError("a lost update");
                                    }
                                }));
    }

    /** An enum with a field that can change. */
    enum Level {
        ONE;

        int n;
    }

    /** Has a finalizer and reads the field of the enum. */
    static class ReadsLevel {
        int read() {
            return Level.ONE.n;
        }

        @SuppressWarnings({"checkstyle:NoFinalizer", "deprecation", "removal"})
        @Override
        protected void finalize() {}
    }

    /** The class gets both kinds of calls. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void stateOfAnEnumIsRefusedInTheClassToo(String strategy) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, () -> new ReadsLevel().read()));
        assertTrue(
                e.getMessage().contains("enum " + Level.class.getName() + " has the field n that can change"),
                e.getMessage());
    }

    /** An object of an earlier time is finalized while a check runs that does not use its class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void theFinalizerOfAnOldObjectIsNoReason(String strategy) throws JmcCheckerException {
        Collector.begin();
        for (int i = 0; i < 100; i++) {
            new Closing();
        }
        JmcModelCheckerReport report = check(strategy, () -> twice(Collector::collect));
        assertTrue(Collector.isDone(), "too few finalizers have run");
        assertEquals(List.of(), report.getLimits());
        assertEquals(null, report.getIncomplete());
    }

    /** Closes itself, as streams do. */
    static class Closing {
        void close() {
            Collector.closed();
        }

        @SuppressWarnings({"checkstyle:NoFinalizer", "deprecation", "removal"})
        @Override
        protected void finalize() {
            close();
        }
    }

    /** Lets the JVM collect the objects. */
    @JmcIgnoreInstrumentation
    static final class Collector {
        private static final AtomicInteger CLOSED = new AtomicInteger();

        static void begin() {
            CLOSED.set(0);
        }

        static boolean isDone() {
            return CLOSED.get() == 100;
        }

        static void closed() {
            CLOSED.incrementAndGet();
        }

        /** Waits until the 100 objects are closed, at most 10 seconds. */
        static void collect() {
            for (int i = 0; !isDone() && i < 100; i++) {
                System.gc();
                LockSupport.parkNanos(100_000_000);
            }
        }
    }
}
