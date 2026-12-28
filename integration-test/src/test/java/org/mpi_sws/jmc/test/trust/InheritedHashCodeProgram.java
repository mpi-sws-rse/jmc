package org.mpi_sws.jmc.test.trust;

import java.util.function.IntConsumer;

/** Objects whose class inherits a {@code hashCode()} of the program. */
final class InheritedHashCodeProgram {

    static class Key {
        int key;

        @Override
        public int hashCode() {
            return key;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key that && that.key == key;
        }
    }

    static class Entry extends Key {
        int data;
    }

    static class FixedKey {
        private final int key;

        FixedKey(int key) {
            this.key = key;
        }

        @Override
        public int hashCode() {
            return key;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof FixedKey that && that.key == key;
        }
    }

    static class FixedEntry extends FixedKey {
        int data;

        FixedEntry() {
            super(1);
        }
    }

    private InheritedHashCodeProgram() {}

    /** One thread writes the field of an object, another one reads it. */
    static void oneObject(IntConsumer end) {
        Entry entry = new Entry();
        // Some estimators cannot read a field that nobody has written.
        entry.data = 0;
        run(() -> entry.data = 1, () -> end.accept(entry.data));
    }

    /** One thread writes the field of an object, another one reads that of an equal object. */
    static void twoEqualObjects(IntConsumer end) {
        FixedEntry written = new FixedEntry();
        FixedEntry read = new FixedEntry();
        run(() -> written.data = 1, () -> end.accept(read.data));
    }

    private static void run(Runnable writer, Runnable reader) {
        Thread first = new Thread(writer);
        Thread second = new Thread(reader);
        first.start();
        second.start();
        try {
            first.join();
            second.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
