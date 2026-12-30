package scala;

/** The object whose {@code println} every Scala program can call without its name. */
public final class Predef$ {
    public static final Predef$ MODULE$ = new Predef$();

    private Predef$() {}

    public void println(Object x) {
        Console$.MODULE$.println(x);
    }
}
