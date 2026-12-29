package scala.collection.immutable;

import scala.reflect.ClassTag;

public interface Seq {
    /** Scala compiles the type Array[B] to Object. */
    Object toArray(ClassTag tag);
}
