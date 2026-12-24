package org.mpi_sws.jmc.test.jmt;

/** Programs of {@link JmtLastIterationTest}. */
public class JmtLastIterationProgram {

    int x;

    volatile int v;

    /** Fails in every execution. */
    public void fails() {
        throw new AssertionError("always");
    }

    /** As {@link #fails}, after more time than the timeout of the test. */
    public void failsLate() {
        long end = System.nanoTime() + 20_000_000L;
        while (System.nanoTime() < end) {
            Thread.onSpinWait();
        }
        throw new AssertionError("always");
    }

    /** Fails in no execution. */
    public void passes() {
        x = 1;
    }

    /** Fails in every execution; there are two, by the order of the writes. */
    public void failsAfterRace() {
        Thread t = new Thread(() -> v = 1);
        t.start();
        v = 2;
        join(t);
        throw new AssertionError("always");
    }

    /** Fails in every execution; there are six, by the order of the writes. */
    public void failsAfterRaceOfThree() {
        Thread t = new Thread(() -> v = 1);
        Thread u = new Thread(() -> v = 3);
        t.start();
        u.start();
        v = 2;
        join(t);
        join(u);
        throw new AssertionError("always");
    }

    /**
     * Three writes without order, six executions.
     *
     * @return the value of the last write
     */
    public int lastOfThree() {
        Thread t = new Thread(() -> v = 1);
        Thread u = new Thread(() -> v = 3);
        t.start();
        u.start();
        v = 2;
        join(t);
        join(u);
        return v;
    }

    /**
     * Fails in one of two executions, which differ in the order of the write and the read.
     *
     * @param failing the value read in the execution that fails
     */
    public void failsInOneOrder(int failing) {
        Thread t = new Thread(() -> v = 1);
        t.start();
        int read = v;
        join(t);
        if (read == failing) {
            throw new AssertionError("read " + failing);
        }
    }

    /** Returns while the thread it has started is not joined, which the strategy rejects. */
    public void leavesThread() {
        new Thread(() -> x = 1).start();
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Fails in the executions in which the main thread reads the write of the other thread. The
     * accesses are not ordered, so the strategy has to decide whether such an execution is one
     * of the program.
     */
    public void failsInSomeExecutions() {
        Thread t = new Thread(() -> x = 1);
        t.start();
        int read = x;
        join(t);
        if (read == 1) {
            throw new AssertionError("read the write");
        }
    }
}
