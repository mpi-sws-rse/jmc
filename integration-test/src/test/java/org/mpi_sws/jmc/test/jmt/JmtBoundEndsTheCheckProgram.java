package org.mpi_sws.jmc.test.jmt;

/** Two executions without an unjustified read: the read of the volatile field gives 0 or 1. */
public class JmtBoundEndsTheCheckProgram {
    private volatile int v;

    /** Runs it. */
    public void run() {
        Thread t = new Thread(() -> v = 1);
        t.start();
        int a = v;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (a > 1) {
            throw new AssertionError(a);
        }
    }
}
