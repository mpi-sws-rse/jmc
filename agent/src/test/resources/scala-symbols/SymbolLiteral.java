package scala.runtime;

import java.lang.invoke.CallSite;
import java.lang.invoke.ConstantCallSite;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;

/** As in Scala 2.13.16: the JVM calls it once for each literal and keeps the symbol. */
public final class SymbolLiteral {
    private SymbolLiteral() {}

    public static CallSite bootstrap(
            MethodHandles.Lookup lookup, String invokedName, MethodType invokedType, String value)
            throws Throwable {
        ClassLoader loader = lookup.lookupClass().getClassLoader();
        MethodType type =
                MethodType.fromMethodDescriptorString("(Ljava/lang/String;)Lscala/Symbol;", loader);
        Class<?> symbolClass = Class.forName("scala.Symbol", false, loader);
        MethodHandle factoryMethod = lookup.findStatic(symbolClass, "apply", type);
        Object symbolValue = factoryMethod.invokeWithArguments(value);
        return new ConstantCallSite(MethodHandles.constant(symbolClass, symbolValue));
    }
}
