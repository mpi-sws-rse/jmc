package org.mpi_sws.jmc.test.atomic;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An atomic update of one thread against {@code set} of another. The outcomes are exactly those of
 * the two orders of the two calls: {@code set} does not come between the read and the write of the
 * update. An outcome is the result of the update and the value at the end.
 */
public class AtomicSetTest {

    private interface Program {
        String run() throws InterruptedException;
    }

    private static void check(Set<String> expected, Program program) throws Exception {
        for (String strategy : new String[] {"random", "trust"}) {
            Set<String> seen = new TreeSet<>();
            new JmcModelChecker(
                            new JmcCheckerConfiguration.Builder()
                                    .numIterations(200)
                                    .strategyType(strategy)
                                    .seed(1L)
                                    .reportPath("build/test-results/jmc-report")
                                    .build())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "atomic-set",
                                    () -> {
                                        try {
                                            seen.add(program.run());
                                        } catch (InterruptedException e) {
                                            throw new IllegalStateException(e);
                                        }
                                    }));
            assertEquals(expected, seen, strategy);
        }
    }

    private static void both(Runnable first, Runnable second) throws InterruptedException {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        a.join();
        b.join();
    }

    @Test
    void integerGetAndIncrement() throws Exception {
        check(
                Set.of("0 5", "5 6"),
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    int[] r = new int[1];
                    both(() -> r[0] = x.getAndIncrement(), () -> x.set(5));
                    return r[0] + " " + x.get();
                });
    }

    /** The result is read after the write, so {@code set} must not come before that read either. */
    @Test
    void integerIncrementAndGet() throws Exception {
        check(
                Set.of("1 5", "6 6"),
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    int[] r = new int[1];
                    both(() -> r[0] = x.incrementAndGet(), () -> x.set(5));
                    return r[0] + " " + x.get();
                });
    }

    @Test
    void integerCompareAndSet() throws Exception {
        check(
                Set.of("true 5", "false 5"),
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    boolean[] r = new boolean[1];
                    both(() -> r[0] = x.compareAndSet(0, 1), () -> x.set(5));
                    return r[0] + " " + x.get();
                });
    }

    @Test
    void longGetAndAdd() throws Exception {
        check(
                Set.of("0 5", "5 7"),
                () -> {
                    AtomicLong x = new AtomicLong(0);
                    long[] r = new long[1];
                    both(() -> r[0] = x.getAndAdd(2), () -> x.set(5));
                    return r[0] + " " + x.get();
                });
    }

    /** With two values a {@code set} inside the update cannot be seen; this is the plain behaviour. */
    @Test
    void booleanCompareAndSet() throws Exception {
        check(
                Set.of("true true", "false true"),
                () -> {
                    AtomicBoolean x = new AtomicBoolean(false);
                    boolean[] r = new boolean[1];
                    both(() -> r[0] = x.compareAndSet(false, true), () -> x.set(true));
                    return r[0] + " " + x.get();
                });
    }

    @Test
    void referenceGetAndSet() throws Exception {
        check(
                Set.of("a c", "c b"),
                () -> {
                    AtomicReference<String> x = new AtomicReference<>("a");
                    String[] r = new String[1];
                    both(() -> r[0] = x.getAndSet("b"), () -> x.set("c"));
                    return r[0] + " " + x.get();
                });
    }
}
