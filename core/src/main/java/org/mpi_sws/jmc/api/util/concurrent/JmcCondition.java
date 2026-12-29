package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.api.JmcObject;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.state.StateStrategy;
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
 * jmt reports this as a deadlock. Under random, pct and fair-pct the execution ends, is counted as
 * blocked, and the check goes on.
 *
 * <p>A thread that holds the lock more than once gives it up as often, and takes it as often after
 * the wait.
 *
<<<<<<< HEAD
 * <p>Not modelled, and ends the check: a wait with a time limit, and a wait under a strategy other
 * than random, pct, fair-pct and jmt. An interrupt does not end a wait; the report of the check names this limit.
=======
 * <p>Not modelled, and ends the check: a wait with a time limit, and a wait under a strategy that has
 * no waiting. An interrupt of a waiting thread is not modelled either; the report of the check
 * names this limit.
>>>>>>> t3-1229-79c38992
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
        refuseWithoutWaiting("await()");
        CheckLimits.note(INTERRUPT_LIMIT);
        if (Thread.interrupted()) {
            throw new InterruptedException();
        }
        enqueueAndWait();
    }

    @Override
    public void awaitUninterruptibly() {
        refuseWithoutWaiting("awaitUninterruptibly()");
        try {
            enqueueAndWait();
        } catch (InterruptedException e) {
            // Not only an interrupt: waitOn also turns a halt by the runtime into this exception.
            throw new IllegalStateException(
                    "the wait was ended by an interrupt or by the runtime", e);
        }
    }

    private void enqueueAndWait() throws InterruptedException {
        int holds = lock.holdsOfCaller();
        if (holds == 0) {
            throw new IllegalMonitorStateException();
        }
        if (JmcObject.notifiesNobody()) {
            // It would take a signal from another thread. It is halted again, with the lock held.
            JmcRuntime.rethrowIfCutShort();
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
            // It waits no longer: a signal after this goes to the next thread. No other thread has
            // run since the wait ended.
            waiting().remove(waiter);
            throw t;
        } finally {
            // Also if the wait ends by an exception: in Java the thread holds the lock then too.
            for (int i = 0; i < holds; i++) {
                lock.acquire();
            }
        }
    }

    @Override
    public void signal() {
        checkHeld();
        // The queue stays as it is: the thread that is not woken now waits for the next signal.
        if (!JmcObject.notifiesNobody()) {
            wakeFirst();
        }
    }

    @Override
    public void signalAll() {
        checkHeld();
        if (JmcObject.notifiesNobody()) {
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
        if (!lock.isHeldByCaller()) {
            throw new IllegalMonitorStateException();
        }
    }

    @Override
    public boolean await(long time, TimeUnit unit) {
        throw refused("await(long, TimeUnit)");
    }

    @Override
    public long awaitNanos(long nanosTimeout) {
        throw refused("awaitNanos(long)");
    }

    @Override
    public boolean awaitUntil(Date deadline) {
        throw refused("awaitUntil(Date)");
    }

    /** Conditions are not tested under these strategies; most of them have no waiting at all. */
    private static void refuseWithoutWaiting(String method) {
        SchedulingStrategy strategy = JmcRuntime.strategy();
        if (strategy == null
                || strategy instanceof TrustStrategy
                || strategy instanceof MeasureGraphCoverageStrategy
                || strategy instanceof MustStrategy
                || strategy instanceof StateStrategy) {
            throw refused(method + " under this strategy; random, pct and jmt support it");
        }
    }

    private static UnsupportedOperationException refused(String what) {
        JmcRefusal.refuse(NAME + what);
        return new UnsupportedOperationException(NAME + what);
    }
}
