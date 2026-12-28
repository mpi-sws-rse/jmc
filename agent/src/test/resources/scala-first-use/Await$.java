package scala.concurrent;

/** A completed future is read at once; any other wait goes through the context of the thread. */
public final class Await$ {
    public static final Await$ MODULE$ = new Await$();

    public <T> T result(Awaitable<T> awaitable) {
        if (awaitable instanceof Future && ((Future<T>) awaitable).isCompleted()) {
            return awaitable.result(AwaitPermission$.MODULE$);
        }
        return BlockContext$.MODULE$
                .current()
                .blockOn(
                        () -> awaitable.result(AwaitPermission$.MODULE$),
                        AwaitPermission$.MODULE$);
    }
}
