package scala.concurrent.impl;

import java.util.concurrent.Executor;
import scala.Function1;
import scala.concurrent.ExecutionContextExecutor;

public class ExecutionContextImpl implements ExecutionContextExecutor {
    private final Executor executor;
    private final Function1<Throwable, Object> reporter;

    public ExecutionContextImpl(Executor executor, Function1<Throwable, Object> reporter) {
        this.executor = executor;
        this.reporter = reporter;
    }

    @Override
    public final void execute(Runnable runnable) {
        executor.execute(runnable);
    }
}
