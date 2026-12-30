package scala.concurrent.impl;

import java.util.concurrent.Executor;
import scala.Function1;
import scala.concurrent.ExecutionContextExecutor;
import scala.runtime.RichDouble$;

/**
 * Not instrumented by JMC. To make the global pool it reads two objects that can be in the scope, and
 * does not use what it finds: Scala has put the bodies of their methods here.
 */
public final class ExecutionContextImpl$ {
    public static final ExecutionContextImpl$ MODULE$ = new ExecutionContextImpl$();

    public ExecutionContextExecutor fromExecutor(
            Executor executor, Function1<Throwable, Object> reporter) {
        if (executor != null) {
            return new ExecutionContextImpl(executor, reporter);
        }
        scala.math.package$ notUsed = scala.math.package$.MODULE$;
        scala.math.package$ notUsedEither = scala.math.package$.MODULE$;
        int threads =
                Math.min(
                        Math.max(
                                getInt("scala.concurrent.context.minThreads", "1"),
                                getInt("scala.concurrent.context.numThreads", "x1")),
                        getInt("scala.concurrent.context.maxThreads", "x1"));
        return new ExecutionContextImpl$$anon$3(
                threads,
                new ExecutionContextImpl$DefaultThreadFactory(
                        "scala-execution-context-global",
                        (thread, thrown) -> reporter.apply(thrown)));
    }

    /** A number, or an x and a factor for the number of processors. */
    private static int getInt(String name, String standard) {
        String value = System.getProperty(name, standard);
        if (value.charAt(0) != 'x') {
            return Integer.parseInt(value);
        }
        RichDouble$ notUsed = RichDouble$.MODULE$;
        double number =
                Runtime.getRuntime().availableProcessors()
                        * Double.parseDouble(value.substring(1));
        scala.math.package$ notUsedEither = scala.math.package$.MODULE$;
        return (int) Math.ceil(number);
    }
}
