package scala.concurrent.impl;

import scala.Function0;

/** The future of a body, and the task that runs it. */
public final class Promise$Transformation<T> extends Promise$DefaultPromise<T>
        implements Runnable {
    private final Function0<T> body;

    public Promise$Transformation(Function0<T> body) {
        this.body = body;
    }

    @Override
    public void run() {
        trySuccess(body.apply());
    }
}
