package org.mpi_sws.jmc.runtime;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Static fields that instrumented code uses outside a check and the program in it.
 *
 * <p>Every execution begins with the static initializers of the classes that were initialized before.
 * A value that code outside a check has written is then gone, and an object that it has read from a static
 * field is no longer the one in the field: a set-up that registers a listener in a static list, say, would
 * be lost without a word. So the check is refused when the program reads
 *
 * <ul>
 *   <li>a field that code outside a check has written, or
 *   <li>a field whose object such code has read, unless the object cannot change or is still the one in
 *       the field, as a logger is.
 * </ul>
 *
 * <p>What an initializer does that runs again itself does not count. Only accesses in instrumented code
 * are seen.
 */
public final class OutsideStatics {

    private static final StackWalker WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** What code outside a check has done with a field. */
    private static final class Use {
        private volatile boolean written;
        /** An object that was read and can change, or {@code null}. */
        private volatile Object read;
    }

    /** By the class that declares the field and its name. */
    private static final Map<Class<?>, Map<String, Use>> USED = new ConcurrentHashMap<>();

    /** The names of the fields in {@link #USED}; most programs have none. */
    private static final Set<String> NAMES = ConcurrentHashMap.newKeySet();

    private static volatile boolean used;

    private OutsideStatics() {}

    /**
     * Called by the agent after a read of a static field that holds a reference.
     *
     * @param value the object that was read
     * @param owner the class named at the access, with slashes
     * @param name the name of the field
     */
    public static void read(Object value, String owner, String name) {
        if (!JmcRuntime.isOutside()) {
            readInCheck(value, owner, name);
        } else if (!isUnchangeable(value, Collections.newSetFromMap(new IdentityHashMap<>()))) {
            Use use = use(owner, name);
            if (use != null && use.read == null) {
                use.read = value;
            }
        }
    }

    /** Called for a read of a static field that holds a primitive value. */
    static void readPrimitive(String owner, String name) {
        if (used && !JmcRuntime.isOutside()) {
            readInCheck(null, owner, name);
        }
    }

    /** Called after a write of a static field. */
    static void written(String owner, String name) {
        if (JmcRuntime.isOutside()) {
            Use use = use(owner, name);
            if (use != null) {
                use.written = true;
            }
        }
    }

    private static void readInCheck(Object value, String owner, String name) {
        if (!used || !NAMES.contains(name)) {
            return;
        }
        Class<?> declaring = declaring(owner, name);
        Use use = USED.getOrDefault(declaring, Map.of()).get(name);
        if (use == null
                || !use.written && (use.read == null || use.read == value)
                || !JmcRuntimeUtils.isRegisteredWithStaticInitializer(declaring.getName())
                || inInitializerOf(declaring)) {
            return;
        }
        JmcRefusal.refuse(
                "the static field "
                        + declaring.getName()
                        + "."
                        + name
                        + ", which instrumented code outside a check has "
                        + (use.written ? "written" : "read")
                        + ": every execution sets it again; move that code into the check");
    }

    /** The entry of the field, or {@code null} if the access does not count. */
    private static Use use(String owner, String name) {
        Class<?> declaring = declaring(owner, name);
        if (declaring == null || isSynthetic(declaring, name) || runsAgain()) {
            return null;
        }
        Use use =
                USED.computeIfAbsent(declaring, c -> new ConcurrentHashMap<>())
                        .computeIfAbsent(name, n -> new Use());
        NAMES.add(name);
        used = true;
        return use;
    }

    /** Whether the caller runs in a static initializer that every execution runs again. */
    private static boolean runsAgain() {
        return WALKER.walk(
                frames ->
                        frames.anyMatch(
                                f ->
                                        f.getMethodName().equals("<clinit>")
                                                && JmcRuntimeUtils.isRegisteredWithStaticInitializer(
                                                        f.getDeclaringClass().getName())));
    }

    /** Whether the caller runs in the initializer of the class, which sets the field. */
    private static boolean inInitializerOf(Class<?> clazz) {
        return WALKER.walk(
                frames ->
                        frames.anyMatch(
                                f ->
                                        f.getDeclaringClass() == clazz
                                                && (f.getMethodName().equals("<clinit>")
                                                        || f.getMethodName()
                                                                .equals("$staticInitExplicit"))));
    }

    /** The table of a switch over an enum, for instance, which nothing changes. */
    private static boolean isSynthetic(Class<?> declaring, String name) {
        try {
            return declaring.getDeclaredField(name).isSynthetic();
        } catch (ReflectiveOperationException | LinkageError e) {
            return false;
        }
    }

    /** The class that declares the field, or the one named at the access if that cannot be told. */
    private static Class<?> declaring(String owner, String name) {
        ClassLoader loader =
                WALKER.walk(
                        frames ->
                                frames.map(StackWalker.StackFrame::getDeclaringClass)
                                        .filter(
                                                c ->
                                                        c != OutsideStatics.class
                                                                && c != JmcRuntimeUtils.class)
                                        .findFirst()
                                        .map(Class::getClassLoader)
                                        .orElse(null));
        try {
            Class<?> named = Class.forName(owner.replace('/', '.'), false, loader);
            Class<?> found = declaring(named, name);
            return found == null ? named : found;
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Class<?> declaring(Class<?> clazz, String name) {
        if (clazz == null) {
            return null;
        }
        for (Field field : clazz.getDeclaredFields()) {
            if (field.getName().equals(name)) {
                return clazz;
            }
        }
        for (Class<?> parent : clazz.getInterfaces()) {
            Class<?> found = declaring(parent, name);
            if (found != null) {
                return found;
            }
        }
        return declaring(clazz.getSuperclass(), name);
    }

    /** Final classes of the JDK, or classes compared exactly, whose objects do not change. */
    private static final Set<String> VALUES =
            Set.of(
                    "java.lang.Boolean",
                    "java.lang.Byte",
                    "java.lang.Character",
                    "java.lang.Class",
                    "java.lang.Double",
                    "java.lang.Float",
                    "java.lang.Integer",
                    "java.lang.Long",
                    "java.lang.Short",
                    "java.lang.String",
                    "java.math.BigDecimal",
                    "java.math.BigInteger",
                    "java.net.URI",
                    "java.util.Locale",
                    "java.util.UUID",
                    "java.util.regex.Pattern");

    /** Whether nothing that can be reached from the object can change; {@code false} if in doubt. */
    private static boolean isUnchangeable(Object value, Set<Object> visited) {
        if (value == null || value instanceof Enum || !visited.add(value)) {
            return true;
        }
        Class<?> type = value.getClass();
        if (type.isArray()) {
            return Array.getLength(value) == 0;
        }
        if (VALUES.contains(type.getName())
                || type.getPackageName().equals("java.time") && !(value instanceof Clock)) {
            return true;
        }
        if (type.getName().startsWith("java.util.ImmutableCollections$")) {
            // List.of and the like
            if (value instanceof Map<?, ?> map) {
                return areUnchangeable(map.keySet(), visited) && areUnchangeable(map.values(), visited);
            }
            return areUnchangeable((Collection<?>) value, visited);
        }
        try {
            for (Class<?> c = type; c != Object.class; c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    if (!Modifier.isFinal(field.getModifiers())) {
                        return false;
                    }
                    if (!field.getType().isPrimitive()) {
                        field.setAccessible(true);
                        if (!isUnchangeable(field.get(value), visited)) {
                            return false;
                        }
                    }
                }
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            // a class of a module that does not open its fields
            return false;
        }
    }

    private static boolean areUnchangeable(Collection<?> values, Set<Object> visited) {
        for (Object value : values) {
            if (!isUnchangeable(value, visited)) {
                return false;
            }
        }
        return true;
    }
}
