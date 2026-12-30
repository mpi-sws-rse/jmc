package scala.concurrent;

public interface Awaitable<T> {
    Awaitable<T> ready(CanAwait permit);

    T result(CanAwait permit);
}
