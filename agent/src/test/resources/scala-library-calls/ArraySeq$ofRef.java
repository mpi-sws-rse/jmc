package scala.collection.immutable;

public final class ArraySeq$ofRef extends ArraySeq {
    private final Object[] unsafeArray;

    public ArraySeq$ofRef(Object[] unsafeArray) {
        this.unsafeArray = unsafeArray;
    }

    @Override
    public Object[] unsafeArray() {
        return unsafeArray;
    }

    @Override
    public Object apply(int index) {
        return unsafeArray()[index];
    }

    @Override
    public int length() {
        return unsafeArray().length;
    }
}
