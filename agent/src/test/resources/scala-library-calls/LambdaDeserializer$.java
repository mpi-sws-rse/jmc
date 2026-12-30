package scala.runtime;

import java.lang.invoke.CallSite;
import java.lang.invoke.LambdaMetafactory;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.SerializedLambda;
import java.util.Map;

/** The same calls as in Scala 2.13.16, for a function whose body is a static method. */
public final class LambdaDeserializer$ {
    public static final LambdaDeserializer$ MODULE$ = new LambdaDeserializer$();

    public Object deserializeLambda(
            MethodHandles.Lookup lookup,
            Map<String, MethodHandle> cache,
            Map<String, MethodHandle> targetMethodMap,
            SerializedLambda serialized)
            throws Throwable {
        ClassLoader loader = lookup.lookupClass().getClassLoader();
        String key = serialized.getImplMethodName() + serialized.getImplMethodSignature();
        MethodHandle factory;
        synchronized (cache) {
            factory = cache.get(key);
            if (factory == null) {
                CallSite made =
                        makeCallSite(loader, serialized, targetMethodMap.get(key), lookup);
                factory = made.getTarget();
                cache.put(key, factory);
            }
        }
        int count = serialized.getCapturedArgCount();
        Object[] captured = new Object[count];
        for (int i = 0; i < count; i++) {
            captured[i] = serialized.getCapturedArg(i);
        }
        return factory.invokeWithArguments(captured);
    }

    private static CallSite makeCallSite(
            ClassLoader loader,
            SerializedLambda serialized,
            MethodHandle target,
            MethodHandles.Lookup lookup)
            throws Throwable {
        MethodType called = type(serialized.getFunctionalInterfaceMethodSignature(), loader);
        MethodType instantiated = type(serialized.getInstantiatedMethodType(), loader);
        Class<?> function =
                loader.loadClass(serialized.getFunctionalInterfaceClass().replace('/', '.'));
        MethodType body = type(serialized.getImplMethodSignature(), loader);
        int captured = body.parameterCount() - called.parameterCount();
        MethodType factory =
                body.dropParameterTypes(captured, body.parameterCount()).changeReturnType(function);
        return LambdaMetafactory.altMetafactory(
                lookup,
                serialized.getFunctionalInterfaceMethodName(),
                factory,
                new Object[] {
                    called, target, instantiated, LambdaMetafactory.FLAG_SERIALIZABLE
                });
    }

    private static MethodType type(String descriptor, ClassLoader loader) {
        return MethodType.fromMethodDescriptorString(descriptor, loader);
    }
}
