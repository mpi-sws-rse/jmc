package org.mpi_sws.jmc.checker;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * Lets one check or replay run at a time in a JVM. They share the runtime, so a second one would disturb the
 * first and be disturbed by it.
 *
 * <p>An earlier check can still run although its caller has given it up, for example after a time limit of
 * JUnit that runs the test on a thread of its own. The next check waits a while for it to end, and is refused
 * if it does not.
 */
final class OneCheck {

    /** How long the first check waits for an earlier one, in milliseconds; the default is 10 s. */
    private static final long WAIT_MILLIS =
            Math.max(0, Long.getLong("jmc.reset.threadWaitMillis", 10_000));

    /** How long a check waits after one was refused already. */
    private static final long AGAIN_MILLIS = 1_000;

    private static final Semaphore FREE = new Semaphore(1);

    /** The thread that runs the check, or null. */
    private static volatile Thread owner;

    /** Whether a check was refused since the last one that could begin. */
    private static volatile boolean refused;

    private OneCheck() {}

    /**
     * Begins a check. It has to be ended with {@link #leave} if this method returns.
     *
     * @throws JmcCheckerException if an earlier check still runs; nothing has changed then
     */
    static void enter() throws JmcCheckerException {
        Thread earlier = owner;
        boolean free = false;
        // A check inside a check of the same thread would wait for itself.
        if (earlier != Thread.currentThread()) {
            try {
                free =
                        FREE.tryAcquire(
                                refused ? Math.min(AGAIN_MILLIS, WAIT_MILLIS) : WAIT_MILLIS,
                                TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        if (!free) {
            refused = true;
            Thread running = owner;
            String text =
                    "not supported: a check while another one runs in this JVM"
                            + (running == null ? "" : ", on the thread \"" + running.getName() + "\"")
                            + ". It may have been given up after a time limit and still run. Run this check in a"
                            + " JVM of its own.";
            throw new JmcCheckerException(text, new JmcUnsupportedFeatureException(text));
        }
        owner = Thread.currentThread();
        refused = false;
    }

    static void leave() {
        owner = null;
        FREE.release();
    }
}
