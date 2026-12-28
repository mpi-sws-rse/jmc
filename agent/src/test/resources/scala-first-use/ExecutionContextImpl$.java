package scala.concurrent.impl;

import java.util.concurrent.Executor;
import scala.Function1;
import scala.concurrent.ExecutionContext$;
import scala.concurrent.ExecutionContextExecutor;

/** Not instrumented by JMC. It reads the object of the contexts, which can be in the scope. */
public final class ExecutionContextImpl$ {
    public static final ExecutionContextImpl$ MODULE$ = new ExecutionContextImpl$();

    public ExecutionContextExecutor fromExecutor(
            Executor executor, Function1<Throwable, Object> reporter) {
        if (executor != null) {
            return new ExecutionContextImpl(executor, reporter);
        }
        return new ExecutionContextImpl$$anon$3(
                1,
                new ExecutionContextImpl$DefaultThreadFactory(
                        "scala-execution-context-global",
                        (thread, thrown) -> reporter.apply(thrown)));
    }

    public Function1<Throwable, Object> fromExecutor$default$2() {
        return ExecutionContext$.MODULE$.defaultReporter();
    }
}
