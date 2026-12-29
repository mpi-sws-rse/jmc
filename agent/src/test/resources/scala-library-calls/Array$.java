package scala;

public final class Array$ {
    public static final Array$ MODULE$ = new Array$();

    /** The library copies element by element if the arrays have different types; not needed here. */
    public void copy(Object from, int fromPosition, Object to, int toPosition, int length) {
        Class<?> type = from.getClass();
        if (!type.isArray() || !to.getClass().isAssignableFrom(type)) {
            throw new IllegalArgumentException(type.getName());
        }
        System.arraycopy(from, fromPosition, to, toPosition, length);
    }
}
