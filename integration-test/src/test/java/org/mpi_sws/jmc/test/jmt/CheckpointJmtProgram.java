package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.test.mp.CheckpointStates;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/** Programs of {@link CheckpointJmtTest}: programs of the other jmt tests with a checkpoint at every position. */
public class CheckpointJmtProgram {

    int p;
    int x;
    int y;
    int a;
    int b;

    /**
     * {@code JmtAtomicTest.incrementsAreNotLost}.
     *
     * @param on whether to call checkpoint
     */
    public void increments(boolean on) {
        CheckpointStates.at(on);
        AtomicInteger x = new AtomicInteger(0);
        CheckpointStates.at(on);
        JmtLitmus.run(
                () -> {
                    CheckpointStates.at(on);
                    x.getAndIncrement();
                    CheckpointStates.at(on);
                },
                () -> {
                    CheckpointStates.at(on);
                    x.incrementAndGet();
                    CheckpointStates.at(on);
                });
        CheckpointStates.at(on);
        int last = x.get();
        CheckpointStates.at(on);
        if (last != 2) {
            throw new AssertionError("lost increment: " + last);
        }
    }

    /**
     * {@code JmtAtomicTest.compareAndSetPublishes}: a plain field published by a compare-and-set.
     *
     * @param on whether to call checkpoint
     */
    public void publishes(boolean on) {
        CheckpointStates.at(on);
        AtomicInteger x = new AtomicInteger(0);
        int[] out = new int[2];
        JmtLitmus.run(
                () -> {
                    CheckpointStates.at(on);
                    p = 1;
                    CheckpointStates.at(on);
                    x.compareAndSet(0, 1);
                    CheckpointStates.at(on);
                },
                () -> {
                    CheckpointStates.at(on);
                    out[0] = x.get();
                    CheckpointStates.at(on);
                    if (out[0] == 1) {
                        out[1] = p;
                        CheckpointStates.at(on);
                    }
                });
        CheckpointStates.at(on);
        if (out[0] != 0 && out[1] != 1) {
            throw new AssertionError("the write was not published");
        }
    }

    /**
     * {@code JmtWellBehavedTest.storeBufferingPlain}: in a well-behaved execution both reads read 0.
     *
     * @param on whether to call checkpoint
     */
    public void storeBuffering(boolean on) {
        CheckpointStates.at(on);
        JmtLitmus.run(
                () -> {
                    CheckpointStates.at(on);
                    x = 1;
                    CheckpointStates.at(on);
                    a = y;
                    CheckpointStates.at(on);
                },
                () -> {
                    CheckpointStates.at(on);
                    y = 1;
                    CheckpointStates.at(on);
                    b = x;
                    CheckpointStates.at(on);
                });
        CheckpointStates.at(on);
        if (a != 0 || b != 0) {
            throw new AssertionError("not well-behaved: " + a + ", " + b);
        }
    }

    /**
     * {@code JmtBlockedTest.twoMonitorsInOppositeOrders}: two of the executions end in a deadlock.
     *
     * @param on whether to call checkpoint
     */
    public void oppositeMonitors(boolean on) {
        ReentrantLock first = new ReentrantLock();
        ReentrantLock second = new ReentrantLock();
        CheckpointStates.at(on);
        JmtLitmus.run(
                () -> {
                    CheckpointStates.at(on);
                    first.lock();
                    CheckpointStates.at(on);
                    second.lock();
                    CheckpointStates.at(on);
                    second.unlock();
                    CheckpointStates.at(on);
                    first.unlock();
                    CheckpointStates.at(on);
                },
                () -> {
                    CheckpointStates.at(on);
                    second.lock();
                    CheckpointStates.at(on);
                    first.lock();
                    CheckpointStates.at(on);
                    first.unlock();
                    CheckpointStates.at(on);
                    second.unlock();
                    CheckpointStates.at(on);
                });
        CheckpointStates.at(on);
    }
}
