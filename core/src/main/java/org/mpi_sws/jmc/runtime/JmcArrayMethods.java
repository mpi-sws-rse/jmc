package org.mpi_sws.jmc.runtime;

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
 * other thread sees, and report a write of every element that it writes, all of them after the reads. If
 * accesses to array elements are no events in the check (see {@link JmcArrays}), they only call it.
 *
 * <p>Java does not say in which order these methods use the elements. A check explores the one order from
 * the first element to the last. A method that throws an exception after it has written some elements has
 * written none here.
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
            int end = Math.min(to, java.lang.reflect.Array.getLength(array));
            for (int i = Math.max(0, from); i < end; i++) {
                load(array, i, copy);
            }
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

    /** Replaces {@code System.arraycopy}. */
    public static void arraycopy(Object source, int from, Object target, int to, int length) {
        Object copy = target == null || source == null ? target : copy(target);
        // throws what the call has to throw, before the first event
        System.arraycopy(source, from, copy, to, length);
        if (copy != target) {
            System.arraycopy(read(source, from, from + length), from, copy, to, length);
            write(target, copy, to, to + length);
        }
    }

    /** Replaces {@code Collection.toArray(T[])}. */
    public static Object[] toArray(Collection<?> collection, Object[] array) {
        if (array == null || JmcArrays.isPlain()) {
            return collection.toArray(array);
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(int[] array, int from, int to) {
        int[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(long[] array, int from, int to) {
        long[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(float[] array, int from, int to) {
        float[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(double[] array, int from, int to) {
        double[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(char[] array, int from, int to) {
        char[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(short[] array, int from, int to) {
        short[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(byte[] array, int from, int to) {
        byte[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(Object[] array, int from, int to) {
        Object[] copy = read(array, from, to);
        Arrays.sort(copy, from, to);
        write(array, copy, from, to);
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
        return Arrays.equals(read(first, 0, Integer.MAX_VALUE), read(second, 0, Integer.MAX_VALUE));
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
        Arrays.sort(copy, order);
        write(array, copy, 0, array.length);
    }

    /** Replaces the method of {@code Arrays}. */
    public static void sort(Object[] array, int from, int to, Comparator<Object> order) {
        Object[] copy = read(array, from, to);
        Arrays.sort(copy, from, to, order);
        write(array, copy, from, to);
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
}
