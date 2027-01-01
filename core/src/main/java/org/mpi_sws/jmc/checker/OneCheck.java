package org.mpi_sws.jmc.checker;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.GenerationCarrier;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/**
 * Lets one check or replay run at a time in a JVM. They share the runtime, so a second one would disturb the
 * first and be disturbed by it.
 *
 * <p>An earlier check can still run although its caller has given it up, for example after a time limit of
 * JUnit that runs the test on a thread of its own. The next check waits a while for it to end, and is refused
 * if it does not.
 *
 * <p>The check that runs does not count the waiting thread as one that could still run code of its program. If that
 * program has started the thread, this is wrong; the two cases look alike, so the attempt is a limit of the result of
 * each check that runs while the thread waits.
 */
public final class OneCheck {

    private static final Logger LOGGER = LogManager.getLogger(OneCheck.class);

    /** What a check with managed static initialisation does not see. */
    private static final String UNSEEN_INITIALISER =
            "With jmcManagedStatics=on, a check can miss the static initialiser of an"
                    + " instrumented class, or run it too late, and give a wrong result without a"
                    + " further message: if code that is not instrumented is the first to use the"
                    + " class by reflection, a method or variable handle or Class.forName, creates"
                    + " an object of it with an argument that reads what the initialiser writes,"
                    + " or reads a static field of a subclass that has a finalizer or is marked to"
                    + " be ignored. Instrument that code too, or leave the option out. The user"
                    + " guide says more.";

    /** How long the first check waits for an earlier one, in milliseconds; the default is 10 s. */
    private static final long WAIT_MILLIS =
            Math.max(0, Long.getLong("jmc.reset.threadWaitMillis", 10_000));

    /** How long a check waits after one was refused already. */
    private static final long AGAIN_MILLIS = 1_000;

    private static final Semaphore FREE = new Semaphore(1);

    /** The thread that runs the check, or that has taken the hold if none runs; or null. */
    private static volatile Thread owner;

    /** The threads that wait for their turn. */
    private static final Set<Thread> WAITING = ConcurrentHashMap.newKeySet();

    /** Whether a check was refused since the last one that could begin. */
    private static volatile boolean refused;

    private OneCheck() {}

    /**
     * The right to run checks, one after the other, while every other check of the JVM is kept out. It belongs to
     * whoever has this object, on any thread: {@link JmcModelChecker#check(JmcTestTarget, Hold)}.
     */
    public static final class Hold implements AutoCloseable {

        /** Whether a check runs under this hold. Guarded by this. */
        private boolean busy;

        private boolean closed;

        private Hold() {}

        /** Lets others begin a check. If a check still runs under this hold, that is when it has ended. */
        @Override
        public synchronized void close() {
            if (!closed) {
                closed = true;
                if (!busy) {
                    free();
                }
            }
        }

        private void free() {
            owner = null;
            FREE.release();
        }

        /**
         * Begins a check under this hold.
         *
         * @return what ends it
         * @throws JmcCheckerException if one runs under it already
         * @throws IllegalStateException if the hold is closed
         */
        synchronized Runnable begin() throws JmcCheckerException {
            if (busy) {
                refuseInside();
                noteAttempt(Thread.currentThread());
                throw refusal();
            }
            if (closed) {
                throw new IllegalStateException("The hold is closed");
            }
            busy = true;
            Thread caller = Thread.currentThread();
            Thread before = owner;
            owner = caller;
            // An interrupted main would not get its turn.
            boolean interrupted = Thread.interrupted();
            return () -> {
                synchronized (this) {
                    busy = false;
                    owner = before;
                    if (closed) {
                        free();
                    }
                }
                if (interrupted) {
                    caller.interrupt();
                }
            };
        }
    }

    /**
     * Keeps every check and replay of the JVM out until the result is closed, except the checks that get the
     * result. {@link JmcModelChecker} does so for each check; a tool whose run consists of several checks does it
     * for all of them together. The tool must pass the hold to each of its checks: one without it is refused.
     *
     * @return the hold
     * @throws JmcCheckerException if a check still runs or somebody else has a hold; nothing has changed then. A
     *     call by the program of a check fails that check too, also if the program catches the exception
     */
    public static Hold hold() throws JmcCheckerException {
        refuseInside();
        if (!FREE.tryAcquire()) {
            if (Thread.currentThread() == owner) {
                throw refusal();
            }
            if (!becomesFree()) {
                throw refusal();
            }
        }
        owner = Thread.currentThread();
        refused = false;
        return new Hold();
    }

    /** Refuses a check that the program of a check starts, and records it for that check. */
    private static void refuseInside() throws JmcCheckerException {
        Thread caller = Thread.currentThread();
        if (caller == owner || caller instanceof GenerationCarrier || caller instanceof MpThread) {
            try {
                JmcRefusal.refuse("a check inside the program of another check");
            } catch (JmcUnsupportedFeatureException e) {
                throw new JmcCheckerException(e.getMessage(), e);
            }
        }
    }

    /** Notes for the check that runs that another thread wants to begin one, whether it then waits or is refused. */
    private static void noteAttempt(Thread thread) {
        CheckLimits.note(
                "the thread \""
                        + thread.getName()
                        + "\" tried to begin another check during this one; if the program of this check has started"
                        + " that thread, what the thread does in the program is not covered");
    }

    /**
     * Begins the limits of a check. A thread that waits already is one of them: its own note can be gone, because
     * several checks can run while it waits. With managed static initialisation, warns of what the check does not see.
     */
    static void beginLimits() {
        CheckLimits.begin();
        WAITING.forEach(OneCheck::noteAttempt);
        if ("on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY))) {
            LOGGER.warn(UNSEEN_INITIALISER);
        }
    }

    private static JmcCheckerException refusal() {
        refused = true;
        Thread running = owner;
        String text =
                "not supported: a check while another one runs in this JVM"
                        + (running == null ? "" : ", on the thread \"" + running.getName() + "\"")
                        + ". It may have been given up after a time limit and still run. Run this check in a"
                        + " JVM of its own.";
        return new JmcCheckerException(text, new JmcUnsupportedFeatureException(text));
    }

    private static boolean becomesFree() {
        Thread caller = Thread.currentThread();
        try {
            // In this order: a check that begins now finds the thread, or the note comes after its begin.
            WAITING.add(caller);
            noteAttempt(caller);
            try (JmcRefusal.Supervision waits = JmcRefusal.supervise()) {
                return FREE.tryAcquire(
                        refused ? Math.min(AGAIN_MILLIS, WAIT_MILLIS) : WAIT_MILLIS, TimeUnit.MILLISECONDS);
            }
        } catch (InterruptedException e) {
            caller.interrupt();
            return false;
        } finally {
            WAITING.remove(caller);
        }
    }
}
