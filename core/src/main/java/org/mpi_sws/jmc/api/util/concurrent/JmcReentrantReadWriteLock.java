package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;

import java.io.IOException;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.ToIntFunction;

/**
 * Replacement of {@link ReentrantReadWriteLock} whose lock operations are visible to the strategy.
 *
 * <p>Every thread has a slot of two locks here, its entry and its stay. A reader locks its entry,
 * then its stay, and unlocks the entry; the stay is locked as long as it reads. A writer locks the
 * gate, which orders the writers, then all entries, then all stays. Two readers therefore have no
 * operation in common and are independent for a strategy, while a reader and a writer always have
 * the reader's slot in common. A writer that waits for a reader to leave has locked all entries, so
 * no other reader comes in before it, as in the JDK.
 *
 * <p>Main and the first {@value #OF_MAIN} threads that main makes have their slots from the start.
 * Another task gets its slot when it first locks for reading, while it holds the gate, so that no
 * writer misses the slot. A task is known by its {@link JmcTaskName}, so it has the same slot in
 * every execution. Its number would not do: a strategy that repeats a part of an execution would
 * meet the locks of another task. A thread that a program's thread factory makes for a pool is not
 * used: JMC's pools make their workers themselves, and the lock goes by the submitted task. The
 * first read locks of such tasks are ordered with each other: a strategy may explore several
 * executions that differ only in this order, but it misses none. The strategy {@code jmt} would
 * take the order as a synchronization of the readers and miss weak outcomes, so there it ends the
 * check with an error.
 *
 * <p>A lock is reentrant, and a writer may lock for reading and then release the write lock. A
 * thread that asks for the write lock while it holds only the read lock would wait for itself
 * forever; this ends the check with an error.
 *
 * <p>The class extends the JDK's class, so only instance creations have to be rewritten; the lock
 * inherited from the superclass is never locked. Attempts without waiting, interruptible locking,
 * conditions, serialization and the queries about other threads are not supported and throw an
 * error. The final queries about the queue cannot be overridden and see an empty queue.
 *
 * <p>A fair lock is treated as a lock that is not fair: every order of the threads is possible.
 */
public class JmcReentrantReadWriteLock extends ReentrantReadWriteLock {

    /** The number of threads made by main whose slots exist from the start. */
    static final int OF_MAIN = 7;

    /** What a check with a subclass of the lock does not cover; other such calls are refused. */
    static final String QUEUE_LIMIT =
            "A subclass of ReentrantReadWriteLock that asks for its queue (hasQueuedThreads,"
                    + " getQueueLength) always sees an empty queue.";

    private static final String UPGRADE =
            "WriteLock.lock by a thread that holds only the read lock; this is a deadlock of the"
                    + " program, the thread waits for itself";

    /** The two locks of one thread. */
    private static final class Slot {
        /** Locked by the thread while it comes in, and by a writer from its request to its end. */
        private final JmcReentrantLock entry = new JmcReentrantLock();

        /** Locked by the thread while it holds the read lock, and by a writer in its section. */
        private final JmcReentrantLock stay = new JmcReentrantLock();
    }

    /** What one thread holds. Only that thread uses it. */
    private static final class Hold {
        /** The execution in which the thread locked. */
        private final long generation = Generation.current();

        /** The thread's slot, or null as long as it has none. */
        private Slot slot;

        private int reads;
        private int writes;

        /** Taken outside a check or in refused code; then it stands for the gate only. */
        private boolean plain;

        /**
         * A lock operation was cut off because the execution ended; the thread's unlocks do
         * nothing.
         */
        private boolean cutOff;
    }

    /** Orders the writers, and protects {@link #slots}. */
    private final transient JmcReentrantLock gate = new JmcReentrantLock();

    /**
     * All slots. Changed and iterated only by the holder of the gate, except for the fixed part.
     */
    private final transient List<Slot> slots = new ArrayList<>();

    /** The slots that are not there from the start. A task looks up only its own. */
    private final transient Map<JmcTaskName, Slot> late = new ConcurrentHashMap<>();

    /** The execution whose tasks have the slots of {@link #late}. */
    private transient long lateOf = Generation.current();

    /** Of the threads that hold the lock or are at one of its operations. */
    private final transient Map<Thread, Hold> holds = new ConcurrentHashMap<>();

    private final transient ReadLock reader;
    private final transient WriteLock writer;

    /** Creates a lock that is not fair. */
    public JmcReentrantReadWriteLock() {
        this(false);
    }

    /**
     * Creates a lock.
     *
     * @param fair the answer of {@link #isFair()}; it has no other effect
     */
    public JmcReentrantReadWriteLock(boolean fair) {
        super(fair);
        if (getClass() != JmcReentrantReadWriteLock.class) {
            CheckLimits.note(QUEUE_LIMIT);
        }
        for (int i = 0; i <= OF_MAIN; i++) {
            slots.add(new Slot());
        }
        reader = new ReadLock(this);
        writer = new WriteLock(this);
    }

    /**
     * The hold of the calling thread. The worker of a pool runs several tasks, so a thread that
     * holds nothing takes the slot of the task that it runs now.
     */
    private Hold hold() {
        Hold hold = current();
        if (hold == null) {
            long now = Generation.current();
            JmcTaskName task = JmcTaskName.ofCaller(); // ends a thread left over from an earlier execution
            dropSlotsOfEarlierExecutions(now);
            hold = new Hold();
            int number = task.numberIfOfMain();
            boolean fixed = number >= 1 && number <= OF_MAIN + 1;
            hold.slot = fixed ? slots.get(number - 1) : late.get(task);
            holds.put(Thread.currentThread(), hold);
        }
        return hold;
    }

    /** The hold of the calling thread, or null; one of an earlier execution does not count. */
    private Hold current() {
        Hold hold = holds.get(Thread.currentThread());
        return hold == null || hold.generation != Generation.current() ? null : hold;
    }

    /**
     * The lock can outlive an execution. A writer locks every slot, so with one of an earlier
     * execution it would make operations that a repeated execution did not have.
     *
     * @param now the execution, asked for before the caller was known not to be left over: if it
     *     ends in between, the caller does not drop the slots of the next one
     */
    private void dropSlotsOfEarlierExecutions(long now) {
        if (lateOf < now) {
            slots.subList(OF_MAIN + 1, slots.size()).clear();
            late.clear();
            lateOf = now;
        }
    }

    /** Drops the hold of the calling thread if it holds nothing. */
    private void forget(Hold hold) {
        if (hold.reads == 0 && hold.writes == 0) {
            holds.remove(Thread.currentThread());
        }
    }

    private int held(ToIntFunction<Hold> count) {
        JmcRuntime.currentTask(); // ends a thread left over from an earlier execution
        Hold hold = current();
        return hold == null ? 0 : count.applyAsInt(hold);
    }

    /**
     * Locks for code outside a check and for refused code. No strategy sees the lock there, and
     * their tasks have no names. The gate is a real lock there; it also keeps two readers apart.
     *
     * @return {@code false} if the calling thread runs in an execution
     */
    private boolean lockPlain(boolean write) {
        Hold hold = current();
        if (hold == null ? !JmcRuntime.isOutside() : !hold.plain) {
            return false;
        }
        if (write && hold != null && hold.writes == 0) {
            throw unsupported(UPGRADE);
        }
        gate.lock();
        if (hold == null) {
            hold = new Hold();
            hold.plain = true;
            holds.put(Thread.currentThread(), hold);
        }
        if (write) {
            hold.writes++;
        } else {
            hold.reads++;
        }
        return true;
    }

    /** Unlocks what {@link #lockPlain} has locked. */
    private boolean unlockPlain(boolean write) {
        Hold hold = current();
        if (hold == null ? !JmcRuntime.isOutside() : !hold.plain) {
            return false;
        }
        if (hold == null) {
            // Refused code may have locked in an earlier execution. Its locks are all one lock, so
            // there this throws only if the thread holds none; between checks, it always throws.
            gate.unlock();
            return true;
        }
        if ((write ? hold.writes : hold.reads) == 0) {
            throw new IllegalMonitorStateException();
        }
        if (write) {
            hold.writes--;
        } else {
            hold.reads--;
        }
        forget(hold);
        gate.unlock();
        return true;
    }

    /** Gives the calling thread a slot. The caller holds the gate. */
    private void addSlot(Hold hold) {
        hold.slot = new Slot();
        slots.add(hold.slot);
        late.put(JmcTaskName.ofCaller(), hold.slot);
    }

    // The two lock methods have no finally blocks: an exception of a strategy ends the task or the
    // execution, and a lock that is released then would let other tasks go on in a state that the
    // program cannot reach.

    private void lockRead() {
        if (lockPlain(false)) {
            return;
        }
        Hold hold = hold();
        if (hold.reads == 0) {
            hold.cutOff = true;
            if (hold.writes > 0) {
                // The writer has locked every slot, but it may not have one itself.
                if (hold.slot == null) {
                    addSlot(hold);
                    hold.slot.entry.lock();
                    hold.slot.stay.lock();
                }
            } else if (hold.slot != null) {
                hold.slot.entry.lock();
                hold.slot.stay.lock();
                hold.slot.entry.unlock();
            } else {
                if (JmcRuntime.strategy() instanceof JmtStrategy) {
                    throw unsupported(
                            "ReadLock.lock under jmt by a thread that is not among the first "
                                    + OF_MAIN
                                    + " that main makes");
                }
                // While the gate is held, no writer can want the new slot.
                gate.lock();
                addSlot(hold);
                hold.slot.stay.lock();
                gate.unlock();
            }
            hold.cutOff = false;
        }
        hold.reads++;
    }

    private void unlockRead() {
        if (unlockPlain(false)) {
            return;
        }
        Hold hold = hold();
        if (hold.cutOff) {
            return;
        }
        if (hold.reads == 0) {
            forget(hold);
            throw new IllegalMonitorStateException(
                    "attempt to unlock read lock, not locked by current thread");
        }
        if (--hold.reads == 0 && hold.writes == 0) {
            forget(hold);
            hold.slot.stay.unlock();
        }
    }

    private void lockWrite() {
        if (lockPlain(true)) {
            return;
        }
        Hold hold = hold();
        if (hold.writes == 0) {
            hold.cutOff = true;
            if (hold.reads > 0) {
                throw unsupported(UPGRADE);
            }
            gate.lock();
            for (Slot slot : slots) {
                slot.entry.lock();
            }
            for (Slot slot : slots) {
                slot.stay.lock();
            }
            hold.cutOff = false;
        }
        hold.writes++;
    }

    private void unlockWrite() {
        if (unlockPlain(true)) {
            return;
        }
        Hold hold = hold();
        if (hold.cutOff) {
            return;
        }
        if (hold.writes == 0) {
            forget(hold);
            throw new IllegalMonitorStateException();
        }
        if (--hold.writes == 0) {
            forget(hold);
            for (Slot slot : slots) {
                if (slot != hold.slot || hold.reads == 0) {
                    slot.stay.unlock();
                }
                slot.entry.unlock();
            }
            gate.unlock();
        }
    }

    /**
     * Ends the check, also if the program catches the exception or a thread other than main asks.
     */
    private static RuntimeException unsupported(String method) {
        String name = "java.util.concurrent.locks.ReentrantReadWriteLock." + method;
        JmcRefusal.refuse(name);
        return new UnsupportedOperationException(name);
    }

    @Override
    public ReentrantReadWriteLock.ReadLock readLock() {
        return reader;
    }

    @Override
    public ReentrantReadWriteLock.WriteLock writeLock() {
        return writer;
    }

    @Override
    public int getReadHoldCount() {
        return held(hold -> hold.reads);
    }

    @Override
    public int getWriteHoldCount() {
        return held(hold -> hold.writes);
    }

    @Override
    public boolean isWriteLockedByCurrentThread() {
        return getWriteHoldCount() > 0;
    }

    @Override
    public int getReadLockCount() {
        throw unsupported("getReadLockCount");
    }

    @Override
    public boolean isWriteLocked() {
        throw unsupported("isWriteLocked");
    }

    @Override
    protected Thread getOwner() {
        throw unsupported("getOwner");
    }

    @Override
    protected Collection<Thread> getQueuedWriterThreads() {
        throw unsupported("getQueuedWriterThreads");
    }

    @Override
    protected Collection<Thread> getQueuedReaderThreads() {
        throw unsupported("getQueuedReaderThreads");
    }

    @Override
    protected Collection<Thread> getQueuedThreads() {
        throw unsupported("getQueuedThreads");
    }

    @Override
    public boolean hasWaiters(Condition condition) {
        throw unsupported("hasWaiters");
    }

    @Override
    public int getWaitQueueLength(Condition condition) {
        throw unsupported("getWaitQueueLength");
    }

    @Override
    protected Collection<Thread> getWaitingThreads(Condition condition) {
        throw unsupported("getWaitingThreads");
    }

    /** Names the lock without its state, which would be an access to it. */
    @Override
    public String toString() {
        return getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(this));
    }

    private void writeObject(ObjectOutputStream out) throws IOException {
        throw unsupported("writeObject");
    }

    /** The read lock. */
    public static class ReadLock extends ReentrantReadWriteLock.ReadLock {

        private final transient JmcReentrantReadWriteLock lock;

        /**
         * Creates the read lock of a lock.
         *
         * @param lock the lock
         */
        protected ReadLock(JmcReentrantReadWriteLock lock) {
            super(lock);
            this.lock = lock;
        }

        @Override
        public void lock() {
            lock.lockRead();
        }

        @Override
        public void unlock() {
            lock.unlockRead();
        }

        @Override
        public void lockInterruptibly() {
            throw unsupported("ReadLock.lockInterruptibly");
        }

        @Override
        public boolean tryLock() {
            throw unsupported("ReadLock.tryLock");
        }

        @Override
        public boolean tryLock(long timeout, TimeUnit unit) {
            throw unsupported("ReadLock.tryLock");
        }

        @Override
        public Condition newCondition() {
            // As in the JDK.
            throw new UnsupportedOperationException();
        }

        @Override
        public String toString() {
            return lock + "[Read lock]";
        }

        private void writeObject(ObjectOutputStream out) throws IOException {
            throw unsupported("writeObject");
        }
    }

    /** The write lock. */
    public static class WriteLock extends ReentrantReadWriteLock.WriteLock {

        private final transient JmcReentrantReadWriteLock lock;

        /**
         * Creates the write lock of a lock.
         *
         * @param lock the lock
         */
        protected WriteLock(JmcReentrantReadWriteLock lock) {
            super(lock);
            this.lock = lock;
        }

        @Override
        public void lock() {
            lock.lockWrite();
        }

        @Override
        public void unlock() {
            lock.unlockWrite();
        }

        @Override
        public boolean isHeldByCurrentThread() {
            return lock.isWriteLockedByCurrentThread();
        }

        @Override
        public int getHoldCount() {
            return lock.getWriteHoldCount();
        }

        @Override
        public void lockInterruptibly() {
            throw unsupported("WriteLock.lockInterruptibly");
        }

        @Override
        public boolean tryLock() {
            throw unsupported("WriteLock.tryLock");
        }

        @Override
        public boolean tryLock(long timeout, TimeUnit unit) {
            throw unsupported("WriteLock.tryLock");
        }

        @Override
        public Condition newCondition() {
            throw unsupported("WriteLock.newCondition");
        }

        @Override
        public String toString() {
            return lock + "[Write lock]";
        }

        private void writeObject(ObjectOutputStream out) throws IOException {
            throw unsupported("writeObject");
        }
    }
}
