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
import java.util.ConcurrentModificationException;
import java.util.EmptyStackException;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.ListIterator;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.Spliterator;
import java.util.Stack;
import java.util.Vector;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Threads that share only a {@link Vector} or a {@link Stack}. The expected numbers of executions are
 * counted by hand. A synchronized call is one critical section of the vector's monitor, and every
 * order of the critical sections counts. {@code hasNext} and {@code hasMoreElements} read the number
 * of elements without the monitor: they see it before or after a write, as far as the order of the
 * critical sections leaves both open. The position of an iterator that only one thread uses is read
 * from that thread's own writes, so it adds no execution.
 */
public class VectorTest {

    /** Separate, because an assert statement gives its class a static initializer. */
    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    private static void run(Runnable... bodies) {
        List<Thread> threads = new ArrayList<>();
        for (Runnable body : bodies) {
            threads.add(new Thread(body));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        try {
            for (Thread thread : threads) {
                thread.join();
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The two orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void twoAdds() {
        Vector<Integer> vector = new Vector<>();
        run(() -> vector.add(1), () -> vector.add(2));
        Check.that(vector.size() == 2);
    }

    /** Three calls that add: 3! orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void threeAdds() {
        Vector<Integer> vector = new Vector<>();
        run(() -> vector.add(1), () -> vector.addElement(2), () -> vector.add(0, 3));
        Check.that(vector.size() == 3);
    }

    /** The reader's critical section is before or after the writer's. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void addAndSize() {
        List<Integer> vector = new Vector<>();
        run(() -> vector.add(1), () -> vector.size());
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sizeMayMissTheElement() {
        Vector<Integer> vector = new Vector<>();
        int[] seen = new int[1];
        run(() -> vector.add(1), () -> seen[0] = vector.size());
        Check.that(seen[0] == 1);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sizeMaySeeTheElement() {
        Vector<Integer> vector = new Vector<>();
        int[] seen = new int[1];
        run(() -> vector.add(1), () -> seen[0] = vector.size());
        Check.that(seen[0] == 0);
    }

    /** Both take the monitor, as in the JDK, and trust counts each order of two critical sections. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void twoReadersWithTheMonitor() {
        Vector<Integer> vector = new Vector<>(List.of(1));
        run(() -> vector.size(), () -> vector.get(0));
    }

    /** Two reads without the monitor, and no write besides: one execution. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void twoReadersWithoutTheMonitor() {
        Vector<Integer> vector = new Vector<>(List.of(1));
        run(
                () -> vector.elements().hasMoreElements(),
                () -> vector.elements().hasMoreElements());
    }

    /** The read without the monitor sees the number before or after the write. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void addAndHasMoreElements() {
        Vector<Integer> vector = new Vector<>();
        run(() -> vector.add(1), () -> vector.elements().hasMoreElements());
    }

    /** Runs an iteration beside an addition, and returns whether the iterator has failed. */
    private static boolean iterationFails(Vector<Integer> vector) {
        boolean[] failed = new boolean[1];
        run(
                () -> {
                    try {
                        for (Integer i : vector) {
                            // only the calls of the iterator
                        }
                    } catch (ConcurrentModificationException e) {
                        failed[0] = true;
                    }
                },
                () -> vector.add(2));
        return failed[0];
    }

    /**
     * The iteration of one element is: iterator, hasNext, next, hasNext. The addition is
     *
     * <ul>
     *   <li>before iterator: 1, both elements are visited;
     *   <li>between iterator and next: hasNext sees the old or the new number, 2, and next fails;
     *   <li>after next: the first hasNext sees the old number. The second one sees the old number and
     *       the iteration ends, 1; or the new one, and the next call of next fails, 1.
     * </ul>
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(5)
    public void addAndIteration() {
        Vector<Integer> vector = new Vector<>(List.of(1));
        iterationFails(vector);
        Check.that(vector.size() == 2);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void iterationCanFail() {
        Check.that(!iterationFails(new Vector<>(List.of(1))));
    }

    /** With the monitor held around the iteration it cannot fail: the two orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void iterationWithTheMonitor() {
        Vector<Integer> vector = new Vector<>(List.of(1));
        run(
                () -> {
                    synchronized (vector) {
                        for (Integer i : vector) {
                            // a modification would fail the check
                        }
                    }
                },
                () -> vector.add(2));
    }

    /** Visits all elements by index, beside a removal, and returns whether an index was too large. */
    private static boolean loopFails(Vector<Integer> vector) {
        boolean[] failed = new boolean[1];
        run(
                () -> {
                    int size = vector.size();
                    try {
                        for (int i = 0; i < size; i++) {
                            vector.elementAt(i);
                        }
                    } catch (ArrayIndexOutOfBoundsException e) {
                        failed[0] = true;
                    }
                },
                () -> vector.removeElementAt(0));
        return failed[0];
    }

    /**
     * The loop has three critical sections: size, elementAt(0), elementAt(1). The removal is before
     * the first of them, after which the loop has two; between two of them, where elementAt(1) fails;
     * or after the last: 1 + 2 + 1.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void loopByIndexAndRemoval() {
        loopFails(new Vector<>(List.of(1, 2)));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void loopByIndexCanFail() {
        Check.that(!loopFails(new Vector<>(List.of(1, 2))));
    }

    private static void addIfAbsent(Vector<Integer> vector) {
        if (!vector.contains(1)) {
            vector.add(1);
        }
    }

    /** The block takes the monitor of the calls, so there are two critical sections. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void checkThenActWithTheMonitor() {
        Vector<Integer> vector = new Vector<>();
        Runnable body =
                () -> {
                    synchronized (vector) {
                        addIfAbsent(vector);
                    }
                };
        run(body, body);
        Check.that(vector.size() == 1);
    }

    /**
     * If one thread checks after the other has added, it does not add: 2. Else both checks are before
     * both additions: 2 orders of the checks times 2 orders of the additions.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void checkThenAct() {
        Vector<Integer> vector = new Vector<>();
        run(() -> addIfAbsent(vector), () -> addIfAbsent(vector));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void checkThenActCanAddTwice() {
        Vector<Integer> vector = new Vector<>();
        run(() -> addIfAbsent(vector), () -> addIfAbsent(vector));
        Check.that(vector.size() == 1);
    }

    private static int takeWhenThere(Vector<Integer> vector) {
        synchronized (vector) {
            while (vector.isEmpty()) {
                try {
                    vector.wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            return vector.remove(0);
        }
    }

    private static void waitAndNotify() {
        Vector<Integer> vector = new Vector<>();
        int[] taken = new int[1];
        run(
                () -> taken[0] = takeWhenThere(vector),
                () -> {
                    synchronized (vector) {
                        vector.add(1);
                        vector.notifyAll();
                    }
                });
        Check.that(taken[0] == 1 && vector.isEmpty());
    }

    /** The producer comes first and nobody waits, or the consumer comes first and waits. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void waitForAnElement() {
        waitAndNotify();
    }

    /** Runs hasMoreElements and nextElement beside a removal, and returns whether there was no element. */
    private static boolean enumerationFails() {
        Vector<Integer> vector = new Vector<>(List.of(1));
        boolean[] failed = new boolean[1];
        run(
                () -> {
                    Enumeration<Integer> elements = vector.elements();
                    if (elements.hasMoreElements()) {
                        try {
                            elements.nextElement();
                        } catch (NoSuchElementException e) {
                            failed[0] = true;
                        }
                    }
                },
                () -> vector.removeElementAt(0));
        return failed[0];
    }

    /**
     * If hasMoreElements sees the new number, there is no other call: 1. If it sees the old one,
     * nextElement is before or after the removal: 2.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(3)
    public void enumerationAndRemoval() {
        enumerationFails();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void enumerationCanFail() {
        Check.that(!enumerationFails());
    }

    /**
     * As in the JDK, addAll counts its modification, by a read and a write, before it takes the
     * monitor. These two accesses of both threads have 4 results: one thread reads what the other has
     * written, 2; or both read the initial value, and the writes have 2 orders. Each goes with the 2
     * orders of the critical sections: 4 * 2.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void twoAddAlls() {
        Vector<Integer> vector = new Vector<>();
        run(() -> vector.addAll(List.of(1)), () -> vector.addAll(List.of(2)));
        Check.that(vector.size() == 2);
    }

    /**
     * A stream takes the monitor when it starts and reads the elements without it. If it starts after
     * the call of set, it sees the new element: 1. Else it sees the old or the new one: 2.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(3)
    public void streamAndSet() {
        Vector<Integer> vector = new Vector<>(List.of(1));
        run(() -> vector.stream().forEach(i -> {}), () -> vector.set(0, 2));
    }

    /** Two threads that each take the element of one enumeration; whether one has found none. */
    private static boolean sharedEnumerationFails() {
        Enumeration<Integer> elements = new Vector<>(List.of(1)).elements();
        return bothFail(
                () -> {
                    if (elements.hasMoreElements()) {
                        elements.nextElement();
                    }
                });
    }

    private static boolean sharedIteratorFails() {
        ListIterator<Integer> elements = new Vector<>(List.of(1)).listIterator();
        return bothFail(
                () -> {
                    if (elements.hasNext()) {
                        elements.next();
                    }
                });
    }

    /** Runs the body in two threads, and returns whether one of them has found no element. */
    private static boolean bothFail(Runnable body) {
        boolean[] failed = new boolean[2];
        Runnable[] bodies = new Runnable[2];
        for (int t = 0; t < 2; t++) {
            int me = t;
            bodies[t] =
                    () -> {
                        try {
                            body.run();
                        } catch (NoSuchElementException e) {
                            failed[me] = true;
                        }
                    };
        }
        run(bodies);
        return failed[0] || failed[1];
    }

    /**
     * If one thread sees the position that the other has written, it ends: 2. Else both see the first
     * position, and nextElement has 2 orders; the later one fails.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void sharedEnumeration() {
        sharedEnumerationFails();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedEnumerationCanFail() {
        Check.that(!sharedEnumerationFails());
    }

    /** As in sharedEnumeration: 2 + 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void sharedIterator() {
        sharedIteratorFails();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedIteratorCanFail() {
        Check.that(!sharedIteratorFails());
    }

    /** Runs each call of an iterator, which stands between two elements, beside another call. */
    private static void eachBesideOnIterator(
            List<Consumer<ListIterator<Integer>>> calls, Consumer<ListIterator<Integer>> other) {
        for (Consumer<ListIterator<Integer>> call : calls) {
            ListIterator<Integer> elements = new Vector<>(List.of(1, 2)).listIterator();
            elements.next();
            run(() -> call.accept(elements), () -> other.accept(elements));
        }
    }

    /** Each call sees the position before or after next has written it: 2 for each of the 4 calls, 2^4. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(16)
    public void nextOfASharedIterator() {
        eachBesideOnIterator(
                List.of(
                        i -> i.hasNext(),
                        i -> i.hasPrevious(),
                        i -> i.nextIndex(),
                        i -> i.previousIndex()),
                i -> i.next());
    }

    /** Each call writes the position once, before or after it is read: 2 for each of the 4 calls, 2^4. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(16)
    public void positionOfASharedIterator() {
        eachBesideOnIterator(
                List.of(
                        i -> i.previous(),
                        i -> i.remove(),
                        i -> i.add(3),
                        i -> i.forEachRemaining(e -> {})),
                i -> i.nextIndex());
    }

    /** Two threads that advance a spliterator over one element; how many have got the element. */
    private static int advanced() {
        Spliterator<Integer> elements = new Vector<>(List.of(1)).spliterator();
        // takes the array and the number of elements
        elements.estimateSize();
        int[] taken = new int[2];
        run(
                () -> elements.tryAdvance(e -> taken[0] = e),
                () -> elements.tryAdvance(e -> taken[1] = e));
        return taken[0] + taken[1];
    }

    /**
     * A spliterator reads and writes its position without the monitor. If one thread reads what the
     * other has written, it ends: 2. Else both get the element, and their writes have 2 orders.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void sharedSpliterator() {
        advanced();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void sharedSpliteratorCanGiveAnElementTwice() {
        Check.that(advanced() == 1);
    }

    /** Collects a stream beside a modification; the text of the list, or of the failure. */
    private static String collected(
            Vector<Integer> vector, Consumer<Vector<Integer>> modification) {
        String[] result = new String[1];
        run(
                () -> {
                    try {
                        result[0] = vector.stream().collect(Collectors.toList()).toString();
                    } catch (ConcurrentModificationException e) {
                        result[0] = "modified";
                    }
                },
                () -> modification.accept(vector));
        return result[0];
    }

    /**
     * If the stream takes the monitor after clear, it has no elements: 1. Else it reads both elements and
     * then the number of modifications without the monitor, while clear writes the two elements and then
     * that number, in the same order. Each of the three reads sees the old or the new value: 2^3.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(9)
    public void streamAndClear() {
        collected(new Vector<>(List.of(1, 2)), v -> v.clear());
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void streamCanSeeHalfOfClear() {
        Check.that(!collected(new Vector<>(List.of(1, 2)), v -> v.clear()).equals("[null, 2]"));
    }

    /**
     * If the stream takes the monitor after the removal: 1. Else it reads the elements 0, 1, 2 and then
     * the number of modifications, while the removal writes the elements 0 and 1, the number, and then
     * element 2. The reads of 0 and 1 see the old or the new value: 2 * 2. Those of 2 and the number have
     * 3 results, since the stream cannot see the new element 2 and then the old number: 1 + 2 * 2 * 3.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(13)
    public void streamAndRemoval() {
        collected(new Vector<>(List.of(1, 2, 3)), v -> v.removeElementAt(0));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void streamCanSeeHalfOfARemoval() {
        String list = collected(new Vector<>(List.of(1, 2, 3)), v -> v.removeElementAt(0));
        Check.that(!list.equals("[2, 2, 3]"));
    }

    /** The element of the array is read before or after copyInto writes it. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void copyIntoAnArrayThatAnotherThreadReads() {
        Vector<Integer> vector = new Vector<>(List.of(1));
        Integer[] array = new Integer[1];
        Integer[] seen = new Integer[1];
        run(() -> vector.copyInto(array), () -> seen[0] = array[0]);
    }

    /** A vector created through a constructor reference is replaced as well. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void constructorReference() {
        Supplier<Vector<Integer>> create = Vector::new;
        Vector<Integer> vector = create.get();
        run(() -> vector.size(), () -> vector.add(1));
    }

    /** Overrides a method that another one calls, and has a synchronized method of its own. */
    private static class Names extends Vector<String> {
        @Override
        public void insertElementAt(String name, int index) {
            super.insertElementAt(name.toLowerCase(), index);
        }

        synchronized boolean addIfAbsent(String name) {
            return !contains(name) && super.add(name);
        }
    }

    /** The method of the subclass holds the monitor of the calls that it makes: two orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void subclass() {
        Names names = new Names();
        run(() -> names.addIfAbsent("a"), () -> names.addIfAbsent("a"));
        Check.that(names.size() == 1);
        names.add(0, "B");
        Check.that(names.get(0).equals("b"));
    }

    private static class Tasks extends Stack<Integer> {}

    /** Two threads that each take the element of a stack if there is one; whether one has found none. */
    private static boolean popFails(Stack<Integer> stack) {
        boolean[] failed = new boolean[2];
        stack.push(1);
        Runnable[] bodies = new Runnable[2];
        for (int t = 0; t < 2; t++) {
            int me = t;
            bodies[t] =
                    () -> {
                        if (!stack.empty()) {
                            try {
                                stack.pop();
                            } catch (EmptyStackException e) {
                                failed[me] = true;
                            }
                        }
                    };
        }
        run(bodies);
        return failed[0] || failed[1];
    }

    /** As in checkThenAct, empty and pop are a critical section each: 2 + 2 * 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(6)
    public void stack() {
        Stack<Integer> stack = new Stack<>();
        popFails(stack);
        Check.that(stack.isEmpty());
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void popCanFail() {
        Check.that(!popFails(new Tasks()));
    }

    private static void eachBeside(
            List<Consumer<Vector<Integer>>> calls, Consumer<Vector<Integer>> other) {
        for (Consumer<Vector<Integer>> call : calls) {
            Vector<Integer> vector = new Vector<>(List.of(2, 1));
            run(() -> call.accept(vector), () -> other.accept(vector));
        }
    }

    /** Each reading call is before or after a writer: 2 for each of the 7 calls, 2^7. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void readingCalls1() {
        eachBeside(
                List.of(
                        v -> v.isEmpty(),
                        v -> v.contains(1),
                        v -> v.indexOf(1),
                        v -> v.lastIndexOf(1),
                        v -> v.get(0),
                        v -> v.firstElement(),
                        v -> v.lastElement()),
                v -> v.add(3));
    }

    /** Also these hold the monitor all the time: 2 for each of the 7 calls, 2^7. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void readingCalls2() {
        eachBeside(
                List.of(
                        v -> v.toArray(),
                        v -> v.containsAll(List.of(1, 2)),
                        v -> v.toString(),
                        v -> v.hashCode(),
                        v -> v.equals(List.of(1)),
                        v -> v.clone(),
                        v -> v.iterator()),
                v -> v.add(3));
    }

    /** Each modifying call is before or after a reader: 2 for each of the 7 calls, 2^7. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void modifyingCalls1() {
        eachBeside(
                List.of(
                        v -> v.set(0, 3),
                        v -> v.setElementAt(3, 0),
                        v -> v.remove(0),
                        v -> v.remove((Integer) 1),
                        v -> v.insertElementAt(3, 1),
                        v -> v.clear(),
                        v -> v.setSize(1)),
                v -> v.size());
    }

    /**
     * Each modifying call is before or after a reader: 2 for each of the 7 calls, 2^7. The reader does
     * not read the number of modifications, which addAll writes without the monitor.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(128)
    public void modifyingCalls2() {
        eachBeside(
                List.of(
                        v -> v.addAll(List.of(3)),
                        v -> v.addAll(0, List.of(3)),
                        v -> v.removeIf(i -> i == 1),
                        v -> v.removeAll(List.of(1)),
                        v -> v.retainAll(List.of(1)),
                        v -> v.replaceAll(i -> i + 1),
                        v -> v.sort(null)),
                v -> v.size());
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(300)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/vector")
                                .build())
                .check(new JmcFunctionalTestTarget("vector", program::run));
    }

    /** All strategies find the errors of the wrong programs. */
    @Test
    public void errorsAreFound() throws Exception {
        List<Supplier<Boolean>> programs =
                List.of(
                        () -> iterationFails(new Vector<>(List.of(1))),
                        () -> loopFails(new Vector<>(List.of(1, 2))),
                        VectorTest::enumerationFails,
                        VectorTest::sharedEnumerationFails,
                        VectorTest::sharedIteratorFails,
                        () -> popFails(new Stack<>()));
        for (String strategy : List.of("random", "pct", "trust")) {
            for (int i = 0; i < programs.size(); i++) {
                Supplier<Boolean> program = programs.get(i);
                boolean[] seen = new boolean[2];
                check(strategy, () -> seen[program.get() ? 1 : 0] = true);
                assertTrue(seen[0] && seen[1], strategy + ", program " + i);
            }
        }
    }

    /** No strategy finds an error in the right programs. */
    @Test
    public void rightPrograms() throws Exception {
        List<Runnable> programs =
                List.of(
                        this::twoAdds,
                        this::iterationWithTheMonitor,
                        this::checkThenActWithTheMonitor,
                        VectorTest::waitAndNotify,
                        this::subclass);
        for (String strategy : List.of("random", "pct", "trust")) {
            for (Runnable program : programs) {
                JmcModelCheckerReport report = check(strategy, program);
                if (!strategy.equals("trust")) {
                    // trust can also stop an execution that is not possible
                    assertEquals(0, report.getBlockedIterations(), strategy);
                }
            }
        }
    }

    /** The lists that a stream can give beside clear. */
    @Test
    public void resultsOfAStream() throws Exception {
        Set<String> seen = new HashSet<>();
        check(
                "trust",
                () -> seen.add(collected(new Vector<>(List.of(1, 2)), v -> v.clear())));
        assertEquals(
                Set.of("[]", "[1, 2]", "[null, 2]", "[1, null]", "[null, null]", "modified"), seen);
    }

    /** The replacement reports the writes of copyInto, however the program calls it. */
    @Test
    public void copyIntoIsNotUnknown() throws Exception {
        Object[] array = new Object[1];
        List<Runnable> programs =
                List.of(
                        () -> new Vector<>(List.of(1)).copyInto(array),
                        () -> {
                            Names names = new Names();
                            names.add("a");
                            names.copyInto(array);
                        },
                        () -> {
                            Vector<Integer> vector = new Vector<>(List.of(1));
                            Consumer<Object[]> copy = vector::copyInto;
                            copy.accept(array);
                        });
        for (Runnable program : programs) {
            // another test in the same JVM can be the reason for another note
            String incomplete = check("trust", program).getIncomplete();
            assertTrue(incomplete == null || !incomplete.contains("copyInto"), incomplete);
        }
    }

    /**
     * A stream beside a sort that writes more than one element can see other states than in the JDK, and
     * the JDK can leave the vector partly sorted if the comparator fails; the report says so.
     */
    @Test
    public void limitsOfSort() throws Exception {
        assertEquals(
                List.of(),
                check("trust", () -> new Vector<>(List.of(1, 2)).sort(null)).getLimits());
        assertEquals(
                List.of(
                        "While Vector.sort runs, a stream of the same vector can see other"
                                + " intermediate states than in Java."),
                check("trust", () -> new Vector<>(List.of(2, 1)).sort(null)).getLimits());
        List<String> limits =
                check(
                                "trust",
                                () -> {
                                    Vector<Integer> vector = new Vector<>(List.of(2, 1));
                                    assertThrows(
                                            IllegalStateException.class,
                                            () ->
                                                    vector.sort(
                                                            (a, b) -> {
                                                                throw new IllegalStateException();
                                                            }));
                                    Check.that(vector.equals(List.of(2, 1)));
                                })
                        .getLimits();
        assertEquals(1, limits.size());
        assertTrue(limits.get(0).startsWith("Vector.sort: "), limits.get(0));
    }

    @SuppressWarnings("unchecked")
    private static Vector<Integer> jdkVector() {
        try {
            // Not replaced by the agent.
            return (Vector<Integer>)
                    Class.forName("java.util.Vector").getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** A vector that a library has made has no events, so its use ends the check. */
    @Test
    public void vectorOfALibrary() {
        Vector<Integer> vector = jdkVector();
        for (String strategy : List.of("random", "pct", "trust")) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class, () -> check(strategy, () -> vector.size()));
            assertEquals("not supported: java.util.Vector.size()", e.getMessage());
        }
    }

    /** Outside a check the replacement works as the JDK's class. */
    @Test
    public void outsideACheck() {
        Vector<Integer> vector = new Vector<>();
        assertTrue(vector.getClass() != Vector.class);
        vector.add(1);
        vector.add(0, 2);
        assertEquals(List.of(2, 1), vector);
        assertThrows(
                ConcurrentModificationException.class,
                () -> {
                    for (Integer i : vector) {
                        vector.add(i);
                    }
                });
        assertThrows(ArrayIndexOutOfBoundsException.class, () -> vector.elementAt(3));
    }
}
