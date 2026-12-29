package org.mpi_sws.jmc.api;

import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.LeftoverThreadExit;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * Static entry points that replace {@link Object}'s monitor and identity methods under JMC.
 *
 * <p>The instrumentation agent rewrites {@code o.wait()/notify()/notifyAll()} into the static {@code
 * objectWait}/{@code objectNotify}/{@code objectNotifyAll} calls here (see the agent's
 * {@code JmcWaitNotifyVisitor}); each reports the corresponding monitor event to the runtime and
 * yields, so {@code TrackWaitNotify} can serialize wait/notify. This class also holds the
 * reflection-based handlers ({@code handleHashCode}, {@code handleToString}, {@code handleEquals},
 * and the {@code TODO} {@code handleClone}/{@code handleFinalize}) that dispatch to the {@code jmc*}
 * methods the agent's {@code JmcNativeMethodVisitor} generates, giving JMC deterministic identity
 * semantics.
 */
public class JmcObject {
    /**
     * Replacement for {@code o.wait()}: waits on the monitor with no timeout.
     *
     * @param o the monitor object to wait on
     * @throws InterruptedException if the wait is interrupted
     */
    public static void objectWait(Object o) throws InterruptedException {
        objectWait(o, 0);
    }

    /**
     * Replacement for {@code o.wait(timeout)}.
     *
     * <p>Looks up the {@link JmcReentrantLock} backing the monitor object, reports a {@code WAIT_EVENT} and
     * yields — which lets {@code TrackWaitNotify} park this task and release its lock — then
     * re-acquires the lock and reports a {@code WAKEUP_EVENT}. The timeout is currently not modeled.
     *
     * @param o the monitor object to wait on
     * @param timeoutMillis the requested timeout in milliseconds (not modeled)
     * @throws InterruptedException if the wait or wakeup is interrupted
     * @throws IllegalMonitorStateException if the task does not hold the monitor
     */
    public static void objectWait(Object o, long timeoutMillis) throws InterruptedException {
        JmcRuntime.refuseOutside("java.lang.Object.wait()");
        waitOn(heldMonitor(o), timeoutMillis, o instanceof Thread);
    }

    /**
     * Waits on the monitor that a lock stands for, without a time limit. For the replacements; not
     * for programs.
     *
     * @param lock the lock of the monitor, held by the calling thread
     * @throws InterruptedException if the wait or wakeup is interrupted
     */
    public static void waitOn(JmcReentrantLock lock) throws InterruptedException {
        waitOn(lock, 0, false);
    }

    private static void waitOn(JmcReentrantLock lock, long timeoutMillis, boolean onThread)
            throws InterruptedException {
        if (notifiesNobody()) {
            // It is no waiter either: it would take a notification from another one. It is halted again,
            // with the monitor held, so that its cleanup goes on.
            JmcRuntime.haltAgain();
        }
        Object o = lock.getInstance();
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.WAIT_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("object", o)
                        .param("timeout", timeoutMillis)
                        .param("onThread", onThread)
                        .build();
        Object left = lock.leaveForWait();
        try {
            waitForTurn(event, "Wait");
            lock.lock();
        } finally {
            lock.returnAfterWait(left);
        }

        event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.WAKEUP_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("object", o)
                        .build();
        waitForTurn(event, "Wakeup");
    }

    /** Reports an event of {@code Object.wait}, and waits for the next turn of the task. */
    private static void waitForTurn(JmcRuntimeEvent event, String what) throws InterruptedException {
        try {
            JmcRuntime.updateEventAndYield(event);
        } catch (RuntimeException e) {
            throwIfStopped(e);
            throw new InterruptedException(what + " interrupted: " + e.getMessage());
        }
    }

    /**
     * Throws what has ended a wait, unless it stands for an interrupt. If JMC stops the task or has
     * refused the wait, an interrupt would be wrong: a program often ignores one in a loop around the
     * wait and would go on for ever with the monitor.
     */
    private static void throwIfStopped(RuntimeException e) {
        if (JmcRefusal.refused() != null
                || JmcRuntime.isToldToStop()
                || e instanceof HaltTaskException
                || e instanceof HaltExecutionException halt && halt.isReexecutionNeeded()) {
            throw e;
        }
    }

    /**
     * The lock behind a monitor that the calling task holds.
     *
     * @param o the object
     * @return its lock
     * @throws IllegalMonitorStateException if the task does not hold the monitor, as in Java
     */
    private static JmcReentrantLock heldMonitor(Object o) {
        if (o == null) {
            JmcRuntime.countStep();
            throw new NullPointerException();
        }
        JmcReentrantLock lock = JmcRuntimeUtils.getSyncLock(o);
        if (lock != null && (lock.isHeldByCaller() || lock.isTakenOver())) {
            return lock;
        }
        JmcRuntime.countStep();
        JmcRuntime.rethrowIfCutShort();
        throw new IllegalMonitorStateException("current thread is not owner");
    }

    /**
     * Replacement for {@code o.notify()}: reports a {@code NOTIFY_EVENT}, and yields.
     *
     * <p>Looks up the monitor's {@link JmcReentrantLock} (throwing if the task does not
     * hold the monitor); {@code TrackWaitNotify} then moves one of the object's waiters
     * toward runnable.
     *
     * @param o the monitor object to signal
     * @throws IllegalMonitorStateException if the task does not hold the monitor
     */
    public static void objectNotify(Object o) {
        if (JmcReentrantLock.holdsUncontrolled()) {
            // As outside a check: nobody waits there.
            return;
        }
        JmcReentrantLock lock = heldMonitor(o);
        if (JmcRuntime.isOutside()) {
            // Nobody waits: that is refused there.
            return;
        }
        notifyOn(lock);
    }

    /**
     * Notifies one task that waits on the monitor that a lock stands for. For {@link
     * #objectNotify(Object)} and the replacements; not for programs.
     *
     * @param lock the lock of the monitor, held by the calling task
     */
    public static void notifyOn(JmcReentrantLock lock) {
        Object o = lock.getInstance();
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.NOTIFY_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("object", o)
                        .build();
        reportNotification(event);
    }

    /**
     * Replacement for {@code o.notifyAll()}: reports a {@code NOTIFY_ALL_EVENT}, and
     * yields.
     *
     * <p>Looks up the monitor's {@link JmcReentrantLock} (throwing if the task does not
     * hold the monitor); {@code TrackWaitNotify} then moves all of the object's waiters
     * toward runnable.
     *
     * @param o the monitor object to signal
     * @throws IllegalMonitorStateException if the task does not hold the monitor
     */
    public static void objectNotifyAll(Object o) {
        if (JmcReentrantLock.holdsUncontrolled()) {
            // As outside a check: nobody waits there.
            return;
        }
        JmcReentrantLock lock = heldMonitor(o);
        if (JmcRuntime.isOutside()) {
            // Nobody waits: that is refused there.
            return;
        }
        o = lock.getInstance();
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.NOTIFY_ALL_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("object", o)
                        .build();
        reportNotification(event);
    }

    /**
     * Whether a notification of the calling task wakes nobody. A task that was halted notifies nobody:
     * what it does in a {@code finally} block, for example after a false assumption, is no part of the
     * execution. For this class and the replacements; not for programs.
     *
     * @return whether the calling task was halted while the execution goes on
     */
    public static boolean notifiesNobody() {
        if (JmcRuntime.isTaskHalted() && !JmcRuntime.hasExecutionEnded()) {
            // It goes on with its cleanup, which can release a lock that another task waits for.
            JmcRuntime.countStep();
            return true;
        }
        return false;
    }

    /**
     * Reports the event, and yields. Neither an interrupt meanwhile nor a halt without an error is the
     * matter of notify.
     */
    private static void reportNotification(JmcRuntimeEvent event) {
        if (notifiesNobody()) {
            return;
        }
        try {
            JmcRuntime.updateEvent(event);
            JmcRuntime.yield();
        } catch (HaltExecutionException e) {
            if (!(e.givenCause() instanceof InterruptedException)
                    && e.getType() != HaltExecutionException.Type.ALL_OK) {
                throw e;
            }
        }
    }

    // ========== Native Object Method Handlers ==========

    /**
     * Rethrows the {@link LeftoverThreadExit} that a reflectively invoked method threw, so that a
     * thread of an earlier iteration or check keeps unwinding; wraps any other failure.
     *
     * @param e the failure of the reflective call
     * @param message the message of the wrapping exception
     * @return the wrapping exception, to be thrown by the caller
     * @throws LeftoverThreadExit if the invoked method threw it
     */
    private static RuntimeException exitOrWrap(InvocationTargetException e, String message) {
        if (e.getCause() instanceof LeftoverThreadExit) {
            throw (LeftoverThreadExit) e.getCause();
        }
        return new RuntimeException(message, e);
    }

    /**
     * Handles hashCode() calls - invokes jmcHashCode() via reflection if it exists,
     * otherwise calls obj.hashCode()
     */
    public static int handleHashCode(Object obj) {
        if (obj == null) return 0;

        try {
            Method method = obj.getClass().getMethod("jmcHashCode");
            method.setAccessible(true);
            return (int) method.invoke(obj);
        } catch (NoSuchMethodException e) {
            return obj.hashCode();
        } catch (InvocationTargetException e) {
            throw exitOrWrap(e, "Failed to invoke jmcHashCode");
        } catch (IllegalAccessException e) {
            throw new RuntimeException("Failed to invoke jmcHashCode", e);
        }
    }

    /**
     * Produces the default {@code Object.toString} form ({@code ClassName@hexHashCode}) using JMC's
     * {@link #handleHashCode} so the hash is deterministic. Used as the fallback by {@link
     * #handleToString} and by the generated {@code jmcToString} methods.
     *
     * @param obj the object to render
     * @return the {@code ClassName@hexHashCode} representation
     */
    public static String toString(Object obj) {
        return obj.getClass().getName() + "@" + Integer.toHexString(handleHashCode(obj));
    }

    /**
     * Handles toString() calls - invokes jmcToString() via reflection if it exists,
     * otherwise calls obj.toString()
     */
    public static String handleToString(Object obj) {
        if (obj == null) return "null";

        try {
            Method method = obj.getClass().getMethod("jmcToString");
            method.setAccessible(true);
            return (String) method.invoke(obj);
        } catch (NoSuchMethodException e) {
            return toString(obj);

        } catch (InvocationTargetException e) {
            throw exitOrWrap(e, "Failed to invoke jmcToString");
        } catch (IllegalAccessException e) {
            throw new RuntimeException("Failed to invoke jmcToString", e);
        }
    }

    /**
     * Handles equals(Object) calls - invokes jmcEquals(Object) via reflection if it exists,
     * otherwise calls obj.equals(other)
     */
    public static boolean handleEquals(Object obj, Object other) {
        if (obj == null) return other == null;

        try {
            Method method = obj.getClass().getMethod("jmcEquals", Object.class);
            method.setAccessible(true);
            return (boolean) method.invoke(obj, other);
        } catch (NoSuchMethodException e) {
            return obj.equals(other);
        } catch (InvocationTargetException e) {
            throw exitOrWrap(e, "Failed to invoke jmcEquals");
        } catch (IllegalAccessException e) {
            throw new RuntimeException("Failed to invoke jmcEquals", e);
        }
    }




    /**
     * Handles clone() calls - invokes clone__jmc__() via reflection
     * TODO :: Fix This
     */
    public static Object handleClone(Object obj) {
        if (obj == null) return null;

        try {
            Method method = obj.getClass().getMethod("clone__jmc__");
            method.setAccessible(true);
            return method.invoke(obj);
        } catch (NoSuchMethodException e) {
            // Try calling clone() directly (may fail if not Cloneable)
            try {
                Method cloneMethod = obj.getClass().getMethod("clone");
                cloneMethod.setAccessible(true);
                return cloneMethod.invoke(obj);
            } catch (InvocationTargetException ex) {
                throw exitOrWrap(ex, "Failed to invoke clone");
            } catch (Exception ex) {
                throw new RuntimeException("Failed to invoke clone", ex);
            }
        } catch (InvocationTargetException e) {
            throw exitOrWrap(e, "Failed to invoke clone__jmc__");
        } catch (IllegalAccessException e) {
            throw new RuntimeException("Failed to invoke clone__jmc__", e);
        }
    }

    /**
     * Handles finalize() calls - invokes finalize__jmc__() via reflection
     * TODO :: Fix This
     */
    public static void handleFinalize(Object obj) {
        if (obj == null) return;
        try {
            Method method = obj.getClass().getDeclaredMethod("finalize__jmc__");
            method.setAccessible(true);
            method.invoke(obj);
        } catch (NoSuchMethodException e) {
            // No custom finalize, do nothing
        } catch (InvocationTargetException e) {
            throw exitOrWrap(e, "Failed to invoke finalize__jmc__");
        } catch (IllegalAccessException e) {
            throw new RuntimeException("Failed to invoke finalize__jmc__", e);
        }
    }

}
