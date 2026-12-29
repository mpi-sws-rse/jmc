package scala.collection.immutable;

public final class ArraySeq$ {
    public static final ArraySeq$ MODULE$ = new ArraySeq$();

    /** The sequence has the array itself, not a copy. Only for an array of objects here. */
    public ArraySeq unsafeWrapArray(Object array) {
        return array == null ? null : new ArraySeq$ofRef((Object[]) array);
    }
}
