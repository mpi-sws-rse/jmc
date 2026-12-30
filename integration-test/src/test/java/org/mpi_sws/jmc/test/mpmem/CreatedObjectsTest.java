package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Array;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.agent.CreatedNames;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/** With the agent option {@code readValues} the strategy is told which task creates which object. */
@Timeout(120)
public class CreatedObjectsTest {

    @TempDir Path reports;

    static class Base {
        int n;
        final int[] own;

        Base(int[] own) {
            this.own = own;
        }
    }

    static class Derived extends Base implements Cloneable {
        Derived(boolean one) {
            super(one ? new int[] {1} : new int[2]);
        }

        Derived() {
            this(true);
        }

        Object copy() {
            try {
                return super.clone();
            } catch (CloneNotSupportedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private CreatedNames run(Runnable program) throws Exception {
        CreatedNames names = new CreatedNames(reports.toString());
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("random")
                                .strategyConstructor(c -> names)
                                .numIterations(1)
                                .reportPath(reports.toString())
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "created",
                                () -> {
                                    names.begin();
                                    program.run();
                                }));
        return names;
    }

    @Test
    void eachWayToCreateAnObject() throws Exception {
        assertEquals(
                List.of(
                        "1 int[]", "1 Derived", "1 Derived", "1 int[][]", "1 int[]", "1 int[]", "1 String[]",
                        "1 String[]", "1 ArrayList", "1 Object"),
                run(() -> {
                            Derived d = new Derived();
                            d.copy();
                            int[][] deep = new int[2][3];
                            String[] s = new String[1];
                            s.clone();
                            new ArrayList<String>(deep.length > 1 ? 4 : 5);
                            new Object();
                        })
                        .names);
    }

    enum Kind {
        A;

        Kind() {
            new Base(new int[1]);
        }
    }

    /** The initializer of an enum runs once for the JVM: the strategy is told the same in every execution. */
    @Test
    void notInTheInitializerOfAnEnum() throws Exception {
        Runnable program =
                () -> {
                    Kind kind = Kind.A;
                    new Base(null);
                    kind.name();
                };
        onlyOneBaseInEveryRun(program);
    }

    private void onlyOneBaseInEveryRun(Runnable program) throws Exception {
        for (int i = 0; i < 2; i++) {
            CreatedNames names = run(program);
            assertEquals(List.of("1 Base"), names.names);
            // JMC does not run the initializer again before the program either
            assertFalse(names.before.contains("1 Base"), names.before.toString());
        }
    }

    @SuppressWarnings("removal")
    static class WithAFinalizer {
        static final Base MADE_ONCE = new Base(new int[1]);

        @Override
        protected void finalize() {}
    }

    @JmcIgnoreInstrumentation
    static class NotInstrumented {
        static final Base MADE_ONCE = new Base(null);

        static Base made() {
            return MADE_ONCE;
        }
    }

    /** As for an enum. */
    @Test
    void notInAnotherInitializerThatRunsOnce() throws Exception {
        for (Runnable use :
                List.<Runnable>of(() -> WithAFinalizer.MADE_ONCE.hashCode(), () -> NotInstrumented.made().hashCode())) {
            Runnable program =
                    () -> {
                        use.run();
                        new Base(null);
                    };
            onlyOneBaseInEveryRun(program);
        }
    }

    /** The object is known before its first field is written, and only once. */
    @Test
    void theTaskThatCreates() throws Exception {
        List<String> names =
                run(() -> {
                            Thread t = new Thread(() -> new Base(null).n = 1);
                            t.start();
                            try {
                                t.join();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                            new Base(null).n = 2;
                        })
                        .names;
        assertEquals(1, names.stream().filter("2 Base"::equals).count(), names.toString());
        assertEquals(1, names.stream().filter("1 Base"::equals).count(), names.toString());
    }

    @Test
    void theObjectOfAMonitor() throws Exception {
        Object[] lock = new Object[1];
        CreatedNames names =
                run(() -> {
                            lock[0] = new Object();
                            synchronized (lock[0]) {
                                lock.hashCode();
                            }
                        });
        assertEquals(1, names.monitors.size());
        assertSame(Object.class, names.monitors.get(0).getClass());
    }

    /** Also objects of JMC's own classes, whose constructors make events. */
    @Test
    void beforeTheFirstEvent() throws Exception {
        CreatedNames names =
                run(() -> {
                            new AtomicInteger(1).set(2);
                            new AtomicLong(1).set(2);
                            new AtomicBoolean().set(true);
                            new AtomicReference<>("a").set("b");
                            new AtomicStampedReference<>("a", 1).set("b", 2);
                            new ReentrantLock().lock();
                            Vector<Integer> vector = new Vector<>(1);
                            vector.add(1);
                            vector.add(2);
                            vector.add(3);
                            vector.trimToSize();
                            vector.set(0, 4);
                            new CopyOnWriteArrayList<Integer>().add(1);
                            new ConcurrentSkipListMap<Integer, Integer>().put(1, 1);
                            new ConcurrentHashMap<Integer, Integer>().put(1, 1);
                            new Derived().n = 1;
                            int[] a = new int[1];
                            a[0] = 1;
                        });
        assertEquals(Set.of(), names.unknown);
    }

    /** Also the threads of an executor, which JMC makes. */
    @Test
    void beforeTheStart() throws Exception {
        CreatedNames names =
                run(() -> {
                            ExecutorService pool = Executors.newFixedThreadPool(2);
                            pool.submit(() -> 1);
                            pool.submit(() -> 2);
                            pool.execute(() -> {});
                            pool.shutdown();
                            new Thread(() -> {}).start();
                        });
        assertTrue(names.threads.size() >= 3, names.threads.toString());
        assertEquals(Set.of(), names.unknown);
    }

    /** A thread has the number of its task when the strategy is told of it. */
    @Test
    void theTasksOfThreads() throws Exception {
        class Sub extends Thread {}
        assertEquals(
                List.of(2L, 3L),
                run(() -> {
                            new Thread(() -> {});
                            new Sub();
                        })
                        .threads);
    }

    /** The parts of the iterators of JMC's collections have events too. */
    @Test
    void iterators() throws Exception {
        CreatedNames names =
                run(() -> {
                            Vector<Integer> vector = new Vector<>(List.of(1, 2));
                            sum(vector);
                            vector.listIterator().next();
                            vector.elements().nextElement();
                            vector.spliterator().tryAdvance(i -> {});
                            sum(new CopyOnWriteArrayList<>(List.of(1, 2)));
                            sum(new ConcurrentHashMap<>(Map.of(1, 1)).values());
                            sum(new ConcurrentSkipListMap<>(Map.of(1, 1)).keySet());
                        });
        assertEquals(Set.of(), names.unknown);
    }

    private static final class Holder {
        Object value;
    }

    /**
     * What a vector or a copy-on-write list hands out, or writes itself, is known when a field gets it. The maps do not
     * tell of theirs: the only strategy that needs it, {@code jmt}, refuses them.
     */
    @Test
    void whatCollectionsHandOut() throws Exception {
        CreatedNames names =
                run(() -> {
                            Holder holder = new Holder();
                            Vector<Integer> vector = new Vector<>(List.of(1, 2));
                            holder.value = vector.iterator();
                            holder.value = vector.elements();
                            holder.value = vector.spliterator();
                            holder.value = vector.clone();
                            CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(1, 2));
                            list.add(3);
                            list.addIfAbsent(4);
                            list.removeIf(i -> i == 1);
                            list.set(0, 5);
                            holder.value = list.iterator();
                            holder.value = list.listIterator(1);
                            holder.value = list.spliterator();
                            holder.value = list.clone();
                        });
        assertEquals(Set.of(), names.unknown);
        assertEquals(Set.of(), names.unknownValues);
    }

    /** An array that a list already has, and stores again or gives to its clone, is not created then. */
    @Test
    void anArrayOfAnOlderListIsNotNew() throws Exception {
        CopyOnWriteArrayList<Integer> older = new CopyOnWriteArrayList<>(List.of(1, 2));
        assertEquals(Set.of("[Ljava.lang.Object;"), run(() -> older.set(0, 1)).unknownValues);
        assertEquals(Set.of("[Ljava.lang.Object;"), run(older::clone).unknownValues);
    }

    private static int sum(Iterable<Integer> numbers) {
        int sum = 0;
        for (int number : numbers) {
            sum += number;
        }
        return sum;
    }

    /** A condition has a lock of its own for each waiter. */
    @Test
    void condition() throws Exception {
        CreatedNames names =
                run(() -> {
                            ReentrantLock lock = new ReentrantLock();
                            Condition changed = lock.newCondition();
                            boolean[] done = new boolean[1];
                            Thread other =
                                    new Thread(
                                            () -> {
                                                lock.lock();
                                                done[0] = true;
                                                changed.signal();
                                                lock.unlock();
                                            });
                            lock.lock();
                            other.start();
                            while (!done[0]) {
                                changed.awaitUninterruptibly();
                            }
                            lock.unlock();
                        });
        assertEquals(Set.of(), names.unknown);
    }

    /** Arrays that a call of the JDK makes. */
    @Test
    void arraysOfCalls() throws Exception {
        CreatedNames names =
                run(() -> {
                            int[] a = Arrays.copyOf(new int[] {1, 2}, 2);
                            a[0] = 3;
                            "a b".split(" ")[0] = "c";
                            "ab".toCharArray()[0] = 'c';
                            new ArrayList<>(List.of(1)).toArray()[0] = 2;
                            ((int[]) Array.newInstance(int.class, 1))[0] = 1;
                        });
        assertEquals(Set.of(), names.unknown);
    }

    /** Its {@code clone()} makes nothing. */
    static class Same implements Cloneable {
        int n;

        @Override
        @SuppressWarnings({"checkstyle:SuperClone", "MethodDoesntCallSuperMethod"})
        public Same clone() {
            return this;
        }
    }

    @Test
    void aCloneThatIsTheObject() throws Exception {
        CreatedNames names =
                run(() -> {
                            Same same = new Same();
                            Thread other = new Thread(() -> same.clone().n = 1);
                            other.start();
                            try {
                                other.join();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        });
        assertEquals(Set.of(), names.unknown);
    }

    /** The calls do not hide from the agent that only a call of the JDK gets the array. */
    @Test
    void trustIsStillComplete() throws Exception {
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType("trust")
                                        .numIterations(0)
                                        .timeout(Duration.ofSeconds(60))
                                        .reportPath(reports.toString())
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "arrays",
                                        () -> {
                                            String.format("x");
                                            new String(new char[3]);
                                            Arrays.toString(new int[] {1}.clone());
                                        }));
        assertNull(report.getIncomplete());
    }
}
