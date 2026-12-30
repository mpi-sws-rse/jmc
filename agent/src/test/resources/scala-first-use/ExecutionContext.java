package scala.concurrent;

public interface ExecutionContext {
    void execute(Runnable runnable);
}
