package org.mpi_sws.jmc.agent.visitors;

import java.util.Set;

/**
 * The calls that read or write a field or an array element without a field or array instruction: of
 * {@code VarHandle}, {@code Unsafe}, {@code java.lang.reflect.Field}, {@code
 * java.lang.reflect.Array} and {@code MethodHandle}. Without an event the scheduling strategy does not know
 * about them, and a check could miss executions. Those of {@code Field} get the events of a field
 * instruction; the others are refused.
 */
final class FieldAccessCalls {

    static final String FIELD = "java/lang/reflect/Field";

    static final String METHOD_HANDLE = "java/lang/invoke/MethodHandle";

    private static final String VAR_HANDLE = "java/lang/invoke/VarHandle";

    /**
     * The methods of {@code Unsafe} that touch no memory which two threads can share. The fences are
     * among them, because JMC explores sequentially consistent executions only.
     */
    private static final Set<String> HARMLESS_IN_UNSAFE =
            Set.of(
                    "getUnsafe",
                    "allocateInstance",
                    "objectFieldOffset",
                    "staticFieldOffset",
                    "staticFieldBase",
                    "arrayBaseOffset",
                    "arrayIndexScale",
                    "addressSize",
                    "pageSize",
                    "isBigEndian",
                    "unalignedAccess",
                    "ensureClassInitialized",
                    "shouldBeInitialized",
                    "throwException",
                    "loadFence",
                    "storeFence",
                    "fullFence",
                    "loadLoadFence",
                    "storeStoreFence");

    /** What follows {@code get} and {@code set} in the names of the methods of {@code Field}. */
    private static final Set<String> VALUES =
            Set.of("", "Boolean", "Byte", "Char", "Short", "Int", "Long", "Float", "Double");

    private FieldAccessCalls() {}

    /** Whether the call always has to be refused. */
    static boolean isRefused(String owner, String name) {
        return switch (owner) {
            case VAR_HANDLE ->
                    name.startsWith("get")
                            || name.startsWith("set")
                            || name.startsWith("compareAnd")
                            || name.startsWith("weakCompareAnd")
                            || name.equals("toMethodHandle");
            case "sun/misc/Unsafe", "jdk/internal/misc/Unsafe" -> !HARMLESS_IN_UNSAFE.contains(name);
            case "java/lang/reflect/Array" ->
                    name.startsWith("set") || name.startsWith("get") && !name.equals("getLength");
            default -> false;
        };
    }

    /** Whether the call invokes a method handle. It is refused unless the handle is a direct one to a method. */
    static boolean invokesHandle(String owner, String name) {
        return owner.equals(METHOD_HANDLE) && name.startsWith("invoke");
    }

    /** Whether the call reads a field by reflection. */
    static boolean readsField(String owner, String name) {
        return owner.equals(FIELD) && name.startsWith("get") && VALUES.contains(name.substring(3));
    }

    /** Whether the call writes a field by reflection. */
    static boolean writesField(String owner, String name) {
        return owner.equals(FIELD) && name.startsWith("set") && VALUES.contains(name.substring(3));
    }

    /** Whether the parameters of a call say nothing, because the method takes any. */
    static boolean takesAnything(String owner, String name) {
        return owner.equals(VAR_HANDLE) || owner.equals(METHOD_HANDLE) && !name.equals("invokeWithArguments");
    }
}
