package scala.concurrent.impl;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import scala.Function0;
import scala.concurrent.BlockContext;
import scala.concurrent.CanAwait;

/** A thread of the global pool. Not instrumented by JMC. */
public final class ExecutionContextImpl$DefaultThreadFactory$$anon$1 extends ForkJoinWorkerThread
        implements BlockContext {
    public ExecutionContextImpl$DefaultThreadFactory$$anon$1(ForkJoinPool pool) {
        super(pool);
    }

    @Override
    public <T> T blockOn(Function0<T> thunk, CanAwait permission) {
        return thunk.apply();
    }
}
