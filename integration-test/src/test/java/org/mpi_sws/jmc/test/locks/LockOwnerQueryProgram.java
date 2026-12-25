package org.mpi_sws.jmc.test.locks;

import java.util.concurrent.locks.ReentrantLock;

/** Programs that ask whether the current thread holds a lock. */
public final class LockOwnerQueryProgram {

    private final ReentrantLock lock = new ReentrantLock();
    private final ReentrantLock otherLock = new ReentrantLock();

    private static void expect(boolean expected, boolean actual, String when) {
        if (expected != actual) {
            throw new AssertionError("isHeldByCurrentThread() is " + actual + " " + when);
        }
    }

    /** One thread asks before, while and after it holds the lock. */
    public void oneThread() {
        expect(false, lock.isHeldByCurrentThread(), "before lock()");
        lock.lock();
        try {
            expect(true, lock.isHeldByCurrentThread(), "after lock()");
            expect(false, otherLock.isHeldByCurrentThread(), "for a lock nobody holds");
        } finally {
            lock.unlock();
        }
        expect(false, lock.isHeldByCurrentThread(), "after unlock()");
    }

    /** One thread holds two locks and asks for both. */
    public void twoLocks() {
        lock.lock();
        otherLock.lock();
        expect(true, lock.isHeldByCurrentThread(), "for the first of two locks");
        expect(true, otherLock.isHeldByCurrentThread(), "for the second of two locks");
        otherLock.unlock();
        expect(true, lock.isHeldByCurrentThread(), "after unlock() of the second lock");
        expect(false, otherLock.isHeldByCurrentThread(), "for the second lock after its unlock()");
        lock.unlock();
    }

    /** One thread takes the lock by {@code tryLock()} and asks. */
    public void afterTryLock() {
        if (!lock.tryLock()) {
            throw new AssertionError("tryLock() of a free lock failed");
        }
        expect(true, lock.isHeldByCurrentThread(), "after tryLock()");
        lock.unlock();
    }

    /** A thread asks while the main thread holds the lock. */
    public void heldByAnotherThread() throws InterruptedException {
        boolean[] answer = {true};
        Thread t = new Thread(() -> answer[0] = lock.isHeldByCurrentThread());
        lock.lock();
        try {
            t.start();
            t.join();
            expect(true, lock.isHeldByCurrentThread(), "in the thread that holds the lock");
        } finally {
            lock.unlock();
        }
        expect(false, answer[0], "in a thread that does not hold the lock");
    }

    /** Two threads take the lock and ask, in every order the scheduler picks. */
    public void twoThreadsLockAndAsk() throws InterruptedException {
        boolean[] ok = {false, false};
        Thread s = new Thread(() -> ok[0] = lockAndAsk());
        Thread t = new Thread(() -> ok[1] = lockAndAsk());
        s.start();
        t.start();
        s.join();
        t.join();
        expect(true, ok[0] && ok[1], "in one of two threads that took the lock");
    }

    private boolean lockAndAsk() {
        boolean before = lock.isHeldByCurrentThread();
        lock.lock();
        boolean held;
        try {
            held = lock.isHeldByCurrentThread();
        } finally {
            lock.unlock();
        }
        return !before && held && !lock.isHeldByCurrentThread();
    }
}
