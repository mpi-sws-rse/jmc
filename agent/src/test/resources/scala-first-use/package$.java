package scala.concurrent;

import scala.Function0;

public final class package$ {
    public static final package$ MODULE$ = new package$();

    public <T> T blocking(Function0<T> body) {
        return BlockContext$.MODULE$.current().blockOn(body, AwaitPermission$.MODULE$);
    }
}
