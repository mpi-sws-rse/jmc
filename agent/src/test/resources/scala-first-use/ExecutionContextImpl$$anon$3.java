package scala.concurrent.impl;

import java.util.concurrent.ForkJoinPool;
import scala.concurrent.ExecutionContextExecutor;

/** The global pool. */
public final class ExecutionContextImpl$$anon$3 extends ForkJoinPool
        implements ExecutionContextExecutor {
    public ExecutionContextImpl$$anon$3(
            int threads, ExecutionContextImpl$DefaultThreadFactory factory) {
        super(threads, factory, factory.uncaught(), true);
    }
}
