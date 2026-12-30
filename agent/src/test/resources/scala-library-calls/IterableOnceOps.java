package scala.collection;

import scala.reflect.ClassTag;

public interface IterableOnceOps {
    int knownSize();

    int copyToArray(Object array, int start, int length);

    default int copyToArray(Object array, int start) {
        return copyToArray(array, start, Integer.MAX_VALUE);
    }

    /** The array is new if the class of the sequence does not override the method. */
    default Object toArray(ClassTag tag) {
        Object made = tag.newArray(knownSize());
        copyToArray(made, 0);
        return made;
    }
}
