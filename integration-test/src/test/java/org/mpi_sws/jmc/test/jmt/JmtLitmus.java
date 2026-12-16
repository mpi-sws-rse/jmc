package org.mpi_sws.jmc.test.jmt;

/** Runs the threads of a litmus test: all are started, then all are joined. */
final class JmtLitmus {

    private JmtLitmus() {}

    /**
     * Starts one thread per body, in the given order, and joins them in the same order.
     *
     * @param bodies the code of the threads
     */
    static void run(Runnable... bodies) {
        Thread[] threads = new Thread[bodies.length];
        for (int i = 0; i < bodies.length; i++) {
            threads[i] = new Thread(bodies[i]);
        }
        for (Thread t : threads) {
            t.start();
        }
        try {
            for (Thread t : threads) {
                t.join();
            }
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }
}
