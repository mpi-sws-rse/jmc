package scala.concurrent;

import scala.Function0;
import scala.concurrent.impl.Promise$Transformation;

public final class Future$ {
    public static final Future$ MODULE$ = new Future$();

    public <T> Future<T> apply(Function0<T> body, ExecutionContext context) {
        Promise$Transformation<T> task = new Promise$Transformation<>(body);
        context.execute(task);
        return task;
    }
}
