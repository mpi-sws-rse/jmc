package org.mpi_sws.jmc.test.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * The strategies without events for array elements say so if threads share an element, and only then: a limit
 * that stands in every result is not read.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SharedArrayLimitTest {

    @TempDir Path reports;

    private int field;

    private volatile boolean ready;

    private List<String> limits(String strategy, Runnable program) throws Exception {
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .seed(1L)
                                        .numIterations(200)
                                        .reportPath(reports.toString())
                                        .build())
                        .check(new JmcFunctionalTestTarget("array", program::run));
        assertEquals(200, report.getTotalIterations());
        return report.getLimits();
    }

    private static void run(Runnable... bodies) {
        Thread[] threads = new Thread[bodies.length];
        for (int i = 0; i < bodies.length; i++) {
            threads[i] = new Thread(bodies[i]);
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private void program(String name) {
        int[] a = new int[2];
        switch (name) {
            // Shared: a thread writes what another one uses.
            case "lost update" -> run(() -> a[0] = a[0] + 1, () -> a[0] = a[0] + 1);
            case "write and read" -> run(() -> a[1] = 1, () -> field = a[1]);
            case "clone" -> run(() -> a[1] = 1, () -> field = a.clone()[0]);
            case "arraycopy" -> run(() -> a[1] = 1, () -> System.arraycopy(new int[2], 0, a, 0, 2));
            case "fill" -> run(() -> Arrays.fill(a, 1), () -> field = a[0]);
            case "sort" -> run(() -> Arrays.sort(a), () -> field = a[0]);
            case "equals" -> run(() -> a[1] = 1, () -> Arrays.equals(a, new int[2]));
            case "toArray" -> {
                Object[] o = new Object[3];
                run(() -> List.of("x").toArray(o), () -> field = o[1] == null ? 0 : 1);
            }
            case "enum" -> ArrayMethodPrograms.Register.ONE.increment();
            case "enum copy" -> ArrayMethodPrograms.Register.ONE.copy();
            // Not shared.
            case "threads in an array" -> run(() -> field = 1, () -> field = 2);
            case "variable arguments" -> run(() -> String.format("%d %d", 1, 2), () -> String.format("%s", "x"));
            case "own slots" -> {
                run(() -> a[0] = 1, () -> a[1] = 2);
                field = a[0] + a[1];
            }
            case "filled before" -> {
                a[0] = 1;
                Arrays.fill(a, 3);
                run(() -> field = a[0], () -> field = a[0] + a[1]);
            }
            case "lock" -> {
                Object lock = new Object();
                Runnable add =
                        () -> {
                            synchronized (lock) {
                                a[0]++;
                            }
                        };
                run(add, add);
            }
            case "volatile" -> {
                ready = false;
                run(
                        () -> {
                            a[0] = 1;
                            ready = true;
                        },
                        () -> {
                            if (ready) {
                                field = a[0];
                            }
                        });
            }
            case "atomic" -> {
                AtomicInteger next = new AtomicInteger();
                run(
                        () -> {
                            a[0] = 1;
                            next.set(1);
                        },
                        () -> {
                            if (next.get() == 1) {
                                field = a[0];
                            }
                        });
            }
            case "latch" -> {
                CountDownLatch done = new CountDownLatch(1);
                new Thread(
                                () -> {
                                    a[0] = 1;
                                    done.countDown();
                                })
                        .start();
                try {
                    done.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                field = a[0];
            }
            case "pool" -> {
                ExecutorService pool = Executors.newFixedThreadPool(2);
                try {
                    Future<?> one = pool.submit(() -> a[0] = 1);
                    Future<?> two = pool.submit(() -> a[1] = 1);
                    one.get();
                    two.get();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                field = a[0] + a[1];
                pool.shutdown();
            }
            case "own arrays" -> {
                Runnable own =
                        () -> {
                            int[] b = {2, 1};
                            Arrays.sort(b);
                        };
                run(own, own);
            }
            default -> throw new IllegalArgumentException(name);
        }
    }

    @ParameterizedTest
    @CsvSource({
        "random, lost update", "pct, lost update", "fair-pct, lost update", "random, write and read",
        "random, clone", "random, arraycopy", "random, fill", "random, sort", "random, equals", "random, toArray",
        "random, enum", "random, enum copy"
    })
    void shared(String strategy, String program) throws Exception {
        List<String> limits = limits(strategy, () -> program(program));
        assertEquals(1, limits.size(), limits.toString());
        assertTrue(limits.get(0).startsWith("Tasks share elements of an array"), limits.toString());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "threads in an array", "variable arguments", "own slots", "filled before", "own arrays",
                "lock", "volatile", "atomic", "latch", "pool"
            })
    void notShared(String program) throws Exception {
        for (String strategy : List.of("random", "pct", "fair-pct")) {
            assertEquals(List.of(), limits(strategy, () -> program(program)), strategy);
        }
    }

    /** trust sees the accesses. */
    @ParameterizedTest
    @ValueSource(strings = {"write and read", "clone"})
    void notUnderTrust(String program) throws Exception {
        assertEquals(
                List.of(),
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType("trust")
                                        .numIterations(200)
                                        .reportPath(reports.toString())
                                        .build())
                        .check(new JmcFunctionalTestTarget("array", () -> program(program)))
                        .getLimits());
    }
}
