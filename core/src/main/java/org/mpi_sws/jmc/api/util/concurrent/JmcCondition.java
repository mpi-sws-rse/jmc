package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.api.JmcObject;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpAwareStrategy;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Date;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;

/**
 * A condition of a {@link JmcReentrantLock}. Replacement for the conditions of {@link
 * java.util.concurrent.locks.ReentrantLock}.
 *
 * <p>Every waiting thread waits on a monitor of its own, as in this program, where {@code lock} is
 * the lock of the condition:
 *
 * <pre>
 *   await():  synchronized (mine) { waiting.addLast(mine); lock.unlock(); mine.wait(); }  lock.lock();
 *   signal(): first = waiting.pollFirst();  synchronized (first) { first.notify(); }
 * </pre>
 *
 * <p>The waiting thread enters its monitor before it gives the lock up, so no signal is lost. The
 * queue needs no events of its own: it is read and written only by the holder of the lock, and the
 * operations on the lock order these threads for the strategy.
 *
 * <p>As in the JDK, a signal wakes the thread that has waited longest. The documentation also allows
 * a wait to end without a signal; the JDK's class does not do this, and neither does this one.
 *
 * <p>A signal that comes before the wait is lost, and the thread can wait without end. The strategy
 * jmt reports this as a deadlock. Under trust, random, pct and fair-pct the execution is counted as
 * blocked, and the check goes on.
 *
 * <p>A thread that holds the lock more than once gives it up as often, and takes it as often after
 * the wait.
 *
 * <p>Not modelled, and ends the check: a wait with a time limit, a wait while graph coverage is measured,
 * and a wait under a strategy other than trust, random, pct, fair-pct and jmt. The estimators built on
 * trust refuse it; those built on random end with an error at the monitor of the wait. An interrupt of a
 * waiting thread is not modelled either; the report of the check names this limit.
 */
final class JmcCondition implements Condition {

    private static final String NAME = "java.util.concurrent.locks.Condition.";

    static final String INTERRUPT_LIMIT =
            "An interrupt of a thread that waits for a lock or at a condition is not modelled;"
                    + " behaviour that needs this is not covered.";

    private final JmcReentrantLock lock;

    /** A waiting thread and the monitor it waits on. */
    private record Waiter(Thread thread, JmcReentrantLock monitor) {}

    /** The waiting threads, the longest wait first; guarded by {@link #lock}. See {@link #waiting()}. */
    private final Deque<Waiter> queue = new ArrayDeque<>();

    /** The execution that {@link #queue} belongs to. */
    private long queueOf;

    /**
     * The waiting threads of this execution. The condition can be older, and a thread that was stopped at
     * the end of an earlier execution can still be in the queue.
     */
    private Deque<Waiter> waiting() {
        long now = Generation.current(); // first: a leftover thread then empties no newer queue
        Generation.exitIfLeftover();
        if (queueOf < now) {
            queue.clear();
            queueOf = now;
        }
        return queue;
    }

    JmcCondition(JmcReentrantLock lock) {
        this.lock = lock;
    }

    /** Whether this is a condition of the lock. */
    boolean isOf(JmcReentrantLock other) {
        return lock == other;
    }

    /** The number of waiting threads. The caller holds the lock. */
    int waiters() {
        return waiting().size();
    }

    /** The waiting threads, the longest wait first. The caller holds the lock. */
    List<Thread> waitingThreads() {
        List<Thread> threads = new ArrayList<>();
        for (Waiter waiter : waiting()) {
            threads.add(waiter.thread());
        }
        return threads;
    }

    @Override
    public void await() throws InterruptedException {
        JmcRuntime.refuseOutside(NAME + "await()");
        refuseWithoutWaiting("await()");
        CheckLimits.note(INTERRUPT_LIMIT);
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        enqueueAndWait();
    }

    @Override
    public void awaitUninterruptibly() {
        JmcRuntime.refuseOutside(NAME + "awaitUninterruptibly()");
        refuseWithoutWaiting("awaitUninterruptibly()");
        CheckLimits.note(INTERRUPT_LIMIT);
        try {
            enqueueAndWait();
        } catch (InterruptedException e) {
            // Not only an interrupt: waitOn also turns a halt by the runtime into this exception.
            throw new IllegalStateException(
                    "the wait was ended by an interrupt or by the runtime", e);
        }
    }

    private void enqueueAndWait() throws InterruptedException {
        checkHeld();
        int holds = lock.holdsOfCaller();
        if (JmcObject.notifiesNobody()) {
            // It would take a signal from another thread. It is halted again, with the lock held.
            JmcRuntime.haltAgain();
        }
        JmcReentrantLock mine = new JmcReentrantLock(new Object());
        mine.lock();
        // The program works with this class also for main and the threads of a pool.
        Waiter waiter = new Waiter(JmcThread.currentThread(), mine);
        waiting().addLast(waiter);
        try {
            for (int i = 0; i < holds; i++) {
                lock.release();
            }
            JmcObject.waitOn(mine);
            mine.unlock();
        } catch (Throwable t) {
            // It waits no longer: a signal after this goes to the next thread. If the exception came while
            // the lock was given up, a signal can have been lost on it before; only an interrupt by a
            // library, which is not modelled, lets the execution go on then.
            waiting().remove(waiter);
            giveBack(mine, t);
            throw t;
        } finally {
            // Also if the wait ends by an exception: in Java the thread holds the lock then too.
            for (int i = 0; i < holds; i++) {
                lock.acquire();
            }
        }
    }

    /** Leaves the monitor after a wait that ended by an exception, as the end of a synchronized block does. */
    private static void giveBack(JmcReentrantLock mine, Throwable reason) {
        try {
            if (mine.isHeldByCaller()) {
                mine.unlock();
            }
        } catch (Throwable t) {
            // The first exception is the one that ended the wait.
            if (t != reason) {
                reason.addSuppressed(t);
            }
        }
    }

    @Override
    public void signal() {
        checkHeld();
        if (JmcRuntime.isOutside()) {
            // Refused code wakes no task of the check, and outside a check nobody waits.
            return;
        }
        // The queue stays as it is: the thread that is not woken now waits for the next signal.
        if (!JmcObject.notifiesNobody()) {
            wakeFirst();
        }
    }

    @Override
    public void signalAll() {
        checkHeld();
        if (JmcRuntime.isOutside() || JmcObject.notifiesNobody()) {
            // Outside: as in signal().
            return;
        }
        while (!waiting().isEmpty()) {
            wakeFirst();
        }
    }

    private void wakeFirst() {
        Waiter first = waiting().pollFirst();
        if (first != null) {
            JmcReentrantLock monitor = first.monitor();
            monitor.lock();
            JmcObject.notifyOn(monitor);
            monitor.unlock();
        }
    }

    private void checkHeld() {
        // In refused code one lock stands for all.
        if (!lock.isHeldByCaller() && !JmcReentrantLock.holdsUncontrolled()) {
            // A thread that was stopped while it took the lock ends with the reason of the stop.
            JmcRuntime.rethrowIfCutShort();
            throw new IllegalMonitorStateException();
        }
    }

    @Override
    public boolean await(long time, TimeUnit unit) {
        JmcRuntime.refuseOutside(NAME + "await(long, TimeUnit)");
        throw refused("await(long, TimeUnit)");
    }

    @Override
    public long awaitNanos(long nanosTimeout) {
        JmcRuntime.refuseOutside(NAME + "awaitNanos(long)");
        throw refused("awaitNanos(long)");
    }

    @Override
    public boolean awaitUntil(Date deadline) {
        JmcRuntime.refuseOutside(NAME + "awaitUntil(Date)");
        throw refused("awaitUntil(Date)");
    }

    /**
     * Most of these strategies drop the events of a wait, and the thread would go on without a signal, or
     * refuse the wait under the name of {@code Object.wait()}. Those for message passing do not end an
     * execution in which a thread waits without end. The
     * wait has not been tested while graph coverage is measured.
     */
    private static void refuseWithoutWaiting(String method) {
        SchedulingStrategy strategy = JmcRuntime.strategy();
        if (strategy == null
                || strategy instanceof MeasureGraphCoverageStrategy
                || strategy instanceof TrustStrategy trust && !trust.supportsWait()
                || strategy instanceof MustStrategy
                || strategy instanceof MpAwareStrategy) {
            throw refused(method + " under this strategy; random, pct, trust and jmt support it");
        }
    }

    private static UnsupportedOperationException refused(String what) {
        JmcRefusal.refuse(NAME + what);
        return new UnsupportedOperationException(NAME + what);
    }
}
