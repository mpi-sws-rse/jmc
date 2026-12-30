package scala.reflect;

/** That of AnyRef only. Scala compiles the type Array[B] to Object. */
public final class ClassTag {
    public Object newArray(int length) {
        return new Object[length];
    }
}
