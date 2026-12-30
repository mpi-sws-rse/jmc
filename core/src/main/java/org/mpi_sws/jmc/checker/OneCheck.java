package org.mpi_sws.jmc.checker;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.GenerationCarrier;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/**
 * Lets one check or replay run at a time in a JVM. They share the runtime, so a second one would disturb the
 * first and be disturbed by it.
 *
 * <p>An earlier check can still run although its caller has given it up, for example after a time limit of
 * JUnit that runs the test on a thread of its own. The next check waits a while for it to end, and is refused
 * if it does not.
 */
public final class OneCheck {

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

    /** Lets the next check begin; to be closed once, on any thread. */
    public interface Hold extends AutoCloseable {
        @Override
        void close();
    }

    /**
     * Keeps every check and replay of the JVM out until the result is closed. {@link JmcModelChecker} does so for
     * each check; a tool that runs executions itself does it for all of them together, and can then start no check
     * in between.
     *
     * <p>If the caller is interrupted, it is not during that time, and is again when the result is closed: an
     * interrupted main would not get its turn.
     *
     * @return what ends it
     * @throws JmcCheckerException if a check still runs; nothing has changed then. A call by the program of
     *     that check fails that check too, also if the program catches the exception
     */
    public static Hold hold() throws JmcCheckerException {
        Thread caller = Thread.currentThread();
        if (caller == owner || caller instanceof GenerationCarrier || caller instanceof MpThread) {
            try {
                JmcRefusal.refuse("a check inside the program of another check");
            } catch (JmcUnsupportedFeatureException e) {
                throw new JmcCheckerException(e.getMessage(), e);
            }
        }
        if (!FREE.tryAcquire() && (caller == owner || !becomesFree())) {
            refused = true;
            Thread running = owner;
            String text =
                    "not supported: a check while another one runs in this JVM"
                            + (running == null ? "" : ", on the thread \"" + running.getName() + "\"")
                            + ". It may have been given up after a time limit and still run. Run this check in a"
                            + " JVM of its own.";
            throw new JmcCheckerException(text, new JmcUnsupportedFeatureException(text));
        }
        owner = caller;
        refused = false;
        boolean interrupted = Thread.interrupted();
        AtomicBoolean closed = new AtomicBoolean();
        return () -> {
            if (closed.compareAndSet(false, true)) {
                owner = null;
                FREE.release();
                if (interrupted) {
                    caller.interrupt();
                }
            }
        };
    }

    private static boolean becomesFree() {
        try {
            return FREE.tryAcquire(refused ? Math.min(AGAIN_MILLIS, WAIT_MILLIS) : WAIT_MILLIS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
