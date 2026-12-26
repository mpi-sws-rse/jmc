package org.mpi_sws.jmc.test.threads;

import java.util.concurrent.Semaphore;

/**
 * The programs of {@link RefusalBeforeWorkerFailureTest} (instrumented). JMC does not model {@link
 * Semaphore}, so its constructor is a refused call. A worker is a thread other than main, and main
 * joins every worker. No {@code static} field.
 */
public class RefusalBeforeWorkerFailureProgram {

    /** A shared field: its accesses are events. */
    int x;

    /** Starts a worker with the given body. */
    private Thread start(Runnable body) {
        Thread worker = new Thread(body);
        worker.start();
        return worker;
    }

    /** Waits for the end of the worker. */
    private void join(Thread worker) {
        try {
            worker.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Makes the refused call and writes {@link #x} if it returns. */
    private void callThenWrite() {
        new Semaphore(1);
        x = 1;
    }

    /** Fails an assertion unless {@link #x} was written. */
    private void assertWritten() {
        if (x != 1) {
            throw new AssertionError("worker assertion");
        }
    }

    /** One worker makes the refused call. */
    public void callAlone() {
        join(start(this::callThenWrite));
    }

    /** One worker fails its assertion. */
    public void assertionAlone() {
        join(start(this::assertWritten));
    }

    /** A worker makes the refused call; a later one fails because the first has not written. */
    public void callThenAssertion() {
        join(start(this::callThenWrite));
        join(start(this::assertWritten));
    }

    /** A worker fails its assertion; a later one makes the refused call. */
    public void assertionThenCall() {
        join(start(this::assertWritten));
        join(start(this::callThenWrite));
    }

    /** Two workers run at the same time: one makes the refused call, the other one fails. */
    public void callBesideAssertion() {
        Thread calls = start(() -> new Semaphore(1));
        Thread fails = start(this::assertWritten);
        join(calls);
        join(fails);
    }

    /** One worker makes the refused call, and its {@code finally} block fails the assertion. */
    public void assertionInFinallyOfTheCall() {
        join(
                start(
                        () -> {
                            try {
                                callThenWrite();
                            } finally {
                                assertWritten();
                            }
                        }));
    }
}
