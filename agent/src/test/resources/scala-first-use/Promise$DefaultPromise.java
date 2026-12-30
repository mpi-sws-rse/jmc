package scala.concurrent.impl;

import java.util.concurrent.atomic.AtomicReference;
import scala.concurrent.CanAwait;
import scala.concurrent.Future;

/** The state is the value of the superclass, null as long as the promise is not completed. */
public class Promise$DefaultPromise<T> extends AtomicReference<Object> implements Future<T> {
    public Promise$DefaultPromise() {
        super(null);
    }

    public final boolean trySuccess(T value) {
        return compareAndSet(null, value);
    }

    @Override
    public final boolean isCompleted() {
        return get() != null;
    }

    @Override
    public final Promise$DefaultPromise<T> ready(CanAwait permit) {
        tryAwait();
        return this;
    }

    @Override
    @SuppressWarnings("unchecked")
    public final T result(CanAwait permit) {
        return (T) tryAwait();
    }

    /** The latch is not opened here: JMC refuses to make one if this class is instrumented. */
    private Object tryAwait() {
        Object value = get();
        if (value == null) {
            try {
                new CompletionLatch().acquireSharedInterruptibly(1);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            value = get();
        }
        return value;
    }
}
