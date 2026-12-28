package scala.concurrent;

/** The static methods for the object. */
public final class Await {
    public static <T> T result(Awaitable<T> awaitable) {
        return Await$.MODULE$.result(awaitable);
    }
}
