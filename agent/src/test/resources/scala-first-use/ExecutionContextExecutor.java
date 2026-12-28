package scala.concurrent;

import java.util.concurrent.Executor;

public interface ExecutionContextExecutor extends ExecutionContext, Executor {
    @Override
    void execute(Runnable runnable);
}
