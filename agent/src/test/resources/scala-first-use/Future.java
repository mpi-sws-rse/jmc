package scala.concurrent;

public interface Future<T> extends Awaitable<T> {
    boolean isCompleted();
}
