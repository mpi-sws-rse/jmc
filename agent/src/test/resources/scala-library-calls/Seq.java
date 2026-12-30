package scala.collection.immutable;

import scala.Function1;
import scala.collection.IterableOnceOps;

public interface Seq extends IterableOnceOps {
    Object map(Function1<Object, Object> function);
}
