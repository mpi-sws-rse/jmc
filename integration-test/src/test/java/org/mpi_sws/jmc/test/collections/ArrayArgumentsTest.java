package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * A method of a replaced class writes an array that another thread reads. For each method, trust must
 * reach the execution in which the read comes first and the one in which it comes last: of the two
 * tests, one fails to find its error if the write is not reported.
 */
public class ArrayArgumentsTest {

    /** Separate, because an assert statement gives its class a static initializer. */
    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    /** Calls the method of the superclass, not through an interface. */
    private static class Names extends CopyOnWriteArrayList<String> {
        void copyTo(String[] target) {
            super.toArray(target);
        }
    }

    private static void strings(Consumer<String[]> writer, boolean early) throws InterruptedException {
        String[] array = {null};
        Thread thread = new Thread(() -> writer.accept(array));
        thread.start();
        boolean missed = array[0] == null;
        thread.join();
        Check.that(missed != early);
    }

    private static void bytes(boolean early) throws InterruptedException {
        byte[] array = new byte[8];
        Thread thread = new Thread(() -> ThreadLocalRandom.current().nextBytes(array));
        thread.start();
        boolean missed = array[7] == 0;
        thread.join();
        Check.that(missed != early);
    }

    /** A map with the entries 1 and 2; another thread adds 3 when it has seen the first element. */
    private static Object[] addedMeanwhile(
            Object[] array, BiFunction<ConcurrentHashMap<Integer, Integer>, Object[], Object[]> copy)
            throws InterruptedException {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        map.put(1, 1);
        map.put(2, 2);
        Thread thread =
                new Thread(
                        () -> {
                            if (array[0] != null) {
                                map.put(3, 3);
                            }
                        });
        thread.start();
        Object[] result = copy.apply(map, array);
        thread.join();
        return result;
    }

    private static void ofSuperclass(boolean early) throws InterruptedException {
        Names names = new Names();
        names.add("a");
        strings(names::copyTo, early);
    }

    private static void ofKeys(boolean early) throws InterruptedException {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        map.put("a", "b");
        ConcurrentHashMap.KeySetView<String, String> keys = map.keySet();
        Function<String[], String[]> copy = keys::toArray;
        strings(copy::apply, early);
    }

    private static void ofSkipListKeys(boolean early) throws InterruptedException {
        ConcurrentSkipListMap<String, String> map = new ConcurrentSkipListMap<>();
        map.put("a", "b");
        Function<String[], String[]> copy = map.keySet()::toArray;
        strings(copy::apply, early);
    }

    private static void stamp(boolean early) throws InterruptedException {
        AtomicStampedReference<String> reference = new AtomicStampedReference<>("a", 1);
        int[] stamp = new int[1];
        Thread thread = new Thread(() -> reference.get(stamp));
        thread.start();
        boolean missed = stamp[0] == 0;
        thread.join();
        Check.that(missed != early);
    }

    /** So the tests of the bytes can tell a missing write by a zero. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    public void lastRandomByteIsNotZero() {
        byte[] array = new byte[8];
        ThreadLocalRandom.current().nextBytes(array);
        Check.that(array[7] != 0);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void addedWhileTheKeysAreCopied() throws InterruptedException {
        Check.that(addedMeanwhile(new Object[4], (map, a) -> map.keySet().toArray(a))[2] == null);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void addedWhileTheValuesAreCopied() throws InterruptedException {
        Check.that(addedMeanwhile(new Object[4], (map, a) -> map.values().toArray(a))[2] == null);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void addedWhileTheEntriesAreCopied() throws InterruptedException {
        Check.that(addedMeanwhile(new Object[4], (map, a) -> map.entrySet().toArray(a))[2] == null);
    }

    /** The array fits at the start; the result is another one, which has all three keys. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void arrayBecomesTooSmall() throws InterruptedException {
        Object[] array = new Object[2];
        Object[] result = addedMeanwhile(array, (map, a) -> map.keySet().toArray(a));
        Check.that(
                result == array || result.length != 3 || !array[1].equals(2) || !result[2].equals(3));
    }

    /** Whether main sees the null that is written behind the only element. */
    private static void behindTheElements(boolean early) throws InterruptedException {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        map.put("a", "b");
        String[] array = {"x", "x"};
        Thread thread = new Thread(() -> map.keySet().toArray(array));
        thread.start();
        boolean missed = array[1] != null;
        thread.join();
        Check.that(missed != early);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readFirstNullBehindTheElements() throws InterruptedException {
        behindTheElements(true);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readLastNullBehindTheElements() throws InterruptedException {
        behindTheElements(false);
    }

    /** The result is a new array and the given one is not written, so there is one execution. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectExecutions(1)
    public void arrayThatIsTooSmallIsNotWritten() throws InterruptedException {
        ConcurrentHashMap<String, String> map = new ConcurrentHashMap<>();
        map.put("a", "b");
        map.put("c", "d");
        String[] array = {"x"};
        Thread thread = new Thread(() -> map.keySet().toArray(array));
        thread.start();
        Check.that(array[0].equals("x"));
        thread.join();
        Check.that(array[0].equals("x"));
    }

    /** Without another thread: the array itself with a null behind the elements, or a new one. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    public void resultsAsInTheJdk() {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        map.put(1, 1);
        map.put(2, 2);
        Integer[] large = {7, 7, 7, 7};
        Check.that(map.keySet().toArray(large) == large);
        Check.that(large[0] == 1 && large[1] == 2 && large[2] == null && large[3] == 7);
        Integer[] exact = {7, 7};
        Check.that(map.values().toArray(exact) == exact && exact[1] == 2);
        Integer[] small = {7};
        Integer[] result = map.keySet().toArray(small);
        Check.that(result != small && result.length == 2 && result[1] == 2 && small[0] == 7);
        boolean thrown = false;
        try {
            map.keySet().toArray(new String[2]);
        } catch (ArrayStoreException e) {
            thrown = true;
        }
        Check.that(thrown);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readFirstRandomBytes() throws InterruptedException {
        bytes(true);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readLastRandomBytes() throws InterruptedException {
        bytes(false);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readFirstCallOfTheSuperclass() throws InterruptedException {
        ofSuperclass(true);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readLastCallOfTheSuperclass() throws InterruptedException {
        ofSuperclass(false);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readFirstReferenceToAKeySet() throws InterruptedException {
        ofKeys(true);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readLastReferenceToAKeySet() throws InterruptedException {
        ofKeys(false);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readFirstReferenceToASkipListKeySet() throws InterruptedException {
        ofSkipListKeys(true);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readLastReferenceToASkipListKeySet() throws InterruptedException {
        ofSkipListKeys(false);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readFirstStamp() throws InterruptedException {
        stamp(true);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy(schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    @JmcExpectAssertionFailure
    public void readLastStamp() throws InterruptedException {
        stamp(false);
    }
}
