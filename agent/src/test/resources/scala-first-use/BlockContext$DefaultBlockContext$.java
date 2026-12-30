package scala.concurrent;

import scala.Function0;

public class BlockContext$DefaultBlockContext$ implements BlockContext {
    public static final BlockContext$DefaultBlockContext$ MODULE$ =
            new BlockContext$DefaultBlockContext$();

    @Override
    public final <T> T blockOn(Function0<T> thunk, CanAwait permission) {
        return thunk.apply();
    }
}
