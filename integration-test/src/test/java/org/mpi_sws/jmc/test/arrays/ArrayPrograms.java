package org.mpi_sws.jmc.test.arrays;

import java.util.concurrent.atomic.AtomicStampedReference;
import java.util.function.Consumer;

/** Two threads that use the elements of an array. */
class ArrayPrograms {

    private ArrayPrograms() {}

    /** Tells the values that main reads while another thread writes the element. */
    static void readWhileWritten(String type, Consumer<Object> seen) {
        switch (type) {
            case "int" -> {
                int[] array = {0};
                Thread writer = new Thread(() -> array[0] = 1);
                writer.start();
                seen.accept(array[0]);
                join(writer);
            }
            case "boolean" -> {
                boolean[] array = {false};
                Thread writer = new Thread(() -> array[0] = true);
                writer.start();
                seen.accept(array[0]);
                join(writer);
            }
            case "byte" -> {
                byte[] array = {0};
                Thread writer = new Thread(() -> array[0] = 1);
                writer.start();
                seen.accept(array[0]);
                join(writer);
            }
            case "double" -> {
                double[] array = {0};
                Thread writer = new Thread(() -> array[0] = 1);
                writer.start();
                seen.accept(array[0]);
                join(writer);
            }
            default -> {
                String[] array = {"a"};
                Thread writer = new Thread(() -> array[0] = "b");
                writer.start();
                seen.accept(array[0]);
                join(writer);
            }
        }
    }

    /** Two threads use two elements: their order makes no difference. */
    static void twoElements() {
        int[] array = new int[2];
        Thread other = new Thread(() -> array[0]++);
        other.start();
        array[1]++;
        join(other);
        if (array[0] + array[1] != 2) {
            throw new AssertionError("lost");
        }
    }

    static class Cell {
        int value;
    }

    /** Uses no array. */
    static void aField() {
        Cell cell = new Cell();
        Thread writer = new Thread(() -> cell.value = 1);
        writer.start();
        int seen = cell.value;
        join(writer);
    }

    /** What the instructions throw, and the values that they cut off, are those of Java. */
    static void asInJava() {
        Object[] strings = new String[1];
        expect(ArrayStoreException.class, () -> strings[0] = 1);
        int[] ints = new int[1];
        expect(ArrayIndexOutOfBoundsException.class, () -> ints[1] = 1);
        expect(ArrayIndexOutOfBoundsException.class, () -> ints[0] = ints[-1]);
        int[] none = null;
        expect(NullPointerException.class, () -> none[0] = 1);
        byte[] bytes = {(byte) 200};
        char[] chars = {(char) 65601};
        if (bytes[0] != -56 || chars[0] != 'A') {
            throw new AssertionError("values");
        }
    }

    private static void expect(Class<? extends RuntimeException> type, Runnable access) {
        try {
            access.run();
        } catch (RuntimeException e) {
            if (e.getClass() == type) {
                return;
            }
            throw e;
        }
        throw new AssertionError("no " + type);
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A thread gets reference and stamp while main sets both and then reads the array for the stamp. */
    static void stampStoredLate(java.util.function.Consumer<String> seen) {
        AtomicStampedReference<String> ref = new AtomicStampedReference<>(null, 0);
        int[] holder = {-1};
        Thread other = new Thread(() -> ref.get(holder));
        other.start();
        ref.set(null, 1);
        int read = holder[0];
        try {
            other.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        seen.accept(read + " " + holder[0]);
    }
}
