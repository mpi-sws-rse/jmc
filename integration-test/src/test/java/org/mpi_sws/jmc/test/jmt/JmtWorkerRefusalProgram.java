package org.mpi_sws.jmc.test.jmt;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/** The programs of {@link JmtWorkerRefusalTest}. */
public class JmtWorkerRefusalProgram {
    /** The field that the threads of the first programs write. */
    int v;

    /**
     * Every execution fails. The attempt with a time is refused, as JMC does not model it. After
     * the one without, the thread writes {@code v}, and main fails if it reads the write.
     */
    public void lockAttemptThenWrite(boolean timed) {
        ReentrantLock lock = new ReentrantLock();
        JmtLitmus.run(
                () -> {
                    boolean locked;
                    try {
                        locked = timed ? lock.tryLock(1, TimeUnit.SECONDS) : lock.tryLock();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    if (locked) {
                        lock.unlock();
                    }
                    v = 1;
                });
        if (v == 1) {
            throw new AssertionError("the thread wrote after its lock attempt");
        }
    }

    /** The thread fails an assertion in every execution; main joins it and ends. */
    public void threadFails() {
        JmtLitmus.run(
                () -> {
                    v = 1;
                    throw new AssertionError("assertion of the thread");
                });
    }

    /** An error that is no failed assertion. */
    static final class CustomError extends Error {}

    /**
     * The thread locks a lock and ends without releasing it: by a refused operation if {@code
     * error} is {@code null}, else by {@code error}. Main joins it and then waits for the lock
     * without end.
     */
    public void threadFailsAndMainBlocks(Error error) {
        ReentrantLock lock = new ReentrantLock();
        JmtLitmus.run(() -> locksAndFails(lock, error));
        lock.lock();
    }

    /** As {@link #threadFailsAndMainBlocks}, but main throws an assertion error when stopped. */
    public void threadFailsAndStoppedMainFails(Error error) {
        ReentrantLock lock = new ReentrantLock();
        JmtLitmus.run(() -> locksAndFails(lock, error));
        locksOrFails(lock);
    }

    /** Takes the lock; throws an assertion error if stopped there. */
    private static void locksOrFails(ReentrantLock lock) {
        boolean locked = false;
        try {
            lock.lock();
            locked = true;
        } finally {
            if (!locked) {
                throw new AssertionError("of stopped main");
            }
        }
    }

    /** Takes the lock and throws {@code error}, or is refused an operation if that is null. */
    private static void locksAndFails(ReentrantLock lock, Error error) {
        lock.lock();
        if (error != null) {
            throw error;
        }
        try {
            new ReentrantLock().tryLock(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The thread asks whether a lock is locked, an event that the strategy does not answer, and
     * ends by that. The strategy ends the run then, so main is stopped where it joins the thread.
     *
     * @param stopped run by main when it is stopped at the join
     * @param mainFails whether main throws an assertion error after that
     */
    public void threadAsksWhetherLockedAndMainIsStopped(Runnable stopped, boolean mainFails) {
        ReentrantLock lock = new ReentrantLock();
        boolean joined = false;
        try {
            JmtLitmus.run(
                    () -> {
                        if (lock.isLocked()) {
                            v = 1;
                        }
                    });
            joined = true;
        } finally {
            if (!joined) {
                stopped.run();
                if (mainFails) {
                    throw new AssertionError("of stopped main");
                }
            }
        }
    }

    /** The thread throws {@code ofThread}; main joins it and throws {@code ofMain}. */
    public void threadThenMainFail(Error ofThread, AssertionError ofMain) {
        JmtLitmus.run(
                () -> {
                    throw ofThread;
                });
        throw ofMain;
    }

    /** Written by the second thread of {@link #failureNeedsAnImpossibleRead}. */
    int x;
    /** Written by its first thread. */
    int y;

    /**
     * No execution fails. The write of {@link #x} exists only if the first thread has read 0 from
     * {@link #x}, so the first thread cannot read that write.
     *
     * @param failing run by the first thread if it has read the write all the same
     */
    public void failureNeedsAnImpossibleRead(Runnable failing) {
        JmtLitmus.run(
                () -> {
                    if (x == 0) {
                        y = 1;
                    } else {
                        failing.run();
                    }
                },
                () -> {
                    if (y == 1) {
                        x = 1;
                    }
                });
    }

    /** The thread writes {@link #v} and throws {@code error}; main joins it and ends. */
    public void threadThrows(Error error) {
        JmtLitmus.run(
                () -> {
                    v = 1;
                    throw error;
                });
    }

    /** The thread writes {@link #v} and ends; main joins it and ends. */
    public void threadEnds() {
        JmtLitmus.run(() -> v = 1);
    }

    /**
     * Two threads lock the same lock, and the one that has it ends without releasing it. The other
     * one waits until it is stopped, and then starts a thread that attempts a free lock.
     *
     * @param stopped run by the stopped thread before it starts the other one
     */
    public void stoppedThreadStartsAThread(Runnable stopped) {
        ReentrantLock lock = new ReentrantLock();
        ReentrantLock free = new ReentrantLock();
        Runnable body =
                () -> {
                    boolean locked = false;
                    try {
                        lock.lock();
                        locked = true;
                    } finally {
                        if (!locked) {
                            stopped.run();
                            new Thread(() -> free.tryLock()).start();
                        }
                    }
                };
        JmtLitmus.run(body, body);
    }
}
