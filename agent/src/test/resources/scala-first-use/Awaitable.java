package scala.concurrent;

public interface Awaitable<T> {
    T result(CanAwait permit);
}
