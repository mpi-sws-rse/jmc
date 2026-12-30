package scala.runtime;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandleInfo;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.SerializedLambda;
import java.util.HashMap;

/**
 * Makes the functions of one class again. In Scala the call site in {@code $deserializeLambda$} has
 * this object; here the program makes it.
 */
public final class LambdaDeserialize {
    private final MethodHandles.Lookup lookup;
    private final HashMap<String, MethodHandle> targetMethodMap;
    private final HashMap<String, MethodHandle> cache = new HashMap<>();

    public LambdaDeserialize(MethodHandles.Lookup lookup, MethodHandle[] targets) {
        this.lookup = lookup;
        targetMethodMap = new HashMap<>(targets.length);
        for (int i = 0; i < targets.length; i++) {
            MethodHandleInfo info = lookup.revealDirect(targets[i]);
            targetMethodMap.put(
                    info.getName() + info.getMethodType().toMethodDescriptorString(), targets[i]);
        }
    }

    public Object deserializeLambda(SerializedLambda serialized) throws Throwable {
        return LambdaDeserializer$.MODULE$.deserializeLambda(
                lookup, cache, targetMethodMap, serialized);
    }
}
