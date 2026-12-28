package org.mpi_sws.jmc.test.trust;

import java.util.ArrayList;
import java.util.concurrent.locks.ReentrantLock;

/**
 * The programs of {@link ObjectIdentityTest} (instrumented). Two threads access fields of objects
 * that have a {@code hashCode()} of their own. An object runs one program once; the program returns
 * what it has observed after it has joined its threads.
 *
 * <p>The class of each object inherits the {@code hashCode()} from its superclass, because the
 * method {@code jmcHashCode()} that the agent adds to a class calls the one of the superclass.
 */
final class ObjectIdentityProgram {

    /** The field that the threads increment under locks. */
    private int x;

    /** All objects are equal. */
    static class Same {
        int n;

        @Override
        public int hashCode() {
            return 7;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Same;
        }
    }

    static final class SameChild extends Same {}

    /** All locks are equal. */
    static class SameLock extends ReentrantLock {
        @Override
        public int hashCode() {
            return 7;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof SameLock;
        }
    }

    static final class SameLockChild extends SameLock {}

    /** The hash code of a list depends on its elements. */
    static final class CountingList extends ArrayList<Integer> {
        int n;

        void addAndCount() {
            add(1);
            n = n + 1;
        }
    }

    /** The hash code is a field that the threads access. */
    static class Keyed {
        int key;

        @Override
        public int hashCode() {
            return key;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Keyed other && other.key == key;
        }
    }

    static final class KeyedChild extends Keyed {}

    /** The methods throw. */
    static class Refusing {
        int n;

        @Override
        public int hashCode() {
            throw new UnsupportedOperationException("hashCode() called");
        }

        @Override
        public boolean equals(Object o) {
            throw new UnsupportedOperationException("equals() called");
        }
    }

    static final class RefusingChild extends Refusing {}

    /** Runs both bodies in threads and waits for them. */
    private static void both(Runnable a, Runnable b) {
        Thread s = new Thread(a);
        Thread t = new Thread(b);
        s.start();
        t.start();
        try {
            s.join();
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Each thread writes 1 to the field of its own object. Returns the sum of the fields. */
    int writesToEqualObjects() {
        SameChild a = new SameChild();
        SameChild b = new SameChild();
        both(() -> a.n = 1, () -> b.n = 1);
        return a.n + b.n;
    }

    /** Each thread increments {@link #x} under its own lock. Returns the final value. */
    int incrementsUnderEqualLocks() {
        SameLockChild a = new SameLockChild();
        SameLockChild b = new SameLockChild();
        both(() -> incrementUnder(a), () -> incrementUnder(b));
        return x;
    }

    private void incrementUnder(ReentrantLock lock) {
        lock.lock();
        x = x + 1;
        lock.unlock();
    }

    /** Each thread adds to the list and increments its field. Returns the final value. */
    int incrementsInAChangingList() {
        CountingList list = new CountingList();
        both(() -> list.addAndCount(), () -> list.addAndCount());
        return list.n;
    }

    /** One thread writes 1 to the field, the other reads it. Returns the value read. */
    int readOfTheHashedField() {
        KeyedChild o = new KeyedChild();
        int[] seen = new int[1];
        both(() -> o.key = 1, () -> seen[0] = o.key);
        return seen[0];
    }

    /** Each thread increments the field of the object. Returns the final value. */
    int incrementsInARefusingObject() {
        RefusingChild o = new RefusingChild();
        Runnable increment = () -> o.n = o.n + 1;
        both(increment, increment);
        return o.n;
    }
}
