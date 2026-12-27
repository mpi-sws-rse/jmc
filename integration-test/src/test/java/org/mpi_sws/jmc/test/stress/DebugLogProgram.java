package org.mpi_sws.jmc.test.stress;

/** The programs of {@link DebugLogTest}: objects whose methods are part of the program. */
final class DebugLogProgram {

    /** The hash code and the text are made of a field that the threads access. */
    static class Keyed {
        int key;

        @Override
        public int hashCode() {
            return key;
        }

        @Override
        public String toString() {
            return "key " + key;
        }
    }

    static final class KeyedChild extends Keyed {}

    /** The methods throw. */
    static class Refusing {
        int key;
        Object self;

        @Override
        public int hashCode() {
            throw new UnsupportedOperationException("hashCode() called");
        }

        @Override
        public String toString() {
            throw new UnsupportedOperationException("toString() called");
        }
    }

    static final class RefusingChild extends Refusing {}

    private DebugLogProgram() {}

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

    static int keyed() {
        Keyed o = new Keyed();
        int[] seen = new int[1];
        both(() -> o.key = 1, () -> seen[0] = o.key);
        return seen[0];
    }

    static int keyedChild() {
        KeyedChild o = new KeyedChild();
        int[] seen = new int[1];
        both(() -> o.key = 1, () -> seen[0] = o.key);
        return seen[0];
    }

    /** The object is the owner of a field, the value written, and a monitor. */
    static int refusing() {
        RefusingChild o = new RefusingChild();
        int[] seen = new int[1];
        both(
                () -> {
                    synchronized (o) {
                        o.self = o;
                        o.key = 1;
                    }
                },
                () -> {
                    synchronized (o) {
                        seen[0] = o.key;
                    }
                });
        return seen[0];
    }
}
