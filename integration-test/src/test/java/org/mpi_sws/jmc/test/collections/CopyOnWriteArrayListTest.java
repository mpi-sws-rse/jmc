package org.mpi_sws.jmc.test.collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.ConcurrentModificationException;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Random;
import java.util.Spliterator;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Threads that share only a {@link CopyOnWriteArrayList}. The expected numbers of executions are
 * counted by hand: the orders of the modifying calls, times the places of each reading call.
 */
public class CopyOnWriteArrayListTest {

    /** Separate, because an assert statement gives its class a static initializer. */
    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    private static void run(Runnable... bodies) throws InterruptedException {
        List<Thread> threads = new ArrayList<>();
        for (Runnable body : bodies) {
            threads.add(new Thread(body));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
    }

    /** The reader runs before or after the writer. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void readerAndWriter() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>();
        run(() -> list.size(), () -> list.add(1));
    }

    /** The constructor reads the element of the array before or after the write. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void listOfAnArrayThatAnotherThreadWrites() throws InterruptedException {
        Integer[] array = {0};
        run(() -> new CopyOnWriteArrayList<>(array), () -> array[0] = 1);
    }

    /** The search must reach the execution in which the constructor reads the new element. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void listOfAnArrayCanHaveTheNewElement() throws InterruptedException {
        Integer[] array = {0};
        List<List<Integer>> made = new ArrayList<>();
        run(() -> made.add(new CopyOnWriteArrayList<>(array)), () -> array[0] = 1);
        Check.that(made.get(0).get(0) == 0);
    }

    /** The search must reach the execution in which the reader misses the element. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readerMayMissTheElement() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>();
        int[] seen = new int[1];
        run(() -> seen[0] = list.size(), () -> list.add(1));
        Check.that(seen[0] == 1);
    }

    /** The search must also reach the execution in which the reader sees the element. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void readerMaySeeTheElement() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>();
        int[] seen = new int[1];
        run(() -> seen[0] = list.size(), () -> list.add(1));
        Check.that(seen[0] == 0);
    }

    /** Three modifying calls: 3! orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void threeWriters() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>();
        run(() -> list.add(1), () -> list.add(2), () -> list.add(3));
    }

    /** Two readers do not depend on each other: 2 * 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void twoReadersAndWriter() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>();
        run(() -> list.size(), () -> list.contains(1), () -> list.add(1));
    }

    /** Two orders of the writers, three places of the reader. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void readerAndTwoWriters() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>();
        run(() -> list.size(), () -> list.add(1), () -> list.add(2));
    }

    /** An iterator works on one snapshot, however many elements it visits. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void iteratorAndWriter() throws InterruptedException {
        List<Integer> list = new CopyOnWriteArrayList<>(List.of(1, 2, 3));
        run(
                () -> {
                    for (Integer i : list) {
                        i.intValue();
                    }
                },
                () -> list.remove(Integer.valueOf(2)));
    }

    /**
     * Two threads that each take the next element of one iterator, if there is one.
     *
     * @return for each thread "taken", "end" or the name of the exception
     */
    private static List<String> takeTwice(Iterator<?> elements) throws InterruptedException {
        String[] results = new String[2];
        Runnable[] bodies = new Runnable[2];
        for (int t = 0; t < 2; t++) {
            int me = t;
            bodies[t] =
                    () -> {
                        try {
                            String result = "end";
                            if (elements.hasNext()) {
                                elements.next();
                                result = "taken";
                            }
                            results[me] = result;
                        } catch (NoSuchElementException | ArrayIndexOutOfBoundsException e) {
                            results[me] = e.getClass().getSimpleName();
                        }
                    };
        }
        run(bodies);
        return List.of(results[0], results[1]);
    }

    /** Whether one of two threads that share an iterator of one element has got the exception. */
    private static boolean fails(String exception) throws InterruptedException {
        return takeTwice(new CopyOnWriteArrayList<>(List.of(1)).iterator()).contains(exception);
    }

    /**
     * hasNext reads the position, and next reads it twice and writes it. If all reads of both threads
     * see the first position, the writes have 2 orders. Else one thread sees it in all its reads, and the
     * other one sees what that has written from its first, second or third read on: 2 * 3. So 2 + 6.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void sharedIterator() throws InterruptedException {
        takeTwice(new CopyOnWriteArrayList<>(List.of(1)).iterator());
    }

    /** The other thread takes the element between hasNext and next. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedIteratorCanFail() throws InterruptedException {
        Check.that(!fails("NoSuchElementException"));
    }

    /** The other thread takes the element between the two reads of next. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedIteratorCanLeaveTheArray() throws InterruptedException {
        Check.that(!fails("ArrayIndexOutOfBoundsException"));
    }

    /**
     * tryAdvance reads the position three times and writes it; the second read tells whether there is an
     * element. As for the iterator: 2 orders of the writes if all reads see the first position, and else
     * 2 * 3.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void sharedSpliterator() throws InterruptedException {
        Spliterator<Integer> elements = new CopyOnWriteArrayList<>(List.of(1)).spliterator();
        Runnable advance =
                () -> {
                    try {
                        elements.tryAdvance(e -> {});
                    } catch (ArrayIndexOutOfBoundsException e) {
                        // as in the JDK, if the other thread advances between the last two reads
                    }
                };
        run(advance, advance);
    }

    /** Of two elements each thread gets one, or both get the first one. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedSpliteratorCanGiveAnElementTwice() throws InterruptedException {
        Spliterator<Integer> elements = new CopyOnWriteArrayList<>(List.of(1, 2)).spliterator();
        int[] taken = new int[2];
        run(
                () -> elements.tryAdvance(e -> taken[0] = e),
                () -> elements.tryAdvance(e -> taken[1] = e));
        Check.that(taken[0] != taken[1]);
    }

    /** Each call sees the position before or after previous has written it: 2 for each of the 4 calls. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(16)
    public void positionOfASharedIterator() throws InterruptedException {
        List<Consumer<ListIterator<Integer>>> calls =
                List.of(
                        i -> i.hasNext(),
                        i -> i.hasPrevious(),
                        i -> i.nextIndex(),
                        i -> i.previousIndex());
        for (Consumer<ListIterator<Integer>> call : calls) {
            ListIterator<Integer> elements =
                    new CopyOnWriteArrayList<>(List.of(1, 2)).listIterator(1);
            run(() -> call.accept(elements), () -> elements.previous());
        }
    }

    /**
     * Exactly one of two threads adds the element: 2 orders. The other thread's first search, which
     * takes no lock, sees the element or misses it: times 2.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void addIfAbsentAddsOnce() throws InterruptedException {
        CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>();
        run(() -> list.addIfAbsent(1), () -> list.addIfAbsent(1));
        Check.that(list.size() == 1);
    }

    /** A list created through a constructor reference is replaced as well. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void constructorReference() throws InterruptedException {
        Supplier<List<Integer>> create = CopyOnWriteArrayList::new;
        List<Integer> list = create.get();
        run(() -> list.size(), () -> list.add(1));
    }

    private static class NamedList extends CopyOnWriteArrayList<Integer> {
        @Override
        public boolean add(Integer i) {
            return super.add(i);
        }
    }

    /** So is the superclass of a class that extends the list. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void subclass() throws InterruptedException {
        List<Integer> list = new NamedList();
        run(() -> list.size(), () -> list.add(1));
    }

    /** Each reading call runs before or after a writer: 2 for each of the 7 calls. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void readingCalls1() throws InterruptedException {
        List<Consumer<CopyOnWriteArrayList<Integer>>> calls =
                List.of(
                        l -> l.size(),
                        l -> l.isEmpty(),
                        l -> l.contains(1),
                        l -> l.indexOf(1),
                        l -> l.indexOf(1, 0),
                        l -> l.lastIndexOf(1),
                        l -> l.lastIndexOf(1, 0));
        for (Consumer<CopyOnWriteArrayList<Integer>> call : calls) {
            CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(2, 1));
            run(() -> call.accept(list), () -> list.add(3));
        }
    }

    /** Each reading call runs before or after a writer: 2 for each of the 7 calls. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void readingCalls2() throws InterruptedException {
        List<Consumer<CopyOnWriteArrayList<Integer>>> calls =
                List.of(
                        l -> l.get(0),
                        l -> l.toArray(),
                        l -> l.toArray(new Integer[0]),
                        l -> l.containsAll(List.of(1)),
                        l -> l.iterator(),
                        l -> l.listIterator(),
                        l -> l.listIterator(1));
        for (Consumer<CopyOnWriteArrayList<Integer>> call : calls) {
            CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(2, 1));
            run(() -> call.accept(list), () -> list.add(3));
        }
    }

    /** Each reading call runs before or after a writer: 2 for each of the 7 calls. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void readingCalls3() throws InterruptedException {
        List<Consumer<CopyOnWriteArrayList<Integer>>> calls =
                List.of(
                        l -> l.toArray(Integer[]::new),
                        l -> l.stream().count(),
                        l -> l.forEach(i -> {}),
                        l -> l.toString(),
                        l -> l.hashCode(),
                        l -> l.equals(List.of(1)),
                        l -> l.clone());
        for (Consumer<CopyOnWriteArrayList<Integer>> call : calls) {
            CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(2, 1));
            run(() -> call.accept(list), () -> list.add(3));
        }
    }

    /** Each modifying call runs before or after a reader: 2 for each of the 8 calls. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(256)
    public void modifyingCalls1() throws InterruptedException {
        List<Consumer<CopyOnWriteArrayList<Integer>>> calls =
                List.of(
                        l -> l.add(3),
                        l -> l.add(0, 3),
                        l -> l.set(0, 3),
                        l -> l.remove(0),
                        l -> l.remove(Integer.valueOf(1)),
                        l -> l.addIfAbsent(3),
                        l -> l.addAllAbsent(List.of(3)),
                        l -> l.addAll(List.of(3)));
        for (Consumer<CopyOnWriteArrayList<Integer>> call : calls) {
            CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(2, 1));
            run(() -> list.size(), () -> call.accept(list));
        }
    }

    /** Each modifying call runs before or after a reader: 2 for each of the 7 calls. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void modifyingCalls2() throws InterruptedException {
        List<Consumer<CopyOnWriteArrayList<Integer>>> calls =
                List.of(
                        l -> l.addAll(0, List.of(3)),
                        l -> l.clear(),
                        l -> l.removeIf(i -> i == 1),
                        l -> l.removeAll(List.of(1)),
                        l -> l.retainAll(List.of(1)),
                        l -> l.replaceAll(i -> i + 1),
                        l -> l.sort(null));
        for (Consumer<CopyOnWriteArrayList<Integer>> call : calls) {
            CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(2, 1));
            run(() -> list.size(), () -> call.accept(list));
        }
    }

    /** A callback may modify the list again; the results are those of the JDK's class. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void modificationFromCallback() {
        CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(1));
        boolean failed = false;
        try {
            list.removeIf(i -> list.add(2));
        } catch (ConcurrentModificationException e) {
            failed = true;
        }
        Check.that(failed);
        Check.that(list.equals(List.of(1, 2)));
        list.replaceAll(
                i -> {
                    list.add(3);
                    return i + 10;
                });
        Check.that(list.equals(List.of(11, 12)));
    }

    /** After a callback has thrown, the content is unchanged and the lock is free. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void throwingCallback() throws InterruptedException {
        CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(1));
        run(
                () -> {
                    try {
                        list.replaceAll(
                                i -> {
                                    throw new IllegalStateException();
                                });
                    } catch (IllegalStateException e) {
                        // expected
                    }
                },
                () -> list.add(2));
        Check.that(list.equals(List.of(1, 2)));
    }

    /** Setting the same element does not count as a modification for a running removeIf. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void setOfTheSameElementFromCallback() {
        CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>(List.of(1, 2));
        Check.that(list.removeIf(i -> list.set(0, list.get(0)) == i));
        Check.that(list.equals(List.of(2)));
        Check.that(list.remove(Integer.valueOf(2)) && !list.remove(Integer.valueOf(2)));
        Check.that(list.isEmpty());
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(200)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/list")
                                .build())
                .check(new JmcFunctionalTestTarget("list", program::run));
    }

    private static void runUnchecked(Runnable... bodies) {
        try {
            run(bodies);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static <E> CopyOnWriteArrayList<E> jdkList() {
        try {
            // Not replaced by the agent.
            return (CopyOnWriteArrayList<E>)
                    Class.forName("java.util.concurrent.CopyOnWriteArrayList")
                            .getConstructor()
                            .newInstance();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static void same(Object found, Object expected) {
        if (!found.equals(expected)) {
            throw new AssertionError(found + ", expected " + expected);
        }
    }

    /** A list that a library has made has no events, so its use ends the check. */
    @Test
    public void listOfALibrary() {
        CopyOnWriteArrayList<Integer> list = jdkList();
        List<Runnable> calls =
                List.of(
                        () -> list.size(),
                        () -> List.of(1).forEach(list::add),
                        () -> runUnchecked(() -> list.add(1), () -> list.size()));
        for (String strategy : List.of("random", "pct", "trust")) {
            for (Runnable call : calls) {
                JmcCheckerException e =
                        assertThrows(JmcCheckerException.class, () -> check(strategy, call));
                assertTrue(e.getMessage().contains("CopyOnWriteArrayList."), e.getMessage());
            }
        }
    }

    /** The result of a call, or the class of its exception. */
    private static Object result(Supplier<Object> call) {
        try {
            return Arrays.asList("returns", call.get());
        } catch (RuntimeException e) {
            return e.getClass().getName();
        }
    }

    private static Object call(CopyOnWriteArrayList<Integer> l, int op, int i, Integer e) {
        List<Integer> two = Arrays.asList(e, i);
        return switch (op) {
            case 0 -> l.size();
            case 1 -> l.isEmpty();
            case 2 -> l.contains(e);
            case 3 -> l.indexOf(e);
            case 4 -> l.indexOf(e, i);
            case 5 -> l.lastIndexOf(e);
            case 6 -> l.lastIndexOf(e, i);
            case 7 -> new ArrayList<>((List<?>) l.clone());
            case 8 -> Arrays.asList(l.toArray());
            case 9 -> Arrays.asList(l.toArray(new Integer[2]));
            case 10 -> Arrays.asList(l.toArray(Integer[]::new));
            case 11 -> l.get(i);
            case 12 -> l.set(i, e);
            case 13, 14, 15 -> l.add(e);
            case 16 -> {
                l.add(i, e);
                yield 0;
            }
            case 17 -> l.remove(i);
            case 18 -> l.remove(e);
            case 19 -> l.addIfAbsent(e);
            case 20 -> l.addAllAbsent(two);
            case 21 -> l.containsAll(two);
            case 22 -> l.removeAll(two);
            case 23 -> l.retainAll(Arrays.asList(e, i, 0, 1, 2));
            case 24 -> l.removeIf(x -> x == null || x == i);
            case 25 -> l.addAll(two);
            case 26 -> l.addAll(i, two);
            case 27 -> l.addAll(i, List.of());
            case 28 -> {
                l.replaceAll(x -> x + 1);
                yield 0;
            }
            case 29 -> {
                l.sort(null);
                yield 0;
            }
            case 30 -> l.toString();
            case 31 -> l.hashCode();
            case 32 -> l.equals(two) + " " + l.equals(new ArrayList<>(l));
            case 33 -> l.listIterator(i).nextIndex();
            case 34 -> l.stream().filter(x -> x != null).mapToInt(x -> x).sum();
            case 35 -> l.spliterator().characteristics();
            case 36 -> {
                l.iterator().remove();
                yield 0;
            }
            case 37 -> {
                ListIterator<Integer> it = l.listIterator(i);
                List<Object> seen = new ArrayList<>();
                while (it.hasPrevious()) {
                    seen.add(it.previousIndex() + " " + it.previous());
                }
                seen.add(it.next());
                it.forEachRemaining(seen::add);
                seen.add(it.hasNext());
                yield seen;
            }
            case 38 -> {
                Spliterator<Integer> it = l.spliterator();
                List<Object> seen = new ArrayList<>();
                seen.add(it.tryAdvance(seen::add));
                seen.add(it.estimateSize());
                it.forEachRemaining(seen::add);
                seen.add(it.tryAdvance(seen::add));
                yield seen;
            }
            default -> {
                if (l.size() > 12) {
                    l.clear();
                }
                yield 0;
            }
        };
    }

    /** Runs the same calls on a list and returns every result, with the content after the call. */
    private static List<Object> results(CopyOnWriteArrayList<Integer> list) {
        List<Object> results = new ArrayList<>();
        Random random = new Random(42);
        for (int n = 0; n < 1500; n++) {
            int op = random.nextInt(40);
            int i = random.nextInt(8) - 1;
            Integer e = random.nextInt(20) == 0 ? null : (Integer) random.nextInt(5);
            Object result = result(() -> call(list, op, i, e));
            results.add(
                    Arrays.asList(
                            "call " + n + ", op " + op + "(" + i + ", " + e + ")",
                            result,
                            new ArrayList<>(list)));
        }
        return results;
    }

    /** Runs a body on a list of the replacement, in a check. */
    private static <E> void onReplacement(Consumer<CopyOnWriteArrayList<E>> body)
            throws JmcCheckerException {
        check(
                "random",
                () -> {
                    CopyOnWriteArrayList<E> list = new CopyOnWriteArrayList<>();
                    if (list.getClass() == CopyOnWriteArrayList.class) {
                        throw new AssertionError("not replaced");
                    }
                    body.accept(list);
                });
    }

    /**
     * In one thread every call gives the same result, or exception, as on the JDK's list. The
     * results of the JDK are taken outside the check, because a check refuses its list.
     */
    @Test
    public void sameResultsAsTheJdk() throws Exception {
        List<Object> expected = results(jdkList());
        CopyOnWriteArrayListTest.<Integer>onReplacement(
                list -> {
                    List<Object> found = results(list);
                    for (int i = 0; i < expected.size(); i++) {
                        same(found.get(i), expected.get(i));
                    }
                });
    }

    /** Equal by a key that can change; a comparison with it can run an action first. */
    private static class Keyed {
        private final String name;
        private int key;
        private Runnable atFirstComparison;
        private int comparisons;

        Keyed(String name, int key) {
            this.name = name;
            this.key = key;
        }

        @Override
        public boolean equals(Object o) {
            boolean equal = o instanceof Keyed && ((Keyed) o).key == key;
            comparisons++;
            if (atFirstComparison != null) {
                Runnable action = atFirstComparison;
                atFirstComparison = null;
                action.run();
            }
            return equal;
        }

        @Override
        public int hashCode() {
            return 0;
        }

        @Override
        public String toString() {
            return name;
        }
    }

    /**
     * A call searches again under the lock if the list has changed since its first search. It does
     * not compare again an element that is still at its place, also if it would be equal now. In the
     * third call the list has become shorter than the place that the first search found.
     *
     * @return for each call its result, the content, and the number of comparisons; the JDK's list
     *     gives {@code true[p, z, o]2 true[p, z]3 false[]2}
     */
    private static String secondSearch(CopyOnWriteArrayList<Keyed> list) {
        StringBuilder all = new StringBuilder();
        for (int call = 0; call < 3; call++) {
            list.clear();
            Keyed p = new Keyed("p", 1);
            Keyed q = new Keyed("q", 2);
            Keyed o = new Keyed("o", 2);
            list.add(p);
            if (call > 0) {
                list.add(q);
            }
            o.atFirstComparison =
                    call == 2
                            ? list::clear
                            : () -> {
                                list.add(new Keyed("z", 3));
                                p.key = 2;
                            };
            boolean result = call == 0 ? list.addIfAbsent(o) : list.remove(o);
            all.append(result).append(list).append(o.comparisons).append(' ');
        }
        return all.toString();
    }

    @Test
    public void secondSearchSkipsWhatItHasCompared() throws Exception {
        CopyOnWriteArrayListTest.<Keyed>onReplacement(
                list -> same(secondSearch(list), "true[p, z, o]2 true[p, z]3 false[]2 "));
    }

    /** An object can be unequal to itself, and the searches ask it. */
    private static class NeverEqual {
        @Override
        public boolean equals(Object o) {
            return false;
        }

        @Override
        public int hashCode() {
            return 0;
        }
    }

    @Test
    public void searchesCallEqualsForTheSameObject() throws Exception {
        CopyOnWriteArrayListTest.<Object>onReplacement(
                list -> {
                    Object o = new NeverEqual();
                    list.add(o);
                    same(list.indexOf(o), -1);
                    same(list.indexOf(o, 0), -1);
                    same(list.lastIndexOf(o), -1);
                    same(list.lastIndexOf(o, 0), -1);
                    same(list.contains(o), false);
                });
    }

    /** Overrides what other methods of the JDK's list call. */
    private static class Overriding extends CopyOnWriteArrayList<String> {
        private int hidden;

        @Override
        public int size() {
            return super.size() - hidden;
        }

        @Override
        public int indexOf(Object o) {
            return super.indexOf(((String) o).toLowerCase());
        }

        @Override
        public <T> T[] toArray(T[] a) {
            hidden++;
            return super.toArray(a);
        }
    }

    @Test
    public void overriddenMethodsAreCalled() throws Exception {
        check(
                "random",
                () -> {
                    Overriding list = new Overriding();
                    list.add("a");
                    same(list.contains("A"), true);
                    same(list.isEmpty(), false);
                    list.toArray(String[]::new);
                    same(list.isEmpty(), true);
                });
    }

    /** The field that the program's {@code size} reads is shared, so its two orders count. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void overriddenSizeIsSeen() throws InterruptedException {
        Overriding list = new Overriding();
        run(() -> list.isEmpty(), () -> list.hidden = 1);
    }

    /** Both orders of a reader and a writer are found by the strategies that take samples. */
    @Test
    public void bothOrdersInSamples() throws Exception {
        for (String strategy : List.of("random", "pct")) {
            boolean[] seen = new boolean[2];
            check(
                    strategy,
                    () -> {
                        CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>();
                        int[] size = new int[1];
                        runUnchecked(() -> size[0] = list.size(), () -> list.add(1));
                        seen[size[0]] = true;
                    });
            assertTrue(seen[0] && seen[1], strategy);
        }
    }

    /** Two threads that add if absent, and a third that removes: never two equal elements. */
    @Test
    public void absentMeansAbsent() throws Exception {
        for (String strategy : List.of("random", "pct", "trust")) {
            JmcModelCheckerReport report =
                    check(
                            strategy,
                            () -> {
                                CopyOnWriteArrayList<Integer> list = new CopyOnWriteArrayList<>();
                                runUnchecked(
                                        () -> list.addIfAbsent(1),
                                        () -> list.addIfAbsent(1),
                                        () -> list.remove((Integer) 1));
                                same(list.size() < 2, true);
                            });
            assertEquals(0, report.getBlockedIterations(), strategy);
        }
    }
}
