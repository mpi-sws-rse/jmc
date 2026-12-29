package org.mpi_sws.jmc.runtime;

import java.lang.constant.MethodHandleDesc;
import java.lang.constant.DirectMethodHandleDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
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

    private JmcFieldAccess() {}

    /**
     * Reports the read of a field that is not final, and yields. Outside a check it does nothing.
     *
     * @param value what the call returned, boxed if primitive
     * @param field the field
     * @param object the object the call got; not used if the field is static
     * @return the value that the read takes, of the class of {@code value} if that is a primitive one
     */
    public static Object afterRead(Object value, Field field, Object object) {
        if (Modifier.isFinal(field.getModifiers()) || !JmcRefusal.inACheck()) {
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
     * Reports the write of a field, and yields. Outside a check it does nothing. Refuses the write of a final field, which
     * reflection can do after {@code setAccessible}.
     *
     * @param field the field
     * @param object the object the call got; not used if the field is static
     * @param value the value the call got, boxed if primitive
     */
    public static void afterWrite(Field field, Object object, Object value) {
        if (!JmcRefusal.inACheck()) {
            return;
        }
        if (Modifier.isFinal(field.getModifiers())) {
            // reads of final fields are no events
            JmcRefusal.refuse(
                    "a write to the final field "
                            + field.getDeclaringClass().getName() + "." + field.getName() + " by reflection");
        }
        JmcRuntimeUtils.writeEventWithoutYield(
                Modifier.isStatic(field.getModifiers()) ? null : object,
                field.getType().isPrimitive() ? converted(value, field.getType()) : value,
                owner(field),
                field.getName(),
                field.getType().descriptorString());
        JmcRuntime.yield();
    }

    /** Whether a method of the JDK can itself read or write a field or an array element, given by its caller. */
    private static boolean reachesField(String owner, String name) {
        return switch (owner) {
            // a fence touches no field; libraries call it by a handle, to run on older versions of Java too
            case "Ljava/lang/invoke/VarHandle;" -> !name.endsWith("Fence");
            case "Lsun/misc/Unsafe;", "Ljdk/internal/misc/Unsafe;" ->
                    !name.endsWith("Fence") && !name.equals("allocateInstance");
            case "Ljava/lang/invoke/MethodHandle;" -> name.startsWith("invoke");
            case "Ljava/lang/reflect/Array;" -> !name.equals("newInstance") && !name.equals("getLength");
            case "Ljava/lang/reflect/Field;" ->
                    (name.startsWith("get") || name.startsWith("set")) && VALUES.contains(name.substring(3));
            default -> false;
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
