package org.mpi_sws.jmc.uninstrumented;

/** A thread of a library. */
public class Worker extends Thread {

    private final Runnable task;

    public Worker(Runnable task) {
        this.task = task;
        setDaemon(true);
    }

    @Override
    public void run() {
        task.run();
    }
}
