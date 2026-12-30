package org.mpi_sws.jmc.test.collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.uninstrumented.ParallelStreams;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Stack;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import java.util.stream.StreamSupport;

/**
 * A call that a replacement does not support ends the check, wherever the program makes it: an
 * exception alone would be lost in a thread other than main, or if the program catches it.
 */
public class ReplacementRefusalTest {

    /** Runs a call in a new thread and waits for its end. */
    public static void inThread(Runnable call) {
        Thread thread = new Thread(call);
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void caught(Runnable call) {
        try {
            call.run();
        } catch (RuntimeException e) {
            // the program goes on
        }
    }

    /**
     * Checks that a call ends the check, made by main or by a thread, caught or not.
     *
     * @param strategy the strategy
     * @param name what the message names
     * @param call the call
     */
    public static void refused(String strategy, String name, Runnable call) {
        List<Runnable> programs =
                List.of(
                        call,
                        () -> caught(call),
                        () -> inThread(call),
                        () -> inThread(() -> caught(call)));
        for (int i = 0; i < programs.size(); i++) {
            Runnable program = programs.get(i);
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    new JmcModelChecker(
                                                    new JmcCheckerConfiguration.Builder()
                                                            .numIterations(20)
                                                            .strategyType(strategy)
                                                            .seed(1L)
                                                            .reportPath(
                                                                    "build/test-results/refusal")
                                                            .build())
                                            .check(
                                                    new JmcFunctionalTestTarget(
                                                            "refusal", program::run)),
                            name + ", program " + i);
            assertEquals("not supported: " + name, e.getMessage(), "program " + i);
        }
    }

    private static final String LOCK = "java.util.concurrent.locks.ReentrantReadWriteLock.";
    private static final String MAP = "java.util.concurrent.ConcurrentSkipListMap: ";
    private static final String PARALLEL = "java.util.stream.Stream.parallel()";
    private static final String LIST = "java.util.concurrent.CopyOnWriteArrayList.";

    private static void upgrade() {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        lock.readLock().lock();
        try {
            lock.writeLock().lock();
        } finally {
            lock.readLock().unlock();
        }
    }

    @Test
    public void lock() {
        for (String strategy : List.of("trust", "random")) {
            refused(
                    strategy,
                    LOCK + "ReadLock.tryLock",
                    () -> new ReentrantReadWriteLock().readLock().tryLock());
            refused(
                    strategy,
                    LOCK + "WriteLock.tryLock",
                    () -> {
                        Lock lock = new ReentrantReadWriteLock().writeLock();
                        lock.tryLock();
                    });
            refused(
                    strategy,
                    LOCK + "WriteLock.newCondition",
                    () -> new ReentrantReadWriteLock().writeLock().newCondition());
            refused(
                    strategy,
                    LOCK + "isWriteLocked",
                    () -> new ReentrantReadWriteLock().isWriteLocked());
            refused(
                    strategy,
                    LOCK
                            + "WriteLock.lock by a thread that holds only the read lock; this is a"
                            + " deadlock of the program, the thread waits for itself",
                    ReplacementRefusalTest::upgrade);
        }
    }

    /** A ReentrantLock that the program holds as a Lock. */
    @Test
    public void reentrantLockAsLock() {
        String name = "java.util.concurrent.locks.ReentrantLock.";
        for (String strategy : List.of("trust", "random")) {
            refused(
                    strategy,
                    name + "tryLock(long, TimeUnit)",
                    () -> {
                        Lock lock = new ReentrantLock();
                        try {
                            lock.tryLock(1, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            throw new IllegalStateException(e);
                        }
                    });
        }
    }

    private interface Wait {
        void at(Condition condition) throws InterruptedException;
    }

    /** Runs a wait by a thread that holds the lock. */
    private static Runnable waiting(int holds, Wait wait) {
        return () -> {
            ReentrantLock lock = new ReentrantLock();
            Condition condition = lock.newCondition();
            for (int i = 0; i < holds; i++) {
                lock.lock();
            }
            try {
                wait.at(condition);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                for (int i = 0; i < holds; i++) {
                    lock.unlock();
                }
            }
        };
    }

    private static class InterruptibleLock extends ReentrantLock {
        void interruptWaiters(Condition condition) {
            getWaitingThreads(condition).forEach(Thread::interrupt);
        }
    }

    /** A library ends the waits of others like this. An interrupt is not modelled here, so the check ends. */
    @Test
    public void interruptOfAWaitingThread() {
        for (String strategy : List.of("random", "pct")) {
            refused(
                    strategy,
                    "java.lang.Thread.interrupt()",
                    () -> {
                        InterruptibleLock lock = new InterruptibleLock();
                        Condition never = lock.newCondition();
                        Condition here = lock.newCondition();
                        boolean[] waits = new boolean[1];
                        Thread waiting =
                                new Thread(
                                        () -> {
                                            lock.lock();
                                            waits[0] = true;
                                            here.signal();
                                            never.awaitUninterruptibly();
                                            lock.unlock();
                                        });
                        waiting.start();
                        lock.lock();
                        while (!waits[0]) {
                            here.awaitUninterruptibly();
                        }
                        lock.interruptWaiters(never);
                        never.signal();
                        lock.unlock();
                    });
        }
    }

    /** As above, when the thread that waits is main. */
    @Test
    public void interruptOfMainThatWaits() {
        for (String strategy : List.of("random", "pct")) {
            refused(
                    strategy,
                    "java.lang.Thread.interrupt()",
                    () -> {
                        InterruptibleLock lock = new InterruptibleLock();
                        Condition never = lock.newCondition();
                        lock.lock();
                        new Thread(
                                        () -> {
                                            lock.lock();
                                            lock.interruptWaiters(never);
                                            never.signal();
                                            lock.unlock();
                                        })
                                .start();
                        never.awaitUninterruptibly();
                        lock.unlock();
                    });
        }
    }

    /** Waits that are not modelled, and all waits under a strategy without waiting. */
    @Test
    public void condition() {
        String name = "java.util.concurrent.locks.Condition.";
        for (String strategy : List.of("trust", "random")) {
            refused(strategy, name + "awaitNanos(long)", waiting(1, c -> c.awaitNanos(1)));
            refused(
                    strategy,
                    name + "await(long, TimeUnit)",
                    waiting(1, c -> c.await(1, TimeUnit.SECONDS)));
            refused(
                    strategy,
                    name + "awaitUntil(Date)",
                    waiting(1, c -> c.awaitUntil(new Date(0))));
        }
        String without = " under this strategy; random, pct, trust and jmt support it";
        for (String strategy :
                List.of("must", "mp-random", "trust-estimation", "wg-trust-estimation", "testor")) {
            refused(strategy, name + "await()" + without, waiting(1, Condition::await));
            refused(
                    strategy,
                    name + "awaitUninterruptibly()" + without,
                    waiting(1, Condition::awaitUninterruptibly));
        }
    }

    @Test
    public void map() {
        Map<String, java.util.function.Consumer<ConcurrentSkipListMap<Integer, String>>> calls =
                Map.of(
                        "subMap", m -> m.subMap(1, 2),
                        "headMap", m -> m.headMap(1),
                        "tailMap", m -> m.tailMap(1, true),
                        "descendingMap", m -> m.descendingMap(),
                        "descendingKeySet", m -> m.descendingKeySet(),
                        "clone", m -> m.clone(),
                        "descendingIterator of a view", m -> m.keySet().descendingIterator());
        calls.forEach(
                (name, call) ->
                        refused(
                                "trust",
                                MAP + name,
                                () -> call.accept(new ConcurrentSkipListMap<>())));
        refused(
                "trust",
                "java.util.Collection.parallelStream()",
                () -> new ConcurrentSkipListMap<>().values().parallelStream());
    }

    @Test
    public void hashMap() {
        String name = "java.util.concurrent.ConcurrentHashMap";
        for (String strategy : List.of("trust", "random")) {
            refused(
                    strategy,
                    name + ".forEach(long, BiConsumer)",
                    () -> new ConcurrentHashMap<>().forEach(1, (k, v) -> {}));
            refused(
                    strategy,
                    name + "$KeySetView.parallelStream()",
                    () -> new ConcurrentHashMap<>().keySet().parallelStream());
            refused(
                    strategy,
                    name + ": modification by a function or equals that the map runs",
                    () -> {
                        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
                        map.computeIfAbsent(1, k -> map.putIfAbsent(2, 2));
                    });
        }
    }

    /** Such a call is not seen; the collection refuses on the calling thread, before another one starts. */
    @Test
    public void parallelStreamOfALibrary() {
        String view = "parallel stream, or trySplit, of a view";
        for (String strategy : List.of("trust", "random")) {
            Supplier<ConcurrentHashMap<Integer, Integer>> map =
                    () -> new ConcurrentHashMap<>(Map.of(1, 1, 2, 2));
            String ofMap = "java.util.concurrent.ConcurrentHashMap: " + view;
            refused(strategy, ofMap, () -> ParallelStreams.forEach(map.get().keySet()));
            refused(strategy, ofMap, () -> ParallelStreams.sorted(map.get().values()));
            Supplier<ConcurrentSkipListMap<Integer, Integer>> sorted =
                    () -> new ConcurrentSkipListMap<>(Map.of(1, 1, 2, 2));
            refused(strategy, MAP + view, () -> ParallelStreams.forEach(sorted.get().keySet()));
            refused(strategy, MAP + view, () -> ParallelStreams.sorted(sorted.get().values()));
            for (List<Integer> elements : List.of(List.<Integer>of(), List.of(1), List.of(1, 2, 3))) {
                Supplier<List<Integer>> list = () -> new CopyOnWriteArrayList<>(elements);
                String ofList = LIST + "stream().parallel(), or trySplit of a spliterator";
                refused(strategy, ofList, () -> ParallelStreams.forEach(list.get()));
                refused(strategy, ofList, () -> ParallelStreams.sorted(list.get()));
            }
        }
    }

    /** Its other threads are not JMC's; the call is refused before the first of them starts. */
    @Test
    public void parallelStreamOfAHashMap() {
        String name = "java.util.concurrent.ConcurrentHashMap: parallel stream, or trySplit, of a view";
        Supplier<ConcurrentHashMap<Integer, Integer>> map =
                () -> new ConcurrentHashMap<>(Map.of(1, 1, 2, 2));
        for (String strategy : List.of("trust", "random")) {
            refused(
                    strategy,
                    PARALLEL,
                    () -> map.get().keySet().stream().parallel().forEach(k -> {}));
            refused(strategy, PARALLEL, () -> map.get().values().stream().parallel().count());
            refused(
                    strategy,
                    PARALLEL,
                    () -> map.get().entrySet().stream().parallel().distinct().toList());
            refused(
                    strategy,
                    PARALLEL,
                    () -> map.get().keySet().stream().parallel().anyMatch(k -> k == 1));
            refused(strategy, name, () -> map.get().keySet().spliterator().trySplit());
            refused(strategy, PARALLEL, () -> map.get().keySet(3).stream().parallel().toList());
            refused(
                    strategy,
                    PARALLEL,
                    () -> ConcurrentHashMap.newKeySet().stream().parallel().toList());
        }
    }

    /** The JDK's threads would run the function after sorted, also if the first stage is not split. */
    @Test
    public void parallelStreamOfASkipListMap() {
        String name = MAP + "parallel stream, or trySplit, of a view";
        Supplier<ConcurrentSkipListMap<Integer, Integer>> map =
                () -> new ConcurrentSkipListMap<>(Map.of(1, 1, 2, 2));
        for (String strategy : List.of("trust", "random")) {
            refused(
                    strategy,
                    PARALLEL,
                    () -> map.get().keySet().stream().parallel().sorted().forEach(k -> {}));
            refused(strategy, PARALLEL, () -> map.get().values().stream().parallel().count());
            refused(strategy, PARALLEL, () -> map.get().entrySet().stream().parallel().toList());
            refused(strategy, name, () -> map.get().values().spliterator().trySplit());
        }
    }

    /** Whatever the number of elements. */
    @Test
    public void parallelStreamOfAList() {
        String name = LIST + "stream().parallel(), or trySplit of a spliterator";
        for (List<Integer> elements : List.of(List.<Integer>of(), List.of(1), List.of(1, 2, 3))) {
            Supplier<List<Integer>> list = () -> new CopyOnWriteArrayList<>(elements);
            for (String strategy : List.of("trust", "random")) {
                refused(strategy, PARALLEL, () -> list.get().stream().parallel().forEach(x -> {}));
                refused(
                        strategy,
                        PARALLEL,
                        () ->
                                list.get().stream()
                                        .map(x -> x + 1)
                                        .parallel()
                                        .flatMap(x -> List.of(x, x).stream())
                                        .sorted()
                                        .forEach(x -> {}));
                refused(strategy, name, () -> list.get().spliterator().trySplit());
            }
        }
        refused(
                "trust",
                "java.util.stream.StreamSupport.stream(Spliterator, boolean) for a parallel stream",
                () ->
                        StreamSupport.stream(
                                        new CopyOnWriteArrayList<>(List.of(1, 2)).spliterator(), true)
                                .forEach(x -> {}));
    }

    @Test
    public void list() {
        refused("trust", LIST + "subList", () -> new CopyOnWriteArrayList<>(List.of(1)).subList(0, 1));
        refused("trust", LIST + "parallelStream()", () -> new CopyOnWriteArrayList<>().parallelStream());
        refused(
                "trust",
                LIST + "writeObject",
                () -> {
                    try {
                        new ObjectOutputStream(new ByteArrayOutputStream())
                                .writeObject(new CopyOnWriteArrayList<>());
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    /** Uses fields of the JDK's class, where the replacement does not keep its elements. */
    private static class OwnVector extends Vector<Integer> {
        int count() {
            return elementCount;
        }

        void cut() {
            elementCount = 0;
        }
    }

    /** Has a field of its own with the name of one of the JDK's class. */
    private static class HidingStack extends Stack<Integer> {
        private int elementCount;

        int count() {
            return ++elementCount;
        }
    }

    @Test
    public void vector() throws Exception {
        String vector = "java.util.Vector.";
        for (String strategy : List.of("trust", "random")) {
            refused(strategy, vector + "subList", () -> new Vector<>(List.of(1)).subList(0, 1));
            refused(strategy, vector + "subList", () -> new Stack<>().subList(0, 0));
            refused(strategy, vector + "parallelStream()", () -> new Vector<>().parallelStream());
            refused(
                    strategy,
                    vector + "stream().parallel(), or trySplit of a spliterator",
                    () -> new Vector<>(List.of(1, 2)).spliterator().trySplit());
            refused(strategy, PARALLEL, () -> new Vector<>().stream().parallel().count());
            refused(strategy, vector + "elementCount", () -> new OwnVector().count());
            refused(strategy, vector + "elementCount", () -> new OwnVector().cut());
            new JmcModelChecker(
                            new JmcCheckerConfiguration.Builder()
                                    .numIterations(20)
                                    .strategyType(strategy)
                                    .seed(1L)
                                    .reportPath("build/test-results/refusal")
                                    .build())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "hiding", () -> assertEquals(1, new HidingStack().count())));
        }
        refused(
                "trust",
                vector + "writeObject",
                () -> {
                    try {
                        new ObjectOutputStream(new ByteArrayOutputStream())
                                .writeObject(new Vector<>());
                    } catch (IOException e) {
                        throw new IllegalStateException(e);
                    }
                });
        assertThrows(UnsupportedOperationException.class, () -> new OwnVector().count());
    }

    private static class OwnList extends CopyOnWriteArrayList<Integer> {}

    /** The monitor of the wrapper is not JMC's, so a switch in a call of the collection would hang. */
    @Test
    public void synchronizedWrapperOfAReplacement() {
        String collections = "java.util.Collections.synchronized";
        String of = " of a collection that JMC replaces";
        for (String strategy : List.of("trust", "random", "pct")) {
            refused(
                    strategy,
                    collections + "List(List)" + of,
                    () -> Collections.synchronizedList(new CopyOnWriteArrayList<>()));
            refused(
                    strategy,
                    collections + "List(List)" + of,
                    () -> Collections.synchronizedList(new Vector<>()));
            refused(
                    strategy,
                    collections + "Collection(Collection)" + of,
                    () -> Collections.synchronizedCollection(new OwnList()));
            refused(
                    strategy,
                    collections + "NavigableMap(NavigableMap)" + of,
                    () -> Collections.synchronizedNavigableMap(new ConcurrentSkipListMap<>()));
            refused(
                    strategy,
                    collections + "SortedMap(SortedMap)" + of,
                    () -> Collections.synchronizedSortedMap(new ConcurrentSkipListMap<>()));
            refused(
                    strategy,
                    collections + "Set(Set)" + of,
                    () -> Collections.synchronizedSet(new ConcurrentSkipListMap<>().keySet()));
            refused(
                    strategy,
                    collections + "Map(Map)" + of,
                    () -> {
                        UnaryOperator<Map<Integer, Integer>> wrap = Collections::synchronizedMap;
                        wrap.apply(new ConcurrentSkipListMap<>());
                    });
        }
    }

    /** Around a collection of the JDK such a wrapper is allowed. */
    @Test
    public void synchronizedWrapperOfAnotherCollection() throws Exception {
        for (String strategy : List.of("trust", "random", "pct")) {
            new JmcModelChecker(
                            new JmcCheckerConfiguration.Builder()
                                    .numIterations(20)
                                    .strategyType(strategy)
                                    .seed(1L)
                                    .reportPath("build/test-results/refusal")
                                    .build())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "wrapper",
                                    () -> {
                                        List<Integer> list =
                                                Collections.synchronizedList(new ArrayList<>());
                                        inThread(() -> list.add(1));
                                        assertEquals(List.of(1), new ArrayList<>(list));
                                    }));
        }
    }

    /**
     * The refused call ends a thread that holds a lock, and another thread waits for that lock without end.
     * The check still ends, and names the call.
     */
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust", "must", "mp-random"})
    public void refusedWithTheLockHeld(String strategy) {
        refusedWithTheLockHeld(strategy, ReplacementRefusalTest::keepsTheLock);
    }

    private static void refusedWithTheLockHeld(String strategy, JmcFunctionalTestTarget.Target program) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                new JmcCheckerConfiguration.Builder()
                                                        .numIterations(20)
                                                        .strategyType(strategy)
                                                        .seed(1L)
                                                        .reportPath("build/test-results/refusal-held")
                                                        .build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "refusal-held", program)));
        assertEquals("not supported: java.util.concurrent.locks.Condition.awaitNanos(long)", e.getMessage());
    }

    /** The same with a thread that the program has made and never starts. */
    @Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust", "must", "mp-random"})
    public void refusedWithTheLockHeldAndAThreadNeverStarted(String strategy) {
        refusedWithTheLockHeld(
                strategy,
                () -> {
                    new Thread(() -> {});
                    keepsTheLock();
                });
    }

    private static void keepsTheLock() {
        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        inThread(
                () -> {
                    lock.lock();
                    try {
                        condition.awaitNanos(1);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    lock.unlock(); // not in a finally block, so the refusal leaves the lock taken
                });
        // The first thread has ended with the lock, so this one waits in every execution.
        inThread(
                () -> {
                    lock.lock();
                    lock.unlock();
                });
    }
}
