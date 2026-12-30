package scala.concurrent;

import scala.Function0;

public interface BlockContext {
    <T> T blockOn(Function0<T> thunk, CanAwait permission);
}
