package org.mpi_sws.jmc.runtime;

import java.lang.constant.MethodHandleDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Reads and writes of fields without a field instruction: reports those by reflection, and refuses in a
 * check a method handle that may be one to a field. The agent puts the calls next to those of the program.
 */
public final class JmcFieldAccess {

    /** What follows {@code get} and {@code set} in the names of the methods of {@code Field}. */
    private static final Set<String> VALUES =
            Set.of("", "Boolean", "Byte", "Char", "Short", "Int", "Long", "Float", "Double");

    /**
     * The methods of {@code Unsafe} that touch no memory which two threads can share; the same as in the
     * agent, which refuses the direct calls of the others.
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

    private JmcFieldAccess() {}

    /**
     * Reports the read of a field that is not final, and yields. Outside a check it does nothing. Refuses the
     * read of a static field that code outside a check has used, see {@link OutsideStatics}, and of a field that is
     * state of an enum, see {@link JmcRefusal#enumFieldRead}.
     *
     * @param value what the call returned, boxed if primitive
     * @param field the field
     * @param object the object the call got; not used if the field is static
     * @return the value that the read takes, of the class of {@code value} if that is a primitive one
     */
    public static Object afterRead(Object value, Field field, Object object) {
        if (!JmcRefusal.inACheck()) {
            return value;
        }
        JmcRefusal.enumFieldRead(field, value);
        if (Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive()) {
            // Also for a final field, as with a field instruction: a set-up can have changed the object.
            OutsideStatics.read(value, owner(field), field.getName());
        }
        if (Modifier.isFinal(field.getModifiers())) {
            if (Modifier.isStatic(field.getModifiers())) {
                StaticInitOrder.randomNumbersUsed(
                        owner(field), field.getName(), field.getType().descriptorString(), false);
            }
            return value;
        }
        JmcRuntimeUtils.readEventWithoutYield(
                Modifier.isStatic(field.getModifiers()) ? null : object,
                owner(field),
                field.getName(),
                field.getType().descriptorString());
        Object taken = JmcRuntimeUtils.yieldRead(value);
        // getLong reads an int field too
        return field.getType().isPrimitive() && taken != null && taken.getClass() != value.getClass()
                ? converted(taken, MethodType.methodType(value.getClass()).unwrap().returnType())
                : taken;
    }

    /**
     * Whether the event of a write has to come while the field still has its old value, as with a field
     * instruction: a strategy can take the first value of the field from memory then. The event of a
     * write to a static field follows the write.
     *
     * @param field the field; {@code null} is left to the call that follows
     * @return whether the agent's code calls {@link #beforeWrite} and not {@link #afterWrite}
     */
    public static boolean reportsBefore(Field field) {
        return field != null
                && (field.getModifiers() & (Modifier.STATIC | Modifier.FINAL)) == 0
                && JmcRefusal.inACheck();
    }

    /**
     * Reports the write of a field of an object, without a yield. Refuses the write of a field of an enum.
     *
     * @param field the field
     * @param object the object
     * @param value the value the call gets, boxed if primitive
     */
    public static void beforeWrite(Field field, Object object, Object value) {
        JmcRefusal.enumFieldWritten(field);
        report(field, object, value);
    }

    /**
     * Refuses the use of the handle as {@link #beforeInvoke} does, or makes the call.
     *
     * @param handle the handle
     * @param arguments its arguments
     * @return what the handle returns
     * @throws Throwable what the handle throws
     */
    public static Object invokeWithArguments(MethodHandle handle, Object[] arguments) throws Throwable {
        beforeInvoke(handle, "java.lang.invoke.MethodHandle.invokeWithArguments(Object[])");
        return handle.invokeWithArguments(arguments);
    }

    /**
     * Refuses the use of the handle as {@link #beforeInvoke} does, or makes the call.
     *
     * @param handle the handle
     * @param arguments its arguments
     * @return what the handle returns
     * @throws Throwable what the handle throws
     */
    public static Object invokeWithArguments(MethodHandle handle, List<?> arguments) throws Throwable {
        beforeInvoke(handle, "java.lang.invoke.MethodHandle.invokeWithArguments(List)");
        return handle.invokeWithArguments(arguments);
    }

    /**
     * Reports the write of a static field, and yields. Outside a check it does nothing. Refuses the write of a final field, which
     * reflection can do after {@code setAccessible}, and of a field of an enum.
     *
     * @param field the field
     * @param object the object the call got; not used if the field is static
     * @param value the value the call got, boxed if primitive
     */
    public static void afterWrite(Field field, Object object, Object value) {
        if (!JmcRefusal.inACheck()) {
            return;
        }
        JmcRefusal.enumFieldWritten(field);
        if (Modifier.isFinal(field.getModifiers())) {
            // reads of final fields are no events
            JmcRefusal.refuse(
                    "a write to the final field "
                            + field.getDeclaringClass().getName() + "." + field.getName() + " by reflection");
        }
        report(field, object, value);
        JmcRuntime.yield();
    }

    private static void report(Field field, Object object, Object value) {
        JmcRuntimeUtils.writeEventWithoutYield(
                Modifier.isStatic(field.getModifiers()) ? null : object,
                field.getType().isPrimitive() ? converted(value, field.getType()) : value,
                owner(field),
                field.getName(),
                field.getType().descriptorString());
    }

    /** Whether a method of the JDK can itself read or write a field or an array element, given by its caller. */
    private static boolean reachesField(String owner, String name) {
        return switch (owner) {
            // a fence touches no field; libraries call it by a handle, to run on older versions of Java too
            case "Ljava/lang/invoke/VarHandle;" -> !name.endsWith("Fence");
            case "Lsun/misc/Unsafe;", "Ljdk/internal/misc/Unsafe;" -> !HARMLESS_IN_UNSAFE.contains(name);
            case "Ljava/lang/invoke/MethodHandle;" -> name.startsWith("invoke");
            case "Ljava/lang/reflect/Array;" -> !name.equals("newInstance") && !name.equals("getLength");
            case "Ljava/lang/reflect/Field;" ->
                    (name.startsWith("get") || name.startsWith("set")) && VALUES.contains(name.substring(3));
            // for example the handles of MethodHandles.arrayElementGetter, which the JDK gives as direct ones
            default ->
                    owner.startsWith("Ljava/lang/invoke/MethodHandleImpl") && !name.startsWith("length");
        };
    }

    private static String owner(Field field) {
        return field.getDeclaringClass().getName().replace('.', '/');
    }

    /** Widens a boxed value to a primitive type, as reflection does. */
    private static Object converted(Object value, Class<?> type) {
        Object one = Array.newInstance(type, 1);
        Array.set(one, 0, value);
        return Array.get(one, 0);
    }

    /**
     * Refuses the use of a method handle, unless it is a direct one to a method or a constructor. What a
     * handle does that was made from others cannot be asked.
     *
     * @param handle the handle; {@code null} is left to the call that follows
     * @param name the call, as the refusal names it
     */
    public static void beforeInvoke(MethodHandle handle, String name) {
        if (handle == null || !JmcRefusal.inACheck()) {
            return;
        }
        Optional<MethodHandleDesc> described = handle.describeConstable();
        if (described.isEmpty() || !(described.get() instanceof DirectMethodHandleDesc direct)) {
            JmcRefusal.refuse(name + " on a handle that is not a direct one to a method");
            return;
        }
        switch (direct.kind()) {
            case GETTER, SETTER, STATIC_GETTER, STATIC_SETTER -> JmcRefusal.refuse(name + " on a handle to a field");
            default -> {
                if (reachesField(direct.owner().descriptorString(), direct.methodName())) {
                    JmcRefusal.refuse(name + " on a handle to a method of " + direct.owner().displayName());
                }
            }
        }
    }
}
