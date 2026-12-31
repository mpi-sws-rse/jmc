package org.mpi_sws.jmc.test.jmt;

import java.util.concurrent.atomic.AtomicInteger;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Programs that change an object which no run creates: a constant of an enum, and an array
 * that the test hands to every run. Each has a race on another field, so that a check with
 * the strategy jmt or jmt-blocked has more than one run.
 */
public class JmtObjectOfAnEarlierRunProgram {

    /** One constant with a counter. */
    enum Counter {
        ONE;
        int hits;
    }

    /**
     * Not instrumented: keeps an object from one check to the next without an event. It knows
     * the object only as an {@code Object}, as the class of an atomic integer is not the same
     * in instrumented code.
     */
    @JmcIgnoreInstrumentation
    static final class Keep {
        static Object kept;

        private Keep() {}

        static void put(Object object) {
            kept = object;
        }

        static Object get() {
            return kept;
        }
    }

    /** A box with a field, for an object from outside that is no array. */
    public static final class Box {
        int n;
        volatile int v;
    }

    private int other;

    private int race() {
        Thread t = new Thread(() -> other = 1);
        t.start();
        int seen = other;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return seen;
    }

    /**
     * Adds one to the counter of the enum constant.
     *
     * @return the counter as the run finds it
     */
    public int countInAnEnumConstant() {
        int found = Counter.ONE.hits;
        Counter.ONE.hits = found + 1;
        return found + 0 * race();
    }

    /**
     * Adds one to the first element of an array from outside the run.
     *
     * @param cell the array
     * @return the element as the run finds it
     */
    public int countInAnArrayFromOutside(int[] cell) {
        int found = cell[0];
        cell[0] = found + 1;
        return found + 0 * race();
    }

    /**
     * Only reads the first element of an array from outside the run.
     *
     * @param cell the array
     * @return the element
     */
    public int readAnArrayFromOutside(int[] cell) {
        return cell[0] + 0 * race();
    }

    /**
     * Adds one to the first element of an array that the run creates.
     *
     * @return the element as the run finds it
     */
    public int countInAnArrayOfTheRun() {
        return countInAnArrayFromOutside(new int[1]);
    }

    /**
     * Adds one to the first element of an array from outside that only this program uses.
     *
     * @param cell the array
     * @return the element as the run finds it
     */
    public int countOnce(int[] cell) {
        return countInAnArrayFromOutside(cell);
    }

    /**
     * Adds one to the first element of an array from outside, and fails in every execution.
     *
     * @param cell the array
     * @return nothing
     */
    public int countAndFail(int[] cell) {
        countInAnArrayFromOutside(cell);
        throw new AssertionError("counted and failed");
    }

    private volatile int turn;

    /**
     * Adds one to the first element of an array from outside, lets a thread and the main
     * thread access a volatile field, which gives two executions without a data race, and
     * fails in both.
     *
     * @param cell the array
     * @return nothing
     */
    public int countAndFailInTwoOrders(int[] cell) {
        cell[0] = cell[0] + 1;
        Thread t = new Thread(() -> turn = 1);
        t.start();
        int seen = turn;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        throw new AssertionError("counted and failed in two orders, seen " + seen);
    }

    /**
     * The first access to the box is a write.
     *
     * @param box the box
     * @return what the race gives
     */
    public int assignABoxFromOutside(Box box) {
        box.n = 5;
        return race();
    }

    /**
     * A thread writes the volatile field of the box; main reads the other field afterwards.
     *
     * @param box the box
     * @return the field as the run finds it
     */
    public int aThreadWritesABoxFromOutside(Box box) {
        int found = box.n;
        Thread t = new Thread(() -> box.v = 1);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return found + 0 * race();
    }

    /**
     * Every run ends with the main thread waiting without end; the element is written only in
     * the {@code finally} block that the stopped main thread passes through.
     *
     * @param cell the array
     */
    public void writeInFinally(int[] cell) {
        int seen = race();
        if (cell[0] != 0) {
            throw new AssertionError("read " + cell[0] + " after reading " + seen);
        }
        Object m = new Object();
        try {
            synchronized (m) {
                try {
                    m.wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        } finally {
            cell[0] = 1;
        }
    }

    /**
     * Creates an atomic integer and has it kept.
     *
     * @return 0
     */
    public int createAnAtomic() {
        Keep.put(new AtomicInteger());
        return 0;
    }

    /**
     * Updates the kept atomic integer, which no run of this check has created or assigned.
     *
     * @return its value as the run finds it
     */
    public int updateTheKeptAtomic() {
        int found = ((AtomicInteger) Keep.get()).getAndIncrement();
        return found + 0 * race();
    }

    /**
     * A thread waits without end and updates the kept atomic integer in a {@code finally}
     * block, which it passes only when it is stopped after the end of the run. Main reads the
     * atomic integer and then waits for the thread, so every run ends blocked.
     *
     * @param stores whether the update stores: otherwise it is a compare-and-set that fails
     */
    public void aThreadUpdatesInFinally(boolean stores) {
        AtomicInteger kept = (AtomicInteger) Keep.get();
        int seen = race();
        if (kept.get() != 0) {
            throw new AssertionError("read " + kept.get() + " after reading " + seen);
        }
        Object m = new Object();
        Thread t =
                new Thread(
                        () -> {
                            try {
                                synchronized (m) {
                                    try {
                                        m.wait();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }
                            } finally {
                                if (stores) {
                                    kept.getAndIncrement();
                                } else {
                                    kept.compareAndSet(5, 6);
                                }
                            }
                        });
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
