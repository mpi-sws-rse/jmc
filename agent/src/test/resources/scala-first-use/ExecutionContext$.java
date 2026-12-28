package scala.concurrent;

import java.util.concurrent.Executor;
import scala.Function1;
import scala.concurrent.impl.ExecutionContextImpl$;

public final class ExecutionContext$ {
    public static final ExecutionContext$ MODULE$ = new ExecutionContext$();

    private static final Function1<Throwable, Object> defaultReporter =
            thrown -> {
                thrown.printStackTrace();
                return null;
            };

    public Function1<Throwable, Object> defaultReporter() {
        return defaultReporter;
    }

    public ExecutionContextExecutor global() {
        return ExecutionContextImpl$.MODULE$.fromExecutor(null, defaultReporter());
    }

    public ExecutionContextExecutor fromExecutor(Executor executor) {
        return ExecutionContextImpl$.MODULE$.fromExecutor(executor, defaultReporter());
    }
}
