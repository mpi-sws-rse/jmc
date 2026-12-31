package org.mpi_sws.jmc.runtime;

import java.lang.reflect.Array;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.function.IntFunction;
import java.util.function.IntToDoubleFunction;
import java.util.function.IntToLongFunction;
import java.util.function.IntUnaryOperator;

/**
 * Methods of the JDK that read or write the elements of an array that the program gives them.
 *
 * <p>The code of the JDK is not instrumented, so what it does with the elements is no event. The agent
 * replaces the calls of these methods in instrumented code by calls of the methods of the same name here.
 * They report a read of every element that the JDK's method reads, let that method work on a copy that no
 * other thread sees, and then report a write of every element that it writes; {@link #arraycopy} reads and
 * writes one element after the other. If
 * accesses to array elements are no events in the check (see {@link JmcArrays}), they only call it.
 *
 * <p>Java does not say in which order these methods use the elements. A check explores the one order from
 * the first element to the last. A method that throws an exception after it has written some elements has
 * written none here, except {@link #arraycopy}, {@link #setAll} and the methods of a class that is marked
 * {@link ReportsArrayWrites}.
 *
 * <p>Not covered: every other method of a library that gets an array of the program, and references to
 * methods. A check whose strategy needs the accesses then says that it is incomplete, and names the
 * method. An array that the program makes in the call itself, as for a method with a variable number of
 * arguments, does not count. An array that a library returns and still uses is not noticed.
 */
public final class JmcArrayMethods {

    private JmcArrayMethods() {}

    /** A copy without events, or the array itself if the accesses are no events. */
    private static <A> A copy(A array) {
        return array == null || JmcArrays.isPlain() ? array : cloned(array);
    }

    @SuppressWarnings("unchecked")
    private static <A> A cloned(A array) {
        Object copy;
        if (array instanceof Object[] a) {
            copy = a.clone();
        } else if (array instanceof int[] a) {
            copy = a.clone();
        } else if (array instanceof long[] a) {
            copy = a.clone();
        } else if (array instanceof float[] a) {
            copy = a.clone();
        } else if (array instanceof double[] a) {
            copy = a.clone();
        } else if (array instanceof char[] a) {
            copy = a.clone();
        } else if (array instanceof short[] a) {
            copy = a.clone();
        } else if (array instanceof byte[] a) {
            copy = a.clone();
        } else {
            copy = ((boolean[]) array).clone();
        }
        return (A) copy;
    }

    /** Reports a read of the elements from {@code from} to before {@code to}, as far as there are such. */
    private static <A> A read(A array, int from, int to) {
        A copy = copy(array);
        if (copy != array) {
            int end = Math.min(to, Array.getLength(array));
            for (int i = Math.max(0, from); i < end; i++) {
                load(array, i, copy);
            }
        } else {
            SharedArrays.access(array, Math.max(0, from), to, false);
        }
        return copy;
    }

    /**
     * Reports a read of all elements. The agent also calls it for the last argument of a constructor.
     *
     * @param array the array, or {@code null}
     * @return an array with the values that were read
     */
    public static Object readAll(Object array) {
        return read(array, 0, Integer.MAX_VALUE);
    }

    private static void load(Object array, int i, Object copy) {
        if (array instanceof Object[] a) {
            ((Object[]) copy)[i] = JmcArrays.loadRef(a, i);
        } else if (array instanceof int[] a) {
            ((int[]) copy)[i] = JmcArrays.loadInt(a, i);
        } else if (array instanceof long[] a) {
            ((long[]) copy)[i] = JmcArrays.loadLong(a, i);
        } else if (array instanceof float[] a) {
            ((float[]) copy)[i] = JmcArrays.loadFloat(a, i);
        } else if (array instanceof double[] a) {
            ((double[]) copy)[i] = JmcArrays.loadDouble(a, i);
        } else if (array instanceof char[] a) {
            ((char[]) copy)[i] = JmcArrays.loadChar(a, i);
        } else if (array instanceof short[] a) {
            ((short[]) copy)[i] = JmcArrays.loadShort(a, i);
        } else if (array instanceof byte[] a) {
            ((byte[]) copy)[i] = (byte) JmcArrays.loadByte(a, i);
        } else {
            ((boolean[]) copy)[i] = JmcArrays.loadByte(array, i) != 0;
        }
    }

    /** Reports a write of the elements from {@code from} to before {@code to}, with the values of the copy. */
    private static void write(Object array, Object copy, int from, int to) {
        if (copy == array) {
            SharedArrays.access(array, from, to, true);
            return;
        }
        for (int i = from; i < to; i++) {
            if (array instanceof Object[] a) {
                JmcArrays.storeRef(a, i, ((Object[]) copy)[i]);
            } else if (array instanceof int[] a) {
                JmcArrays.storeInt(a, i, ((int[]) copy)[i]);
            } else if (array instanceof long[] a) {
                JmcArrays.storeLong(a, i, ((long[]) copy)[i]);
            } else if (array instanceof float[] a) {
                JmcArrays.storeFloat(a, i, ((float[]) copy)[i]);
            } else if (array instanceof double[] a) {
                JmcArrays.storeDouble(a, i, ((double[]) copy)[i]);
            } else if (array instanceof char[] a) {
                JmcArrays.storeChar(a, i, ((char[]) copy)[i]);
            } else if (array instanceof short[] a) {
                JmcArrays.storeShort(a, i, ((short[]) copy)[i]);
            } else if (array instanceof byte[] a) {
                JmcArrays.storeByte(a, i, ((byte[]) copy)[i]);
            } else {
                JmcArrays.storeByte(array, i, ((boolean[]) copy)[i] ? 1 : 0);
            }
        }
    }

    /** Replaces {@code clone()} of an array. */
    public static Object clone(Object array) {
        Object copy = readAll(array);
        return copy == array ? cloned(array) : copy;
    }

    /**
     * Replaces {@code System.arraycopy}. Each element is read and then written, from the first to the last;
     * from the last to the first if the array is copied onto itself further up.
     */
    public static void arraycopy(Object source, int from, Object target, int to, int length) {
        boolean plain = JmcArrays.isPlain();
        if (plain || !fits(source, from, target, to, length)) {
            if (plain && fits(source, from, target, to, length)) {
                SharedArrays.access(source, from, from + length, false);
                SharedArrays.access(target, to, to + length, true);
            }
            // throws what the call has to throw, if the arguments do not fit
            System.arraycopy(source, from, target, to, length);
            return;
        }
        boolean down = source == target && from < to;
        for (int k = 0; k < length; k++) {
            int i = down ? length - 1 - k : k;
            copyElement(source, from + i, target, to + i);
        }
    }

    private static boolean fits(Object source, int from, Object target, int to, int length) {
        return source != null
                && target != null
                && source.getClass().isArray()
                && (source instanceof Object[]
                        ? target instanceof Object[]
                        : source.getClass() == target.getClass())
                && from >= 0
                && to >= 0
                && length >= 0
                && from <= Array.getLength(source) - length
                && to <= Array.getLength(target) - length;
    }

    private static void copyElement(Object source, int i, Object target, int j) {
        if (source instanceof Object[] a) {
            JmcArrays.storeRef((Object[]) target, j, JmcArrays.loadRef(a, i));
        } else if (source instanceof int[] a) {
            JmcArrays.storeInt((int[]) target, j, JmcArrays.loadInt(a, i));
        } else if (source instanceof long[] a) {
            JmcArrays.storeLong((long[]) target, j, JmcArrays.loadLong(a, i));
        } else if (source instanceof float[] a) {
            JmcArrays.storeFloat((float[]) target, j, JmcArrays.loadFloat(a, i));
        } else if (source instanceof double[] a) {
            JmcArrays.storeDouble((double[]) target, j, JmcArrays.loadDouble(a, i));
        } else if (source instanceof char[] a) {
            JmcArrays.storeChar((char[]) target, j, JmcArrays.loadChar(a, i));
        } else if (source instanceof short[] a) {
            JmcArrays.storeShort((short[]) target, j, JmcArrays.loadShort(a, i));
        } else {
            JmcArrays.storeByte(target, j, JmcArrays.loadByte(source, i));
        }
    }

    /**
     * Reports a write of the elements that sorting has changed. Java can also write an element again that
     * stays the same; a write of another thread that is lost by this is not shown.
     */
    private static void writeChanged(Object array, Object before, Object sorted, int from, int to) {
        if (sorted == array) {
            SharedArrays.access(array, from, to, true);
            return;
        }
        for (int i = from; i < to; i++) {
            if (!same(before, sorted, i)) {
                write(array, sorted, i, i + 1);
            }
        }
    }

    private static boolean same(Object first, Object second, int i) {
        // equals of the boxed numbers tells 0.0 from -0.0
        return first instanceof Object[] a
                ? a[i] == ((Object[]) second)[i]
                : Array.get(first, i).equals(Array.get(second, i));
    }

    /** A copy of the values that were read, or the array itself if the accesses are no events. */
    private static <A> A keep(A array, A read) {
        return read == array ? read : cloned(read);
    }

    /** Whether the elements of two arrays are to be compared; else the answer needs none of them. */
    private static boolean compares(Object first, Object second) {
        if (first == second
                || first == null
                || second == null
                || Array.getLength(first) != Array.getLength(second)) {
            return false;
        }
        if (JmcArrays.isPlain()) {
            SharedArrays.access(first, 0, Integer.MAX_VALUE, false);
            SharedArrays.access(second, 0, Integer.MAX_VALUE, false);
            return false;
        }
        return true;
    }

    /** Reads two arrays of one length in turns: both first elements, then both second ones. */
    private static void readBoth(Object first, Object copy1, Object second, Object copy2) {
        for (int i = 0; i < Array.getLength(first); i++) {
            load(first, i, copy1);
            load(second, i, copy2);
        }
    }

    /** Replaces {@code Collection.toArray(T[])}. */
    public static Object[] toArray(Collection<?> collection, Object[] array) {
        if (array == null || JmcArrays.isPlain() || collection instanceof ReportsArrayWrites) {
            Object[] result = collection.toArray(array);
            if (result == array && !(collection instanceof ReportsArrayWrites)) {
                // how many elements were written is not known, so all of them count
                SharedArrays.access(array, 0, Integer.MAX_VALUE, true);
            }
            return result;
        }
        Object[] elements = collection.toArray(Arrays.copyOf(array, 0));
        if (elements.length > array.length) {
            return elements;
        }
        write(array, elements, 0, elements.length);
        if (elements.length < array.length) {
            JmcArrays.storeRef(array, elements.length, null);
        }
        return array;
    }

    /** Replaces {@code getChars} of {@code String}, {@code StringBuilder} and {@code StringBuffer}. */
    public static void getChars(CharSequence text, int from, int end, char[] target, int to) {
        char[] copy = copy(target);
        if (text instanceof String string) {
            string.getChars(from, end, copy, to);
        } else if (text instanceof StringBuilder builder) {
            builder.getChars(from, end, copy, to);
        } else {
            ((StringBuffer) text).getChars(from, end, copy, to);
        }
        write(target, copy, to, to + end - from);
    }

    /** Replaces {@code String.valueOf(char[])} and {@code String.copyValueOf(char[])}. */
    public static String valueOf(char[] array) {
        return String.valueOf(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(int[] array, int value) {
        int[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(int[] array, int from, int to, int value) {
        int[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(int[] array) {
        int[] copy = read(array, 0, Integer.MAX_VALUE);
        int[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(int[] array, int from, int to) {
        int[] copy = read(array, from, to);
        int[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int[] copyOf(int[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int[] copyOfRange(int[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(int[] first, int[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        int[] copy1 = copy(first);
        int[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(int[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(int[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(long[] array, long value) {
        long[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(long[] array, int from, int to, long value) {
        long[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(long[] array) {
        long[] copy = read(array, 0, Integer.MAX_VALUE);
        long[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(long[] array, int from, int to) {
        long[] copy = read(array, from, to);
        long[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static long[] copyOf(long[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static long[] copyOfRange(long[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(long[] first, long[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        long[] copy1 = copy(first);
        long[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(long[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(long[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(float[] array, float value) {
        float[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(float[] array, int from, int to, float value) {
        float[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(float[] array) {
        float[] copy = read(array, 0, Integer.MAX_VALUE);
        float[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(float[] array, int from, int to) {
        float[] copy = read(array, from, to);
        float[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static float[] copyOf(float[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static float[] copyOfRange(float[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(float[] first, float[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        float[] copy1 = copy(first);
        float[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(float[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(float[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(double[] array, double value) {
        double[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(double[] array, int from, int to, double value) {
        double[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(double[] array) {
        double[] copy = read(array, 0, Integer.MAX_VALUE);
        double[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(double[] array, int from, int to) {
        double[] copy = read(array, from, to);
        double[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static double[] copyOf(double[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static double[] copyOfRange(double[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(double[] first, double[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        double[] copy1 = copy(first);
        double[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(double[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(double[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(char[] array, char value) {
        char[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(char[] array, int from, int to, char value) {
        char[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(char[] array) {
        char[] copy = read(array, 0, Integer.MAX_VALUE);
        char[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(char[] array, int from, int to) {
        char[] copy = read(array, from, to);
        char[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static char[] copyOf(char[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static char[] copyOfRange(char[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(char[] first, char[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        char[] copy1 = copy(first);
        char[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(char[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(char[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(short[] array, short value) {
        short[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(short[] array, int from, int to, short value) {
        short[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(short[] array) {
        short[] copy = read(array, 0, Integer.MAX_VALUE);
        short[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(short[] array, int from, int to) {
        short[] copy = read(array, from, to);
        short[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static short[] copyOf(short[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static short[] copyOfRange(short[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(short[] first, short[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        short[] copy1 = copy(first);
        short[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(short[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(short[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(byte[] array, byte value) {
        byte[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(byte[] array, int from, int to, byte value) {
        byte[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(byte[] array) {
        byte[] copy = read(array, 0, Integer.MAX_VALUE);
        byte[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(byte[] array, int from, int to) {
        byte[] copy = read(array, from, to);
        byte[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static byte[] copyOf(byte[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static byte[] copyOfRange(byte[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(byte[] first, byte[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        byte[] copy1 = copy(first);
        byte[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(byte[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(byte[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(boolean[] array, boolean value) {
        boolean[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(boolean[] array, int from, int to, boolean value) {
        boolean[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean[] copyOf(boolean[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean[] copyOfRange(boolean[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(boolean[] first, boolean[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        boolean[] copy1 = copy(first);
        boolean[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(boolean[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(boolean[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(Object[] array, Object value) {
        Object[] copy = copy(array);
        Arrays.fill(copy, value);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void fill(Object[] array, int from, int to, Object value) {
        Object[] copy = copy(array);
        Arrays.fill(copy, from, to, value);
        write(array, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(Object[] array) {
        Object[] copy = read(array, 0, Integer.MAX_VALUE);
        Object[] before = keep(array, copy);
        Arrays.sort(copy);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(Object[] array, int from, int to) {
        Object[] copy = read(array, from, to);
        Object[] before = keep(array, copy);
        Arrays.sort(copy, from, to);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static Object[] copyOf(Object[] array, int length) {
        return Arrays.copyOf(read(array, 0, length), length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static Object[] copyOfRange(Object[] array, int from, int to) {
        return Arrays.copyOfRange(read(array, from, to), from, to);
    }

    /** Replaces the method of {@code Arrays}. */
    public static boolean equals(Object[] first, Object[] second) {
        if (!compares(first, second)) {
            return Arrays.equals(first, second);
        }
        Object[] copy1 = copy(first);
        Object[] copy2 = copy(second);
        readBoth(first, copy1, second, copy2);
        return Arrays.equals(copy1, copy2);
    }

    /** Replaces the method of {@code Arrays}. */
    public static int hashCode(Object[] array) {
        return Arrays.hashCode(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static String toString(Object[] array) {
        return Arrays.toString(read(array, 0, Integer.MAX_VALUE));
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(Object[] array, Comparator<Object> order) {
        Object[] copy = read(array, 0, Integer.MAX_VALUE);
        Object[] before = keep(array, copy);
        Arrays.sort(copy, order);
        writeChanged(array, before, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(Object[] array, int from, int to, Comparator<Object> order) {
        Object[] copy = read(array, from, to);
        Object[] before = keep(array, copy);
        Arrays.sort(copy, from, to, order);
        writeChanged(array, before, copy, from, to);
    }

    /** Replaces the method of {@code Arrays}: a store after each call of the function, as in Java. */
    public static void setAll(int[] array, IntUnaryOperator value) {
        Objects.requireNonNull(value);
        for (int i = 0; i < array.length; i++) {
            JmcArrays.storeInt(array, i, value.applyAsInt(i));
        }
    }

    /** Replaces the method of {@code Arrays}: a store after each call of the function, as in Java. */
    public static void setAll(long[] array, IntToLongFunction value) {
        Objects.requireNonNull(value);
        for (int i = 0; i < array.length; i++) {
            JmcArrays.storeLong(array, i, value.applyAsLong(i));
        }
    }

    /** Replaces the method of {@code Arrays}: a store after each call of the function, as in Java. */
    public static void setAll(double[] array, IntToDoubleFunction value) {
        Objects.requireNonNull(value);
        for (int i = 0; i < array.length; i++) {
            JmcArrays.storeDouble(array, i, value.applyAsDouble(i));
        }
    }

    /** Replaces the method of {@code Arrays}: a store after each call of the function, as in Java. */
    public static void setAll(Object[] array, IntFunction<?> value) {
        Objects.requireNonNull(value);
        for (int i = 0; i < array.length; i++) {
            JmcArrays.storeRef(array, i, value.apply(i));
        }
    }

    /** Replaces the method of {@code Arrays}. */
    public static Object[] copyOf(Object[] array, int length, Class<? extends Object[]> type) {
        return Arrays.copyOf(read(array, 0, length), length, type);
    }

    /** Replaces the method of {@code Arrays}. */
    public static Object[] copyOfRange(
            Object[] array, int from, int to, Class<? extends Object[]> type) {
        return Arrays.copyOfRange(read(array, from, to), from, to, type);
    }
}
