package org.mpi_sws.jmc.runtime;

/**
 * Accesses to array elements as read and write events.
 *
 * <p>With the agent option {@code readValues}, the agent replaces the array load and store
 * instructions of instrumented code by calls of the methods of this class. An access to the
 * element {@code i} of an array is reported like an access to a field: the instance is the
 * array, the owner is {@link #OWNER}, and the name is the decimal form of {@code i}. A load
 * returns the value the strategy supplies for the read (see {@link JmcRuntimeUtils#yieldRead});
 * a store reports the write, stores the value, and yields.
 *
 * <p>Every method first accesses the element, so that a {@code null} array or an index out of
 * range throws the exception of the replaced instruction before any event is reported.
 */
public final class JmcArrays {

    /** The owner name in the events of array elements. No class has this internal name. */
    public static final String OWNER = "[";

    private JmcArrays() {}

    private static Object read(Object array, int index, Object value, String descriptor) {
        JmcRuntimeUtils.readEventWithoutYield(array, OWNER, Integer.toString(index), descriptor);
        return JmcRuntimeUtils.yieldRead(value);
    }

    private static void write(Object array, int index, Object value, String descriptor) {
        JmcRuntimeUtils.writeEventWithoutYield(
                array, value, OWNER, Integer.toString(index), descriptor);
    }

    /** Replaces {@code iaload}. */
    public static int loadInt(int[] array, int index) {
        int value = array[index];
        return (Integer) read(array, index, value, "I");
    }

    /** Replaces {@code laload}. */
    public static long loadLong(long[] array, int index) {
        long value = array[index];
        return (Long) read(array, index, value, "J");
    }

    /** Replaces {@code faload}. */
    public static float loadFloat(float[] array, int index) {
        float value = array[index];
        return (Float) read(array, index, value, "F");
    }

    /** Replaces {@code daload}. */
    public static double loadDouble(double[] array, int index) {
        double value = array[index];
        return (Double) read(array, index, value, "D");
    }

    /** Replaces {@code caload}. */
    public static char loadChar(char[] array, int index) {
        char value = array[index];
        return (Character) read(array, index, value, "C");
    }

    /** Replaces {@code saload}. */
    public static short loadShort(short[] array, int index) {
        short value = array[index];
        return (Short) read(array, index, value, "S");
    }

    /**
     * Replaces {@code baload}, which loads from a {@code byte} array or a {@code boolean} array.
     *
     * @param array a {@code byte[]} or a {@code boolean[]}
     * @param index the index
     * @return the element as the instruction pushes it: the byte, or 1 or 0 for a boolean
     */
    public static int loadByte(Object array, int index) {
        if (array instanceof boolean[]) {
            boolean value = ((boolean[]) array)[index];
            return (Boolean) read(array, index, value, "Z") ? 1 : 0;
        }
        byte value = ((byte[]) array)[index];
        return (Byte) read(array, index, value, "B");
    }

    /** An element that holds the value of a read for a moment, and what it held before. */
    private record Displaced(Object[] array, int index, Object value) {}

    private static final ThreadLocal<Displaced> DISPLACED = new ThreadLocal<>();

    /**
     * Precedes {@code aaload}: reports the read and leaves the value of the read in the element, so
     * that the instruction, which follows this call, loads it. That is the value the strategy
     * supplies or, if it supplies none, the one before the event: the element can have changed since,
     * because other tasks run before this call returns. {@link #restoreRef} then has to put back
     * what the element holds now. No other task runs in between.
     *
     * <p>The value was in this element before, so the store cannot fail.
     *
     * @param array the array
     * @param index the index
     */
    public static void readRef(Object[] array, int index) {
        Object value = array[index];
        Object read = read(array, index, value, "Ljava/lang/Object;");
        Object now = array[index];
        if (read != now) {
            DISPLACED.set(new Displaced(array, index, now));
            array[index] = read;
        }
    }

    /** Follows {@code aaload}: gives the element back what {@link #readRef} has displaced. */
    public static void restoreRef() {
        Displaced displaced = DISPLACED.get();
        if (displaced != null) {
            DISPLACED.remove();
            displaced.array()[displaced.index()] = displaced.value();
        }
    }

    /** Replaces {@code iastore}. */
    public static void storeInt(int[] array, int index, int value) {
        checkIndex(index, array.length);
        write(array, index, value, "I");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code lastore}. */
    public static void storeLong(long[] array, int index, long value) {
        checkIndex(index, array.length);
        write(array, index, value, "J");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code fastore}. */
    public static void storeFloat(float[] array, int index, float value) {
        checkIndex(index, array.length);
        write(array, index, value, "F");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code dastore}. */
    public static void storeDouble(double[] array, int index, double value) {
        checkIndex(index, array.length);
        write(array, index, value, "D");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code castore}. */
    public static void storeChar(char[] array, int index, char value) {
        checkIndex(index, array.length);
        write(array, index, value, "C");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code sastore}. */
    public static void storeShort(short[] array, int index, short value) {
        checkIndex(index, array.length);
        write(array, index, value, "S");
        array[index] = value;
        JmcRuntime.yield();
    }

    /**
     * Replaces {@code bastore}, which stores into a {@code byte} array or a {@code boolean}
     * array.
     *
     * @param array a {@code byte[]} or a {@code boolean[]}
     * @param index the index
     * @param value the value on the operand stack; a boolean array takes its lowest bit
     */
    public static void storeByte(Object array, int index, int value) {
        if (array instanceof boolean[]) {
            boolean[] booleans = (boolean[]) array;
            checkIndex(index, booleans.length);
            boolean stored = (value & 1) != 0;
            write(array, index, stored, "Z");
            booleans[index] = stored;
        } else {
            byte[] bytes = (byte[]) array;
            checkIndex(index, bytes.length);
            write(array, index, (byte) value, "B");
            bytes[index] = (byte) value;
        }
        JmcRuntime.yield();
    }

    /** Replaces {@code aastore}. */
    public static void storeRef(Object[] array, int index, Object value) {
        checkIndex(index, array.length);
        if (value != null && !array.getClass().getComponentType().isInstance(value)) {
            throw new ArrayStoreException(value.getClass().getName());
        }
        write(array, index, value, "Ljava/lang/Object;");
        array[index] = value;
        JmcRuntime.yield();
    }

    private static void checkIndex(int index, int length) {
        if (index < 0 || index >= length) {
            throw new ArrayIndexOutOfBoundsException(
                    "Index " + index + " out of bounds for length " + length);
        }
    }
}
