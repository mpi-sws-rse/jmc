package scala.concurrent;

/** Not instrumented by JMC. It reads the object of the default context, which can be in the scope. */
public final class BlockContext$ {
    public static final BlockContext$ MODULE$ = new BlockContext$();

    private static final ThreadLocal<BlockContext> contextLocal = new ThreadLocal<>();

    private BlockContext prefer(BlockContext candidate) {
        if (candidate != null) {
            return candidate;
        }
        Thread thread = Thread.currentThread();
        return thread instanceof BlockContext
                ? (BlockContext) thread
                : BlockContext$DefaultBlockContext$.MODULE$;
    }

    public BlockContext current() {
        return prefer(contextLocal.get());
    }
}
