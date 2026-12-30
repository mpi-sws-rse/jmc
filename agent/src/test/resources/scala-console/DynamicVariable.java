package scala.util;

/** A value that each thread can have for itself. */
public class DynamicVariable<T> {
    private final T init;

    private final InheritableThreadLocal<T> tl =
            new InheritableThreadLocal<T>() {
                @Override
                public T initialValue() {
                    return init;
                }
            };

    public DynamicVariable(T init) {
        this.init = init;
    }

    public T value() {
        return tl.get();
    }
}
