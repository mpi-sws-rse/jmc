package scala.concurrent;

/**
 * A completed future is read at once; any other wait goes through the context of the thread, after a
 * read of the package's object whose value is not used.
 */
public final class Await$ {
    public static final Await$ MODULE$ = new Await$();

    public <T> Awaitable<T> ready(Awaitable<T> awaitable) {
        if (awaitable instanceof Future && ((Future<T>) awaitable).isCompleted()) {
            return awaitable.ready(AwaitPermission$.MODULE$);
        }
        package$ notUsed = package$.MODULE$;
        return BlockContext$.MODULE$
                .current()
                .blockOn(
                        () -> awaitable.ready(AwaitPermission$.MODULE$),
                        AwaitPermission$.MODULE$);
    }

    public <T> T result(Awaitable<T> awaitable) {
        if (awaitable instanceof Future && ((Future<T>) awaitable).isCompleted()) {
            return awaitable.result(AwaitPermission$.MODULE$);
        }
        package$ notUsed = package$.MODULE$;
        return BlockContext$.MODULE$
                .current()
                .blockOn(
                        () -> awaitable.result(AwaitPermission$.MODULE$),
                        AwaitPermission$.MODULE$);
    }
}
