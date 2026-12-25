package org.mpi_sws.jmc.test.locks;

import java.util.concurrent.locks.ReentrantLock;

/** Programs with a lock whose class computes its hash code and equality from a shared field. */
public final class OwnHashCodeLockProgram {

    /** The lock: {@code hashCode()} and {@code equals()} read a field that is not final. */
    static final class ValueLock extends ReentrantLock {
        private int value = 7;

        @Override
        public int hashCode() {
            return value;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof ValueLock other && other.value == value;
        }
    }

    private final ValueLock lock = new ValueLock();
    private final ValueLock equalLock = new ValueLock();
    private int count;

    private void increment() {
        lock.lock();
        try {
            count++;
        } finally {
            lock.unlock();
        }
    }

    private void expect(int expected) {
        if (count != expected) {
            throw new AssertionError("count " + count);
        }
    }

    /** The main thread alone takes the lock. */
    public void oneThread() {
        increment();
        expect(1);
    }

    /** Two threads take the lock. */
    public void twoThreads() throws InterruptedException {
        Thread s = new Thread(this::increment);
        Thread t = new Thread(this::increment);
        s.start();
        t.start();
        s.join();
        t.join();
        expect(2);
    }

    /** One thread takes a second lock, equal to the one it holds. */
    public void equalLocksNested() {
        equalLock.lock();
        try {
            increment();
        } finally {
            equalLock.unlock();
        }
        expect(1);
    }
}
