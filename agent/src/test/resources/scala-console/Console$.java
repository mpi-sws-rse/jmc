package scala;

import java.io.PrintStream;
import scala.util.DynamicVariable;

/** The console, with the fields for the output and for the errors. */
public final class Console$ {
    public static final Console$ MODULE$ = new Console$();
    private static final DynamicVariable<PrintStream> outVar = new DynamicVariable<>(System.out);
    private static final DynamicVariable<PrintStream> errVar = new DynamicVariable<>(System.err);

    private Console$() {}

    public PrintStream out() {
        return outVar.value();
    }

    public PrintStream err() {
        return errVar.value();
    }

    public void println(Object x) {
        out().println(x);
    }
}
