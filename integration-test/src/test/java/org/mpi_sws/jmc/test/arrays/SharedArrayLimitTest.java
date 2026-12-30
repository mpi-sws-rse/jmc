package org.mpi_sws.jmc.test.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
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
            join(thread);
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The code of an enum has no events. */
    enum Table {
        A,
        B;

        private static final Table[] ALL = values();
        static final String[] NAMES = {"a", "b"};
        private final int[] count = new int[1];
        private final long[] wide = new long[1];

        static Table of(int i) {
            return ALL[i];
        }

        void increment() {
            count[0]++;
        }

        void addWide() {
            wide[0] = wide[0] + 1L;
        }

        void set() {
            NAMES[0] = "a";
        }
    }

    private static void fill(int[] b, int from, int to) {
        for (int i = from; i < to; i++) {
            b[i] = 1;
        }
    }

    private static void everySecond(int[] b, int from) {
        for (int i = from; i < b.length; i += 2) {
            b[i] = 1;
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
            case "two locks" -> {
                Object one = new Object();
                Object two = new Object();
                run(
                        () -> {
                            synchronized (one) {
                                a[0]++;
                            }
                        },
                        () -> {
                            synchronized (two) {
                                a[0]++;
                            }
                        });
            }
            case "with main" -> {
                Thread t = new Thread(() -> a[0]++);
                t.start();
                a[0]++;
                join(t);
            }
            case "enum" -> run(Table.A::increment, Table.A::increment);
            case "enum, wide" -> run(Table.A::addWide, Table.A::addWide);
            case "enum, object" -> run(Table.A::set, () -> field = Table.NAMES[0].length());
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
            case "halves" -> {
                int[] b = new int[2500];
                run(() -> fill(b, 0, 1250), () -> fill(b, 1250, 2500));
            }
            case "even and odd" -> {
                int[] b = new int[600];
                run(() -> everySecond(b, 0), () -> everySecond(b, 1));
            }
            case "clean-up" -> {
                Object lock = new Object();
                run(
                        () -> {
                            synchronized (lock) {
                                try {
                                    while (!ready) {
                                        lock.wait();
                                    }
                                } catch (InterruptedException e) {
                                    throw new IllegalStateException(e);
                                } finally {
                                    a[0] = 0;
                                }
                            }
                        },
                        () -> {
                            synchronized (lock) {
                                a[0] = 1;
                            }
                        });
            }
            case "terminated pool" -> {
                ExecutorService pool = Executors.newFixedThreadPool(1);
                pool.execute(() -> a[0] = 1);
                pool.shutdown();
                while (!pool.isTerminated()) {
                    // looks again
                }
                field = a[0];
            }
            case "failed store" -> {
                Object[] o = new String[1];
                run(
                        () -> {
                            try {
                                o[0] = 1;
                            } catch (ArrayStoreException e) {
                                field = 1;
                            }
                        },
                        () -> field = o[0] == null ? 0 : 1);
            }
            case "many arrays" -> {
                for (int i = 0; i < 20_000; i++) {
                    byte[] b = new byte[1024];
                    b[0] = 1;
                }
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
            case "enum table" -> run(() -> field = Table.of(1).ordinal(), () -> field = Table.of(0).ordinal());
            case "enum, one thread" -> {
                Table.A.increment();
                Table.A.addWide();
                Table.A.set();
                run(() -> field = 1);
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
        "random, two locks", "random, with main", "random, enum", "random, 'enum, wide'", "random, 'enum, object'"
    })
    void shared(String strategy, String program) throws Exception {
        List<String> limits = limits(strategy, () -> program(program));
        assertEquals(1, limits.size(), limits.toString());
        assertTrue(limits.get(0).startsWith("Tasks share elements of an array"), limits.toString());
    }

    /** JMC does not see what the call does with the elements, so it names the place. */
    @Test
    void aCopyInAnEnum() throws Exception {
        assertEquals(
                List.of(
                        "JMC does not see all accesses to arrays in some code, so a race on an element there is not"
                                + " covered: org.mpi_sws.jmc.test.arrays.ArrayMethodPrograms$Register.copy"),
                limits("random", ArrayMethodPrograms.Register.ONE::copy));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "threads in an array", "variable arguments", "own slots", "filled before", "own arrays",
                "lock", "volatile", "atomic", "pool",
                "halves", "even and odd", "clean-up", "terminated pool", "enum table", "enum, one thread", "failed store", "many arrays"
            })
    void notShared(String program) throws Exception {
        // Under pct a loop that looks again can keep the others from their turn.
        List<String> strategies =
                program.equals("terminated pool") ? List.of("random") : List.of("random", "pct", "fair-pct");
        for (String strategy : strategies) {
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
