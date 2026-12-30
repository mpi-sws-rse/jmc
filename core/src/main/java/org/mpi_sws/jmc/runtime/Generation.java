package org.mpi_sws.jmc.runtime;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * The generation of the runtime: a JVM-wide counter that moves on at the end of every iteration and
 * at the tear-down of every check, and is never reset.
 *
 * <p>A thread that runs program code for an iteration (a {@code JmcThread}, an executor worker while
 * it runs a task) is a {@link GenerationCarrier}: it carries the generation its work was created in.
 * When an iteration ends while such a thread is still running or parked, the thread is <em>left
 * over</em>: its task id may already belong to a task of the next iteration or check. From then on
 * every runtime entry it makes throws a {@link LeftoverThreadExit} before it changes any runtime state
 * (release entries return without effect instead), so the thread ends without posting events, taking
 * ids or waking tasks of the current iteration. Nothing is logged or counted for it.
 *
 * <p>Limits:
 *
 * <ul>
 *   <li>The thread that calls the model checker is assumed not to be a carrier. If a check were run on
 *       a {@code JmcThread}, that thread would be left over after the check's first iteration.
 *   <li>A leftover thread that is the first to use a class runs the class's static initializer to its end ({@link
 *       #isFinishingAnInitializer}). One that never ends keeps the thread.
 *   <li>A leftover thread runs program code between two runtime entries as before; under the {@code
 *       sync_points_only} instrumentation level plain field accesses are no entries, so it runs
 *       further before it ends. Program state it writes there is not undone.
 *   <li>Program code may catch the exit ({@code catch (Throwable)}, {@code finally}) and go on. A loop
 *       that catches it and calls the runtime again keeps running and uses a processor; such a loop in
 *       an executor task keeps that task from ending, and the executor's shutdown at the next reset
 *       waits for it.
 *   <li>If a leftover thread is the first to initialise a class, the exit leaves the class's
 *       initialiser and the class stays failed for the life of the JVM: later uses of it throw {@link
 *       NoClassDefFoundError}.
 *   <li>A {@link java.util.concurrent.CompletableFuture} stage completed by a leftover thread can hold
 *       the exit; a current thread that reads that stage sees it as the cause of a failure.
 *   <li>A thread that is no carrier can still carry a generation for the work it runs now ({@link #carry}):
 *       the message-passing harness does so for the duration of a process, on whatever thread runs it (a
 *       platform or a virtual thread, or a thread that runs the process directly). A carrier's own generation
 *       comes first: a carrier that runs a process directly is judged by its own work.
 * </ul>
 */
public final class Generation {

    /** The current generation; written only by the thread that runs the model checker. */
    private static volatile long current = 0L;

    /**
     * The generation carried by a thread that is no {@link GenerationCarrier}, while it runs work of an iteration
     * ({@link #carry}); unset otherwise. Read only when the calling thread is no carrier, so that a carrier's
     * check is as before.
     */
    private static final ThreadLocal<Long> CARRIED = new ThreadLocal<>();

    /**
     * Lets the end of an iteration wait for the deliveries of events that are in progress: a
     * delivery holds the read side from its leftover check until the strategy has returned, {@link
     * #awaitDeliveries()} takes the write side once, for at most {@link #deliveryWaitMillis}. A
     * waiting {@link #awaitDeliveries()} keeps new deliveries from starting.
     */
    private static final ReentrantReadWriteLock DELIVERY = new ReentrantReadWriteLock();

    /** The system property that sets {@link #deliveryWaitMillis}, in milliseconds. */
    static final String DELIVERY_WAIT_PROPERTY = "jmc.reset.deliveryWaitMillis";

    /** The default of {@link #deliveryWaitMillis}: 1 s. */
    static final long DEFAULT_DELIVERY_WAIT_MILLIS = 1000;

    /** The largest {@link #deliveryWaitMillis}: 1 h. A larger setting counts as this value. */
    static final long MAX_DELIVERY_WAIT_MILLIS = 3_600_000;

    /**
     * How long the end of an iteration waits for deliveries in progress before it goes on without
     * them. Read from {@link #DELIVERY_WAIT_PROPERTY} when this class is loaded; 0 or less means
     * no wait, more than {@link #MAX_DELIVERY_WAIT_MILLIS} means that value. The iteration reset uses
     * the same limit a second time, for a scheduling step in progress.
     */
    private static volatile long deliveryWaitMillis =
            clampWait(Long.getLong(DELIVERY_WAIT_PROPERTY, DEFAULT_DELIVERY_WAIT_MILLIS));

    /** Brings a wait into the range from 0 to {@link #MAX_DELIVERY_WAIT_MILLIS}. */
    private static long clampWait(long millis) {
        return Math.max(0, Math.min(millis, MAX_DELIVERY_WAIT_MILLIS));
    }

    /** The waits of this run that ran out; see {@link #takeExpiredWaits()}. */
    private static final AtomicLong EXPIRED_WAITS = new AtomicLong();

    private Generation() {}

    /**
     * Uses the leftover check, the exit and the delivery lock once ahead of time, so that these
     * steps need not load or initialise a class when they later run inside a runtime lock. This is
     * a precaution, not a guarantee of the Java platform: which classes a lock uses is up to the
     * JDK, and a test observes on the JDK it runs on that none is loaded or initialised there. It
     * concerns these steps only, not what the strategy or the error handling of a delivery does.
     * (The first check on a thread that carries a generation may still resolve references to
     * these loaded classes; no Java code runs for that.)
     * Called from the static initialisers of {@link TaskManager} and {@link JmcRuntime}, before any
     * of their locks exists.
     */
    static void init() {
        new LeftoverThreadExit();
        isLeftover();
        // The branch for threads that are no carrier, whatever thread runs this.
        CARRIED.get();
        DELIVERY.readLock().lock();
        DELIVERY.readLock().unlock();
        if (DELIVERY.writeLock().tryLock()) {
            DELIVERY.writeLock().unlock();
        }
        for (String name : LOCK_CLASSES) {
            try {
                Class.forName(name);
            } catch (ClassNotFoundException otherJdk) {
                // another JDK names its lock classes differently; nothing to load then
            }
        }
    }

    /**
     * What the read and write sides of the lock load when threads share it or wait for it, by the
     * names OpenJDK 17 and 21 use. Loading them ahead is a precaution for those JDKs, not a
     * guarantee for others.
     */
    private static final String[] LOCK_CLASSES = {
        "java.util.concurrent.locks.LockSupport",
        "java.util.concurrent.locks.ReentrantReadWriteLock$Sync$HoldCounter",
        "java.util.concurrent.locks.ReentrantReadWriteLock$Sync$ThreadLocalHoldCounter",
        "java.util.concurrent.locks.AbstractQueuedSynchronizer$SharedNode",
        "java.util.concurrent.locks.AbstractQueuedSynchronizer$ExclusiveNode"
    };

    /**
     * Moves the generation on. Called as the first statement of the iteration reset and of the
     * tear-down, by the thread that runs the model checker. Does not wait: a delivery that passed
     * its leftover check before the move may still be in the strategy; {@link #awaitDeliveries()}
     * waits for it, for a bounded time.
     */
    static void advance() {
        current = current + 1;
    }

    /**
     * Waits until every delivery that is in progress has returned from the strategy, for at most
     * {@link #deliveryWaitMillis}. Called by the iteration reset and the tear-down after the
     * generation has moved and before the strategy is reset or torn down. If the wait did not run
     * out and the caller is not itself inside a delivery, then together with the leftover check
     * of {@link #beginDelivery()}: no event of a thread that carries an earlier generation is in
     * the strategy, and none reaches it later.
     *
     * <p>The wait is bounded because a delivery may be unable to end before the reset: a strategy
     * may call program code (a {@code hashCode}, a {@code toString}) that enters the runtime and
     * parks, and parked tasks are released only later in the reset. When the wait runs out the
     * method counts it and returns {@code false}; the reset then goes on while that delivery is
     * still in the strategy. An interrupt of the calling thread neither shortens nor extends the
     * wait; the thread's interrupt flag is set when the method returns.
     *
     * <p>If the calling thread is itself inside a delivery (a strategy that ends the iteration
     * from its own callback), the method returns {@code true} at once, since the thread cannot
     * wait for itself; its own delivery, and deliveries of other threads, may then still be in
     * progress. The model checker does not end an iteration this way. A thread that carries no
     * generation at all (neither as a {@link GenerationCarrier} nor through {@link #carry}) is
     * never left over: the wait covers a delivery of it that is in progress, and says nothing
     * about events it posts later.
     *
     * @return {@code false} if the wait ran out; {@code true} if no delivery was in progress
     *     when the method returned, or if the caller is itself inside a delivery
     */
    static boolean awaitDeliveries() {
        if (DELIVERY.getReadHoldCount() > 0) {
            return true;
        }
        boolean interrupted = Thread.interrupted();
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(deliveryWaitMillis);
        try {
            while (true) {
                long left = deadline - System.nanoTime();
                boolean locked;
                if (left <= 0) {
                    // the last attempt cannot be interrupted, so the loop ends here
                    locked = DELIVERY.writeLock().tryLock();
                } else {
                    try {
                        locked = DELIVERY.writeLock().tryLock(left, TimeUnit.NANOSECONDS);
                    } catch (InterruptedException e) {
                        interrupted = true;
                        continue;
                    }
                }
                if (locked) {
                    DELIVERY.writeLock().unlock();
                    return true;
                }
                EXPIRED_WAITS.incrementAndGet();
                return false;
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Returns how many waits for deliveries ran out since the last call, and sets the count to
     * zero. The set-up of a run calls it to start the run at zero, the tear-down to report the
     * count for the run.
     */
    static long takeExpiredWaits() {
        return EXPIRED_WAITS.getAndSet(0);
    }

    /** The current limit of {@link #awaitDeliveries()}, in milliseconds. */
    static long deliveryWaitMillis() {
        return deliveryWaitMillis;
    }

    /**
     * Sets the limit of {@link #awaitDeliveries()}.
     *
     * @param millis the new limit in milliseconds, not negative; more than {@link
     *     #MAX_DELIVERY_WAIT_MILLIS} counts as that value
     */
    static void setDeliveryWaitMillis(long millis) {
        if (millis < 0) {
            throw new IllegalArgumentException("negative wait: " + millis);
        }
        deliveryWaitMillis = clampWait(millis);
    }

    /**
     * Begins the delivery of an event by the calling thread: from the return of this method until
     * {@link #endDelivery()}, {@link #awaitDeliveries()} does not return {@code true} on a thread
     * that is not itself inside a delivery. Every call that returns normally must be followed by
     * one call of {@link #endDelivery()}.
     *
     * @throws LeftoverThreadExit if the calling thread is left over; no delivery has begun then
     */
    static void beginDelivery() {
        DELIVERY.readLock().lock();
        // Also in an initializer that began late: no event of it may come here.
        if (isOfAnEarlierOne()) {
            DELIVERY.readLock().unlock();
            throw new LeftoverThreadExit();
        }
    }

    /** Ends the delivery begun by the calling thread's last {@link #beginDelivery()}. */
    static void endDelivery() {
        DELIVERY.readLock().unlock();
    }

    /**
     * Returns the current generation.
     *
     * @return the current generation
     */
    public static long current() {
        return current;
    }

    /**
     * Tells whether the calling thread is a leftover thread: a carrier, or a thread carrying a generation ({@link
     * #carry}), whose work belongs to an earlier generation.
     *
     * @return {@code true} if the calling thread is left over
     */
    public static boolean isLeftover() {
        return !isFinishingAnInitializer() && isOfAnEarlierOne();
    }

    private static boolean isOfAnEarlierOne() {
        Thread t = Thread.currentThread();
        if (t instanceof GenerationCarrier) {
            long g = ((GenerationCarrier) t).carriedGeneration();
            return g != GenerationCarrier.NONE && g != current;
        }
        Long g = CARRIED.get();
        return g != null && g != current;
    }

    /** How many threads are {@linkplain #isFinishingAnInitializer finishing an initializer}, nested ones counted. */
    private static final AtomicInteger FINISHING = new AtomicInteger();

    /** How many static initializers the calling thread is running that have begun late; unset if none. */
    private static final ThreadLocal<Integer> LATE_INITIALIZERS = new ThreadLocal<>();

    /**
     * Whether the calling thread is in a static initializer that has begun after the end of the thread's task or of its
     * execution. The JVM runs an initializer only once: if JMC ended the thread there, no later execution could use the
     * class. So the thread is not left over until the initializer has ended. It goes on as plain Java, and none of its
     * operations reaches the scheduler or a strategy.
     *
     * @return whether it is
     */
    public static boolean isFinishingAnInitializer() {
        return FINISHING.get() > 0 && LATE_INITIALIZERS.get() != null;
    }

    /**
     * Called when the JVM begins a static initializer in the calling thread.
     *
     * @return whether it begins late; {@link #lateInitializerEnds} must then follow
     */
    static boolean initializerBegins() {
        if (!isKnownThread() || !(isFinishingAnInitializer() || isLeftover() || JmcRuntime.isPastItsEnd())) {
            return false;
        }
        Integer outer = LATE_INITIALIZERS.get();
        LATE_INITIALIZERS.set(outer == null ? 1 : outer + 1);
        FINISHING.incrementAndGet();
        return true;
    }

    /** Called when an initializer has ended that began late. */
    static void lateInitializerEnds() {
        FINISHING.decrementAndGet();
        int left = LATE_INITIALIZERS.get() - 1;
        if (left == 0) {
            LATE_INITIALIZERS.remove();
        } else {
            LATE_INITIALIZERS.set(left);
        }
    }

    /**
     * Whether the calling thread runs a task of an iteration, of the current or an earlier one. The thread
     * of the check is not among them.
     */
    static boolean isKnownThread() {
        return Thread.currentThread() instanceof GenerationCarrier || CARRIED.get() != null;
    }

    /**
     * The generation of the work that the calling thread runs: the one it carries, as a {@link
     * GenerationCarrier} or since a {@link #carry} call, else the current one.
     *
     * @return the generation of the calling thread's work
     */
    static long ofCallingThread() {
        Thread t = Thread.currentThread();
        if (t instanceof GenerationCarrier) {
            long g = ((GenerationCarrier) t).carriedGeneration();
            return g == GenerationCarrier.NONE ? current : g;
        }
        Long g = CARRIED.get();
        return g == null ? current : g;
    }

    /**
     * Makes the calling thread carry a generation until {@link #restore} is called with the returned value: from
     * then on, if it is no {@link GenerationCarrier}, it counts as left over once the generation has moved past
     * {@code g}. Used by JMC's message-passing harness around the run of a process; not meant for programs.
     *
     * @param g the generation of the work the thread runs from now on
     * @return what the thread carried before, to be passed to {@link #restore}: a generation, or {@link
     *     GenerationCarrier#NONE} if it carried none
     */
    public static long carry(long g) {
        Long before = CARRIED.get();
        CARRIED.set(g);
        return before == null ? GenerationCarrier.NONE : before;
    }

    /**
     * Restores what the calling thread carried before a {@link #carry} call.
     *
     * @param before the value that call returned
     */
    public static void restore(long before) {
        if (before == GenerationCarrier.NONE) {
            CARRIED.remove();
        } else {
            CARRIED.set(before);
        }
    }

    /**
     * Throws a new {@link LeftoverThreadExit} if the calling thread is left over; returns otherwise.
     *
     * @throws LeftoverThreadExit if the calling thread is left over
     */
    public static void exitIfLeftover() {
        if (isLeftover()) {
            throw new LeftoverThreadExit();
        }
    }
}
