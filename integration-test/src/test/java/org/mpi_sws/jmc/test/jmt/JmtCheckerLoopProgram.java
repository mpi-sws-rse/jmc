package org.mpi_sws.jmc.test.jmt;

/** Programs of {@link JmtCheckerLoopTest}. */
public class JmtCheckerLoopProgram {

    int x;

    /**
     * The main thread reads a field that another thread writes, without order, and then joins a
     * thread that waits without end. Every execution ends with threads that wait, and there is
     * one execution for each value read.
     */
    public void raceThenJoinWaiter() {
        Thread writer = new Thread(() -> x = 1);
        writer.start();
        int read = x;
        join(writer);
        Object m = new Object();
        Thread waiter =
                new Thread(
                        () -> {
                            synchronized (m) {
                                try {
                                    m.wait();
                                } catch (InterruptedException e) {
                                    throw new IllegalStateException(e);
                                }
                            }
                        });
        waiter.start();
        join(waiter);
        // Not reached, as the join does not end; it keeps the value read in use.
        if (read != 0 && read != 1) {
            throw new AssertionError("read " + read);
        }
    }

    /**
     * The main thread reads a field that another thread writes, without order: one execution for
     * each value read.
     */
    public void race() {
        Thread writer = new Thread(() -> x = 1);
        writer.start();
        int read = x;
        join(writer);
        if (read != 0 && read != 1) {
            throw new AssertionError("read " + read);
        }
    }

    /** Fails with an assertion failure whose cause is an assertion failure. */
    public void failsWithCause() {
        throw new AssertionError("outer", new AssertionError("inner"));
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
