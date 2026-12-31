package org.mpi_sws.jmc.test.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.AbstractList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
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

    private int[] shared;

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
    enum Code {
        ONE;

        private static final int SUM;

        static {
            int[] own = new int[9];
            Arrays.fill(own, 1);
            SUM = own[8];
        }

        void increment(int[] a) {
            a[0]++;
        }

        void locked(int[] a) {
            synchronized (a) {
                a[0]++;
            }
        }

        void addWide(long[] a) {
            a[0] = a[0] + 1L;
        }

        void set(Object[] a, Object value) {
            a[0] = value;
        }

        Object get(Object[] a) {
            return a[0];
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

    /** A list of the program with a method {@code toArray} of its own. */
    private static final class OwnList extends AbstractList<String> {
        @Override
        public String get(int index) {
            return "x";
        }

        @Override
        public int size() {
            return 1;
        }

        @Override
        @SuppressWarnings("unchecked")
        public <T> T[] toArray(T[] array) {
            array[0] = (T) "x";
            return array;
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
            case "toArray, no JDK class" -> {
                Object[] o = {"x", "y"};
                run(() -> new CopyOnWriteArrayList<>(List.of("x")).toArray(o), () -> field = o[0] == null ? 0 : 1);
            }
            case "toArray, own class" -> {
                Object[] o = {"x", "y"};
                List<String> own = new OwnList();
                run(() -> own.toArray(o), () -> field = o[0] == null ? 0 : 1);
            }
            case "toArray, larger" -> {
                Object[] o = new Object[1];
                run(() -> List.of("x", "y").toArray(o), () -> field = o[0] == null ? 0 : 1);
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
            case "field before" -> {
                Runnable add =
                        () -> {
                            int one = field + 1;
                            a[0] = a[0] + one;
                        };
                run(add, add);
            }
            case "array in a field" -> {
                shared = a;
                run(() -> shared[0] = shared[0] + 1, () -> shared[0] = shared[0] + 1);
            }
            case "empty block before" -> {
                Object lock = new Object();
                Runnable add =
                        () -> {
                            synchronized (lock) {
                                // nothing
                            }
                            a[0]++;
                        };
                run(add, add);
            }
            case "after an enum" -> {
                int[] b = new int[1];
                Runnable both =
                        () -> {
                            Code.ONE.locked(a);
                            b[0]++;
                        };
                run(both, both);
            }
            case "neighbours" -> {
                Runnable sums =
                        () -> {
                            int[] b = new int[20_000];
                            for (int i = 1; i < b.length; i++) {
                                b[i] = b[i - 1] + 1;
                            }
                        };
                run(sums, sums);
            }
            case "with main" -> {
                Thread t = new Thread(() -> a[0]++);
                t.start();
                a[0]++;
                join(t);
            }
            case "enum" -> run(() -> Code.ONE.increment(a), () -> Code.ONE.increment(a));
            case "enum, lock" -> run(() -> Code.ONE.locked(a), () -> Code.ONE.locked(a));
            case "enum, wide" -> {
                long[] w = new long[1];
                run(() -> Code.ONE.addWide(w), () -> Code.ONE.addWide(w));
            }
            case "enum, object" -> {
                Object[] o = new Object[1];
                run(() -> Code.ONE.set(o, "x"), () -> field = Code.ONE.get(o) == null ? 0 : 1);
            }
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
            case "wait and notify" -> {
                boolean[] flag = new boolean[1];
                run(
                        () -> {
                            synchronized (flag) {
                                while (!flag[0]) {
                                    try {
                                        flag.wait();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }
                            }
                        },
                        () -> {
                            synchronized (flag) {
                                flag[0] = true;
                                flag.notify();
                            }
                        });
            }
            case "condition" -> {
                boolean[] flag = new boolean[1];
                ReentrantLock lock = new ReentrantLock();
                Condition changed = lock.newCondition();
                run(
                        () -> {
                            lock.lock();
                            while (!flag[0]) {
                                changed.awaitUninterruptibly();
                            }
                            lock.unlock();
                        },
                        () -> {
                            lock.lock();
                            flag[0] = true;
                            changed.signal();
                            lock.unlock();
                        });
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
            case "enum, one thread" -> {
                field = Code.SUM;
                Object[] o = new Object[1];
                Code.ONE.increment(a);
                Code.ONE.addWide(new long[1]);
                Code.ONE.set(o, "x");
                run(() -> field = Code.ONE.get(o) == null ? 0 : 1, () -> field = a[0]);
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
        "random, field before", "random, array in a field", "random, empty block before",
        "random, two locks", "random, with main", "random, after an enum", "random, 'toArray, no JDK class'",
        "random, 'toArray, own class'", "pct, 'toArray, own class'", "fair-pct, 'toArray, own class'"
    })
    void shared(String strategy, String program) throws Exception {
        List<String> limits = limits(strategy, () -> program(program));
        assertEquals(
                1,
                limits.stream().filter(l -> l.startsWith("Tasks share elements of an array")).count(),
                limits.toString());
        assertEquals(program.equals("after an enum") ? 2 : 1, limits.size(), limits.toString());
    }

    /** JMC sees no lock there, so it cannot tell a race, and names the place. */
    @ParameterizedTest
    @CsvSource({"enum, increment", "'enum, wide', addWide", "'enum, object', set|get", "'enum, lock', locked"})
    void sharedInAnEnum(String program, String methods) throws Exception {
        List<String> limits = limits("random", () -> program(program));
        assertFalse(limits.isEmpty());
        String text =
                "JMC does not see all accesses to arrays in some code, so a race on an element there is not covered:"
                        + " .*SharedArrayLimitTest.Code.("
                        + methods
                        + ")";
        assertTrue(limits.stream().allMatch(limit -> limit.matches(text)), limits.toString());
    }

    /** The use of a condition has a limit of its own. */
    @Test
    void notSharedWithACondition() throws Exception {
        List<String> limits = limits("random", () -> program("condition"));
        assertTrue(limits.stream().noneMatch(limit -> limit.contains("array")), limits.toString());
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
                "lock", "wait and notify", "volatile", "atomic", "pool",
                "halves", "even and odd", "clean-up", "terminated pool", "enum, one thread",
                "failed store", "many arrays", "neighbours", "toArray, larger"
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
