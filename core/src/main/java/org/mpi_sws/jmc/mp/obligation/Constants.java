package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tells the read of a constant from other reads. The agent reports the read of a final field if another class declares
 * it, also of {@link State#ERR}, of a constant of the program and of the constants of an enum. Such a read gives the
 * same value in each call, so it is no hidden input of a process.
 *
 * <p>A field is a constant if it is final and its type has only immutable objects: so not a final array, collection or
 * atomic variable. Whatever cannot be found out counts as no constant.
 *
 * <p>The agent removes {@code final} from the static fields of the classes that it rewrites, so these are no constants.
 * Constants belong in a class with {@link org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation}, or are given to the
 * state machine as objects.
 */
final class Constants {

    private static final Set<Class<?>> IMMUTABLE = Set.of(String.class, Boolean.class, Character.class, Byte.class,
            Short.class, Integer.class, Long.class, Float.class, Double.class, State.class, Value.class,
            Operation.class, SymInt.class, SymBool.class);

    /** By the field and the loader of the code that reads it. */
    private static final Map<String, Boolean> KNOWN = new ConcurrentHashMap<>();

    private static final String SWITCH = "$SwitchMap$";
    private static final String SWITCH_HINT = " (the table that the compiler makes for a switch on an enum: compare"
            + " with the constants by if and else instead, or run without the agent)";

    private static final String ASSERT = ClassState.FLAG;
    private static final String ASSERT_HINT = " (the flag that the compiler makes for assert: use JmcAssert.check, or"
            + " run without the agent)";

    private Constants() {}

    /**
     * Whether an event is the read of a constant.
     *
     * @param event the event
     * @return whether it is; {@code false} in doubt
     */
    static boolean isRead(JmcRuntimeEvent event) {
        if (event.getType() != JmcRuntimeEvent.Type.READ_EVENT) {
            return false;
        }
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        String owner = event.getParam("owner");
        String name = event.getParam("name");
        String descriptor = event.getParam("descriptor");
        return KNOWN.computeIfAbsent(System.identityHashCode(loader) + " " + field(event) + " " + descriptor, k -> {
            try {
                Field f = find(Class.forName(owner.replace('/', '.'), false, loader), name, descriptor);
                return f != null && Modifier.isFinal(f.getModifiers()) && isImmutable(f.getType());
            } catch (ClassNotFoundException | LinkageError | RuntimeException e) {
                return false;
            }
        });
    }

    /**
     * Where an event was raised, for a message; to be called by the thread that raises it.
     *
     * @param event the event
     * @return the field of a read or write, or the class whose static initialiser begins; otherwise nothing
     */
    static String place(JmcRuntimeEvent event) {
        return switch (event.getType()) {
            case READ_EVENT, WRITE_EVENT -> " at the field " + field(event);
            case START_STATIC_INIT_EVENT -> StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(
                    frames -> frames.filter(f -> f.getMethodName().startsWith("$staticInit")).findFirst()
                            .map(f -> " at the first use of the class " + f.getClassName() + Arrays.stream(
                                    f.getDeclaringClass().getDeclaredFields()).map(x -> hint(x.getName()))
                                    .filter(h -> !h.isEmpty()).findFirst().orElse("")).orElse(""));
            default -> "";
        };
    }

    private static String field(JmcRuntimeEvent event) {
        return String.valueOf((Object) event.getParam("owner")).replace('/', '.') + "." + event.getParam("name")
                + hint(String.valueOf((Object) event.getParam("name")));
    }

    /** What to do instead, for a field that the compiler makes. */
    private static String hint(String field) {
        return field.startsWith(SWITCH) ? SWITCH_HINT : field.equals(ASSERT) ? ASSERT_HINT : "";
    }

    private static boolean isImmutable(Class<?> type) {
        if (type.isPrimitive() || IMMUTABLE.contains(type)) {
            return true;
        }
        // An enum whose constants have bodies is not final.
        return type.isEnum() && Modifier.isFinal(type.getModifiers()) && Arrays.stream(type.getDeclaredFields())
                .filter(f -> !Modifier.isStatic(f.getModifiers()))
                .allMatch(f -> Modifier.isFinal(f.getModifiers())
                        && (f.getType().isPrimitive() || IMMUTABLE.contains(f.getType())));
    }

    /** The order of the JVM: the class, its interfaces, its superclass. */
    private static Field find(Class<?> c, String name, String descriptor) {
        if (c == null) {
            return null;
        }
        for (Field f : c.getDeclaredFields()) {
            if (f.getName().equals(name) && f.getType().descriptorString().equals(descriptor)) {
                return f;
            }
        }
        for (Class<?> i : c.getInterfaces()) {
            Field f = find(i, name, descriptor);
            if (f != null) {
                return f;
            }
        }
        return find(c.getSuperclass(), name, descriptor);
    }
}
