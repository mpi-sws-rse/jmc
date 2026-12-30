package org.mpi_sws.jmc.runtime;

import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Accesses to array elements as read and write events.
 *
 * <p>The agent replaces the array load and store instructions of instrumented code by calls of the
 * methods of this class. The accesses are events if the strategy needs them ({@link
 * SchedulingStrategy#needsArrayElements}) and the agent option {@code arrayElements} is not switched
 * off, or if the agent has the option {@code readValues}. Otherwise they are plain accesses, and a
 * check whose strategy needs them says that it is incomplete; for the others see {@link SharedArrays}. An access to the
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

    /** What a check says if it did not see an access to an array element that it needed. */
    static final String NOT_TRACKED = "array elements not tracked";

    /** Whether the accesses are events in the running check. */
    private static volatile boolean tracked;

    /** Whether the strategy of the running check needs the events. */
    private static volatile boolean needed;

    /** Whether the strategy of the running check claims to see every access, so that code without events is a gap. */
    private static volatile boolean seesAll;

    /** Called when a check or a replay begins. */
    static void begin(SchedulingStrategy strategy) {
        needed = strategy.needsArrayElements();
        // Without that option such a strategy, must for example, does not deal with fields at all.
        boolean givesValues = Boolean.getBoolean("jmc.agent.readValues");
        seesAll = needed || givesValues && JmcModelChecker.exploresEveryExecution(strategy);
        boolean switchedOff =
                "false".equalsIgnoreCase(System.getProperty("jmc.agent.arrayElements"));
        tracked = givesValues || needed && !switchedOff;
        SharedArrays.look(!tracked && !needed && strategy.missesRacesOnArrayElements());
        if (needed) {
            KEPT.forEach(
                    note ->
                            JmcRuntime.noteIncomplete(
                                    note + ", called outside a check or in a static initializer"));
            if ("sync_points_only".equalsIgnoreCase(System.getProperty("jmc.agent.instrumentationLevel"))) {
                JmcRuntime.noteIncomplete(
                        "fields and array elements not tracked with instrumentationLevel=sync_points_only");
            }
        }
    }

    /** Called when it has ended. */
    static void end() {
        tracked = false;
        needed = false;
        seesAll = false;
        SharedArrays.look(false);
    }

    /** Notes that the check is incomplete if its strategy claims to see every access. */
    static void noteIfNeeded(String reason) {
        if (seesAll) {
            JmcRuntime.noteIncomplete(reason);
        }
    }

    /** Whether the access is no event; then the check says what it has missed. */
    static boolean isPlain() {
        if (tracked) {
            return false;
        }
        if (needed) {
            JmcRuntime.noteIncomplete(NOT_TRACKED);
        }
        return true;
    }

    private static boolean isPlain(Object array, int index, boolean write) {
        if (!isPlain()) {
            return false;
        }
        SharedArrays.access(array, index, index + 1, write);
        return true;
    }

    /** Notes accesses that are no events. The agent calls it in methods that it cannot extend. */
    public static void notTracked() {
        if (needed) {
            JmcRuntime.noteIncomplete(NOT_TRACKED);
        }
        SharedArrays.unseen("methods that are too large for the added code");
    }

    /**
     * Precedes a load that is no event, in a class whose accesses are none, such as an enum.
     *
     * @param array the array
     * @param index the index
     * @param where the class and the method
     */
    public static void plainLoad(Object array, int index, String where) {
        SharedArrays.access(array, index, (int) Math.min(Integer.MAX_VALUE, index + 1L), false, where);
    }

    /** Precedes a store like {@link #plainLoad} a load. */
    public static void plainStore(Object array, int index, String where) {
        SharedArrays.access(array, index, (int) Math.min(Integer.MAX_VALUE, index + 1L), true, where);
    }

    /**
     * Notes a call that copies or changes elements in a class whose accesses are no events, such as an enum.
     *
     * @param method the class and the name of the method
     */
    public static void notTrackedHere(String method) {
        notTrackedNow(method);
        SharedArrays.unseen(method);
    }

    /**
     * Notes accesses that are no events but give the array to nobody who keeps it, so that later checks do
     * not miss anything by them.
     *
     * @param method the class and the name of the method
     */
    public static void notTrackedNow(String method) {
        if (needed) {
            JmcRuntime.noteIncomplete(NOT_TRACKED + " in " + method);
        }
    }

    /**
     * Notes the call of a method of a library that can use the elements of an array of the program. The
     * agent calls it before the calls that {@link JmcArrayMethods} does not replace.
     *
     * @param method the class and the name of the method
     */
    public static void notTrackedIn(String method) {
        String note = NOT_TRACKED + " in " + method;
        if (needed) {
            JmcRuntime.noteIncomplete(note);
        }
        if (KEPT.contains(note)) {
            return;
        }
        // The assertions of a test keep no array.
        boolean before = !JmcRefusal.inACheck() && !method.startsWith("org.junit.");
        if (before || isInStaticInitializer()) {
            KEPT.add(note);
        }
    }

    /**
     * Notes the call of a method of a library if an argument is an array.
     *
     * @param argument the argument
     * @param method the class and the name of the method
     */
    public static void notTrackedIfArray(Object argument, String method) {
        if (argument != null && argument.getClass().isArray()) {
            notTrackedIn(method);
        }
    }

    /**
     * The notes of calls before a check or in a static initializer. The library can still have the array in
     * every later check, also if the call does not come again.
     */
    private static final Set<String> KEPT = ConcurrentHashMap.newKeySet();

    private static boolean isInStaticInitializer() {
        return StackWalker.getInstance()
                .walk(frames -> frames.anyMatch(f -> f.getMethodName().equals("<clinit>")));
    }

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
        if (isPlain(array, index, false)) {
            return value;
        }
        return (Integer) read(array, index, value, "I");
    }

    /** Replaces {@code laload}. */
    public static long loadLong(long[] array, int index) {
        long value = array[index];
        if (isPlain(array, index, false)) {
            return value;
        }
        return (Long) read(array, index, value, "J");
    }

    /** Replaces {@code faload}. */
    public static float loadFloat(float[] array, int index) {
        float value = array[index];
        if (isPlain(array, index, false)) {
            return value;
        }
        return (Float) read(array, index, value, "F");
    }

    /** Replaces {@code daload}. */
    public static double loadDouble(double[] array, int index) {
        double value = array[index];
        if (isPlain(array, index, false)) {
            return value;
        }
        return (Double) read(array, index, value, "D");
    }

    /** Replaces {@code caload}. */
    public static char loadChar(char[] array, int index) {
        char value = array[index];
        if (isPlain(array, index, false)) {
            return value;
        }
        return (Character) read(array, index, value, "C");
    }

    /** Replaces {@code saload}. */
    public static short loadShort(short[] array, int index) {
        short value = array[index];
        if (isPlain(array, index, false)) {
            return value;
        }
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
            if (isPlain(array, index, false)) {
                return value ? 1 : 0;
            }
            return (Boolean) read(array, index, value, "Z") ? 1 : 0;
        }
        byte value = ((byte[]) array)[index];
        if (isPlain(array, index, false)) {
            return value;
        }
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
        if (isPlain(array, index, false)) {
            return;
        }
        Object read = read(array, index, value, "Ljava/lang/Object;");
        Object now = array[index];
        if (read != now) {
            DISPLACED.set(new Displaced(array, index, now));
            array[index] = read;
        }
    }

    /** Reads an element of an array of objects for {@link JmcArrayMethods}. */
    static Object loadRef(Object[] array, int index) {
        Object value = array[index];
        return isPlain(array, index, false) ? value : read(array, index, value, "Ljava/lang/Object;");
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
        if (isPlain(array, index, true)) {
            array[index] = value;
            return;
        }
        checkIndex(index, array.length);
        write(array, index, value, "I");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code lastore}. */
    public static void storeLong(long[] array, int index, long value) {
        if (isPlain(array, index, true)) {
            array[index] = value;
            return;
        }
        checkIndex(index, array.length);
        write(array, index, value, "J");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code fastore}. */
    public static void storeFloat(float[] array, int index, float value) {
        if (isPlain(array, index, true)) {
            array[index] = value;
            return;
        }
        checkIndex(index, array.length);
        write(array, index, value, "F");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code dastore}. */
    public static void storeDouble(double[] array, int index, double value) {
        if (isPlain(array, index, true)) {
            array[index] = value;
            return;
        }
        checkIndex(index, array.length);
        write(array, index, value, "D");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code castore}. */
    public static void storeChar(char[] array, int index, char value) {
        if (isPlain(array, index, true)) {
            array[index] = value;
            return;
        }
        checkIndex(index, array.length);
        write(array, index, value, "C");
        array[index] = value;
        JmcRuntime.yield();
    }

    /** Replaces {@code sastore}. */
    public static void storeShort(short[] array, int index, short value) {
        if (isPlain(array, index, true)) {
            array[index] = value;
            return;
        }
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
        if (isPlain(array, index, true)) {
            if (array instanceof boolean[]) {
                ((boolean[]) array)[index] = (value & 1) != 0;
            } else {
                ((byte[]) array)[index] = (byte) value;
            }
            return;
        }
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
        if (isPlain()) {
            array[index] = value;
            // Not before: the store can fail.
            SharedArrays.access(array, index, index + 1, true);
            return;
        }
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
