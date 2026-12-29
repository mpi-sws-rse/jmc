package org.mpi_sws.jmc.uninstrumented;

import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A pool as libraries write them: it overrides {@code execute} and adds a method of its own. */
public class CountingPool extends ThreadPoolExecutor {

    private int submitted;

    public CountingPool() {
        super(
                1,
                1,
                1,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(),
                task -> {
                    Thread thread = new Thread(task);
                    thread.setDaemon(true);
                    return thread;
                });
    }

    @Override
    public void execute(Runnable task) {
        submitted++;
        super.execute(task);
    }

    public void executeTwice(Runnable task) {
        execute(task);
        execute(task);
    }

    @Override
    public String toString() {
        return "pool " + submitted;
    }
}
