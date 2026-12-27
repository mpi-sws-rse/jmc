package org.mpi_sws.jmc.test.deadlock;

/** Its static initialiser waits for a thread that does not use this class. */
final class WaitsWhileInitialised {

    static int value;

    static {
        Thread thread = new Thread(new Other());
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        value = 1;
    }

    private WaitsWhileInitialised() {}

    /** What the thread does. */
    static final class Other implements Runnable {
        @Override
        public void run() {
            synchronized (this) {
                notifyAll();
            }
        }
    }
}
