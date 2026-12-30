package scala.math;

public abstract class ScalaNumber extends Number {
    protected abstract Object underlying();

    /** Stands for the call of underlying() in StringOps$, which Java does not allow there. */
    public final Object unwrapped() {
        return underlying();
    }
}
