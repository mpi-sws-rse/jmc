package org.mpi_sws.jmc.test.threads;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * The programs of {@link WorkerFailureAtTheBoundTest} (instrumented). In each, main starts one
 * thread, the worker. No {@code static} field.
 */
public class WorkerFailureAtTheBoundProgram {

    /** Written by the worker before it ends or fails. */
    private final AtomicInteger x = new AtomicInteger(0);

    /** Read in the endless loops; never written after its creation. */
    private final AtomicInteger y = new AtomicInteger(0);

    /** Reads {@link #y} until it has a value that nobody writes. */
    private void loop() {
        while (y.get() < 2) {
            // waits for a write that nobody does
        }
    }

    /** Starts a worker with the given body and joins it if {@code joined}. */
    private void runWorker(Runnable body, boolean joined) {
        Thread worker = new Thread(body);
        worker.start();
        if (joined) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** The worker throws {@code failure}; main, which joins it or not, loops. */
    public void workerFailsAndMainLoops(AssertionError failure, boolean joined) {
        runWorker(
                () -> {
                    x.set(1);
                    throw failure;
                },
                joined);
        loop();
    }

    /** As above with a join, and main turns the exception that ends its loop into an error. */
    public void workerFailsAndMainTurnsItsHaltIntoAFailure(AssertionError failure) {
        try {
            workerFailsAndMainLoops(failure, true);
        } catch (RuntimeException e) {
            throw new AssertionError("of main", e);
        }
    }

    /** The worker ends normally, and main, which has joined it, loops. */
    public void workerEndsAndMainLoops() {
        runWorker(() -> x.set(1), true);
        loop();
    }

    /** The worker ends by {@code exception}, and main, which has joined it, loops. */
    public void workerThrowsAndMainLoops(RuntimeException exception) {
        runWorker(
                () -> {
                    x.set(1);
                    throw exception;
                },
                true);
        loop();
    }

    /** The worker and main both loop. */
    public void bothLoop() {
        runWorker(this::loop, false);
        loop();
    }

    /** The worker loops, and main ends without a join. */
    public void workerLoopsAndMainEnds() {
        runWorker(this::loop, false);
    }

    /**
     * The worker loops, and its {@code finally} block fails; main joins it.
     *
     * @param leaving run by the worker when it leaves the loop
     */
    public void workerFailsInFinally(Runnable leaving) {
        runWorker(
                () -> {
                    try {
                        loop();
                    } finally {
                        leaving.run();
                        if (y != null) {
                            throw new AssertionError("on the way out");
                        }
                    }
                },
                true);
    }

    /**
     * The worker loops, and its handler for every {@link Throwable} fails; main joins it.
     *
     * @param leaving run by the worker when it leaves the loop
     */
    public void workerFailsInCatch(Runnable leaving) {
        runWorker(
                () -> {
                    try {
                        loop();
                    } catch (Throwable t) {
                        leaving.run();
                        throw new AssertionError("on the way out", t);
                    }
                },
                true);
    }
}
