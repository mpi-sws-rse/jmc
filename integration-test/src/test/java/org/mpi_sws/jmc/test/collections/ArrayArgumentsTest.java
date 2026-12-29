package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicStampedReference;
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
        Check.that(array[7] != 0);
        Check.that(missed != early);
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
