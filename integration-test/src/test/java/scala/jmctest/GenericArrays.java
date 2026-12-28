package scala.jmctest;

import java.lang.reflect.Array;

/**
 * Stands for Scala's library, by its package: it gets arrays as {@code Object}, and the agent does not
 * instrument it.
 */
public class GenericArrays {

    public final Object second(Object array) {
        return Array.get(array, 1);
    }

    public static Object first(Object array) {
        return array.getClass().isArray() ? Array.get(array, 0) : array;
    }

    public static Object at(Object array, int index) {
        return Array.get(array, index);
    }

    public static Object at(Object array, long index) {
        return Array.get(array, (int) index);
    }

    public static Object any(Object first, Object second, String text) {
        return first == second ? text : first(second);
    }
}
