package scala.concurrent.impl;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;

/** Not instrumented by JMC. */
public final class ExecutionContextImpl$DefaultThreadFactory
        implements ForkJoinPool.ForkJoinWorkerThreadFactory {
    private final String prefix;
    private final Thread.UncaughtExceptionHandler uncaught;

    public ExecutionContextImpl$DefaultThreadFactory(
            String prefix, Thread.UncaughtExceptionHandler uncaught) {
        this.prefix = prefix;
        this.uncaught = uncaught;
    }

    public Thread.UncaughtExceptionHandler uncaught() {
        return uncaught;
    }

    public <T extends Thread> T wire(T thread) {
        thread.setDaemon(true);
        thread.setUncaughtExceptionHandler(uncaught);
        thread.setName(prefix + "-" + thread.getId());
        return thread;
    }

    @Override
    public ForkJoinWorkerThread newThread(ForkJoinPool pool) {
        return wire(new ExecutionContextImpl$DefaultThreadFactory$$anon$1(pool));
    }
}
