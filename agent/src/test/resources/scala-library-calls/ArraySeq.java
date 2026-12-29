package scala.collection.immutable;

import scala.reflect.ClassTag;

/** A sequence of two elements. */
public final class ArraySeq implements Seq {
    private final Object first;
    private final Object second;

    public ArraySeq(Object first, Object second) {
        this.first = first;
        this.second = second;
    }

    @Override
    public Object toArray(ClassTag tag) {
        Object[] made = new Object[2];
        made[0] = first;
        made[1] = second;
        return made;
    }
}
