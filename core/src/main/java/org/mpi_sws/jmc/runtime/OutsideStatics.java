package org.mpi_sws.jmc.runtime;

import java.lang.invoke.VarHandle;
import java.lang.ref.WeakReference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Static fields that instrumented code uses outside a check and the program in it.
 *
 * <p>Every execution begins with the static initializers of the classes that were initialized before.
 * A value that code outside a check has written is then gone, and an object that it has read from a static
 * field is no longer the one in the field: a set-up that registers a listener in a static list, say, would
 * be lost without a word. So the check is refused when the program reads
 *
 * <ul>
 *   <li>a field that code outside a check has written,
 *   <li>a field whose object such code has read, unless the object cannot change, or
 *   <li>another field of that class with an object that can change: the initializer can have made it
 *       from the first one, as a view of a list is.
 * </ul>
 *
 * <p>What an initializer does that runs again itself does not count. Only accesses in instrumented code
 * are seen; if the agent manages static initialization, also those by {@link Field} and in the classes that
 * get no other instrumentation. Not seen: an initializer that puts such an object into a static field of another class, or that
 * fails after it has written one, and the identity of an object that cannot change.
 */
public final class OutsideStatics {

    private static final StackWalker WALKER =
            StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE);

    /** What code outside a check has done with the static fields of a class. */
    private static final class Use {
        private final Set<String> written = ConcurrentHashMap.newKeySet();
        /** Fields written by reflection, which is told before the write; no later write takes that back. */
        private final Set<String> writtenByReflection = ConcurrentHashMap.newKeySet();
        /** Fields with an object that was read and can change. */
        private final Set<String> read = ConcurrentHashMap.newKeySet();
    }

    /** By the class that declares the fields. */
    private static final Map<Class<?>, Use> USED = new ConcurrentHashMap<>();

    /** The classes that declare the fields, by the class named at an access and the name of the field. */
    private static final Map<String, Map<String, Class<?>>> DECLARING = new ConcurrentHashMap<>();

    /** Whether {@link #USED} has an entry; most programs have none. */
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
        if (JmcRuntime.isUncontrolled()) {
            // Of a check that is refused already: neither a set-up nor a part of the check.
            return;
        }
        if (!JmcRuntime.isBetweenExecutions()) {
            readInCheck(value, owner, name);
        } else if (value != null && !isRead(owner, name) && canChange(value, owner, name)) {
            Use use = use(owner, name);
            if (use != null) {
                use.read.add(name);
            }
        }
    }

    /**
     * Called for a read of a static field that holds a primitive value.
     *
     * @param owner the class named at the access, with slashes
     * @param name the name of the field
     */
    public static void readPrimitive(String owner, String name) {
        if (used && !JmcRuntime.isUncontrolled() && !JmcRuntime.isBetweenExecutions()) {
            readInCheck(null, owner, name);
        }
    }

    /**
     * Called after a write of a static field. A write of the value that every execution begins with loses
     * nothing.
     *
     * @param owner the class named at the access, with slashes
     * @param name the name of the field
     */
    public static void written(String owner, String name) {
        if (JmcRuntime.isUncontrolled()) {
            return;
        }
        if (JmcRuntime.isBetweenExecutions()) {
            Use use = use(owner, name);
            if (use != null) {
                // Of two threads that write, the one that comes here last sees the last value.
                synchronized (use) {
                    if (hasValueOfEveryExecution(declaring(owner, name), name)) {
                        use.written.remove(name);
                    } else {
                        use.written.add(name);
                    }
                }
            }
        }
    }

    /**
     * Called before a read by reflection, when the agent manages static initialization.
     *
     * @param field a static field
     */
    static void read(Field field) {
        if (JmcRuntime.isUncontrolled()) {
            return;
        }
        Class<?> declaring = field.getDeclaringClass();
        String name = field.getName();
        if (!JmcRuntime.isBetweenExecutions()) {
            if (used) {
                readInCheck(valueOf(field), declaring, name);
            }
        } else if (!field.isSynthetic()) {
            Object value = valueOf(field);
            if (value != null && canChange(value, declaring.getName(), name) && !runsAgain()) {
                USED.computeIfAbsent(declaring, c -> new Use()).read.add(name);
                used = true;
            }
        }
    }

    /** The object in the field, {@code null} for a primitive one; if it cannot be read, one that can change. */
    private static Object valueOf(Field field) {
        if (field.getType().isPrimitive()) {
            return null;
        }
        try {
            // Not the object of the program, whose access checks stay as they are.
            Field own = field.getDeclaringClass().getDeclaredField(field.getName());
            own.setAccessible(true);
            return own.get(null);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return new Object();
        }
    }

    /**
     * Called before a write by reflection, when the agent manages static initialization.
     *
     * @param field a static field
     */
    static void written(Field field) {
        if (JmcRuntime.isUncontrolled()) {
            return;
        }
        Class<?> declaring = field.getDeclaringClass();
        if (JmcRuntime.isBetweenExecutions() && !field.isSynthetic() && !runsAgain()) {
            USED.computeIfAbsent(declaring, c -> new Use())
                    .writtenByReflection
                    .add(field.getName());
            used = true;
        }
    }

    /**
     * Whether the field has its default value and no static initializer of its class runs that could set
     * another one. A field that is not final and has a constant in the class file, which javac does not
     * write, is taken for one without.
     */
    private static boolean hasValueOfEveryExecution(Class<?> declaring, String name) {
        if (!StaticInit.setsDefaults(declaring, name)) {
            return false;
        }
        try {
            Field field = declaring.getDeclaredField(name);
            field.setAccessible(true);
            Object value = field.get(null);
            return field.getType().isPrimitive()
                    ? value.equals(Array.get(Array.newInstance(field.getType(), 1), 0))
                    : value == null;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return false;
        }
    }

    private static boolean isRead(String owner, String name) {
        Class<?> declaring = used ? declaring(owner, name) : null;
        Use use = declaring == null ? null : USED.get(declaring);
        return use != null && use.read.contains(name);
    }

    private static void readInCheck(Object value, String owner, String name) {
        if (!used) {
            return;
        }
        readInCheck(value, declaring(owner, name), name);
    }

    private static void readInCheck(Object value, Class<?> declaring, String name) {
        Use use = declaring == null ? null : USED.get(declaring);
        // The fields of an interface are not set again, only its writes are reported again.
        if (use == null || declaring.isInterface()) {
            return;
        }
        String how;
        if (use.written.contains(name) || use.writtenByReflection.contains(name)) {
            how = ", which instrumented code outside a check has written";
        } else if (use.read.contains(name)) {
            how = ", which instrumented code outside a check has read";
        } else if (!use.read.isEmpty()
                && value != null
                && !isSynthetic(declaring, name)
                && canChange(value, declaring.getName(), name)) {
            how =
                    ", whose class has a field "
                            + use.read.iterator().next()
                            + " that instrumented code outside a check has read";
        } else {
            return;
        }
        // The second question is for an agent that manages static initialization.
        if ((JmcRuntimeUtils.isRegisteredWithStaticInitializer(declaring.getName())
                        || StaticInit.setsAgain(declaring, name))
                && !inInitializerOf(declaring)) {
            JmcRefusal.refuse(
                    "the static field "
                            + declaring.getName()
                            + "."
                            + name
                            + how
                            + ": every execution sets it again; move that code into the check (a set-up,"
                            + " or an assertion after an earlier check)");
        }
    }

    /** The entry of the class, or {@code null} if the access does not count. */
    private static Use use(String owner, String name) {
        Class<?> declaring = declaring(owner, name);
        if (declaring == null || isSynthetic(declaring, name) || runsAgain()) {
            return null;
        }
        Use use = USED.computeIfAbsent(declaring, c -> new Use());
        used = true;
        return use;
    }

    /**
     * Whether the caller runs in a static initializer that every execution runs again. The innermost
     * initializer decides: one that runs again does not run an enum's a second time, for example. The agent
     * moves the body of an initializer that runs again into a method of the class; that of an enum, an
     * interface or a class that is not instrumented stays in {@code <clinit>} or runs once.
     */
    private static boolean runsAgain() {
        return WALKER.walk(
                frames ->
                        frames.filter(f -> isInitializer(f.getMethodName()))
                                .findFirst()
                                .map(OutsideStatics::runsAgain)
                                .orElse(false));
    }

    /** Whether every execution runs the initializer of this frame again. */
    static boolean runsAgain(StackWalker.StackFrame initializer) {
        return !initializer.getMethodName().equals("<clinit>") && !initializer.getDeclaringClass().isInterface();
    }

    static boolean isInitializer(String method) {
        return method.equals("<clinit>")
                || method.startsWith("$staticInit")
                || method.startsWith("$jmc$staticInit");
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
                                                                .equals("$staticInitExplicit")
                                                        || f.getMethodName()
                                                                .equals(
                                                                        JmcClassMetadata
                                                                                .STATIC_INIT_BODY_NAME))));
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
        Map<String, Class<?>> known = DECLARING.computeIfAbsent(owner, o -> new ConcurrentHashMap<>());
        Class<?> declaring = known.get(name);
        if (declaring == null) {
            declaring = find(owner, name);
            if (declaring != null) {
                known.put(name, declaring);
            }
        }
        return declaring;
    }

    private static Class<?> find(String owner, String name) {
        ClassLoader loader =
                WALKER.walk(
                        frames ->
                                frames.map(StackWalker.StackFrame::getDeclaringClass)
                                        .filter(
                                                c ->
                                                        c != OutsideStatics.class
                                                                && c != JmcRuntimeUtils.class
                                                                && c != JmcFieldAccess.class)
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

    /** Classes of the JDK whose objects do not change; no subclass counts. */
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
                    "java.util.regex.Pattern",
                    "scala.math.BigDecimal",
                    "scala.math.BigInt");

    /**
     * Collections of Scala that do not change once they are made, although some fields are not final. Not
     * {@code ArraySeq}, which can have the array of somebody else, nor what is computed when it is used. A
     * {@code Vector} made from a small {@code ArraySeq} can share that array; it passes.
     */
    private static final Pattern SCALA_COLLECTIONS =
            Pattern.compile(
                    "scala\\.collection\\.immutable\\.(?!.*(Builder|Iterator))("
                            + "\\$colon\\$colon|Nil\\$|Vector\\d*\\$?|(Hash|List|Tree)(Map|Set)(\\$.*)?|(Map|Set)\\$.*"
                            + "|(BitmapIndexed|HashCollision)(Map|Set)Node|RedBlackTree\\$.*|Queue(\\$.*)?)");

    /** Loggers: what a program changes in them, such as a level, is no part of what it computes. */
    private static final Set<String> LOGGERS =
            Set.of(
                    "java.lang.System$Logger",
                    "java.util.logging.Logger",
                    "org.apache.commons.logging.Log",
                    "org.apache.log4j.Category",
                    "org.apache.logging.log4j.Logger",
                    "org.slf4j.Logger");

    /** Objects that are looked at from one object; a larger structure counts as one that can change. */
    private static final int MOST_OBJECTS = 10_000;

    /** The last object without a change in it, by the class named at an access and the name of the field. */
    private static final Map<String, Map<String, WeakReference<Object>>> FIXED =
            new ConcurrentHashMap<>();

    /** As {@link #canChange(Object)}, but looks at the same object of a field only once. */
    private static boolean canChange(Object value, String owner, String name) {
        Map<String, WeakReference<Object>> known =
                FIXED.computeIfAbsent(owner, o -> new ConcurrentHashMap<>());
        WeakReference<Object> last = known.get(name);
        if (last != null && last.get() == value) {
            return false;
        }
        if (canChange(value)) {
            return true;
        }
        known.put(name, new WeakReference<>(value));
        return false;
    }

    /** Whether something that can be reached from the object can change; {@code true} if in doubt. */
    private static boolean canChange(Object object) {
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        Deque<Object> open = new ArrayDeque<>();
        open.add(object);
        try {
            while (!open.isEmpty()) {
                Object next = open.pop();
                if (seen.add(next) && (seen.size() > MOST_OBJECTS || !isFixed(next, open))) {
                    return true;
                }
            }
            return false;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return true;
        }
    }

    /** Whether the object itself is fixed; adds the objects that it refers to. */
    private static boolean isFixed(Object value, Deque<Object> references)
            throws ReflectiveOperationException {
        Class<?> type = value.getClass();
        String name = type.getName();
        if (value instanceof Enum
                || isFixedHandle(value, name)
                || VALUES.contains(name)
                || isLogger(type)) {
            return true;
        }
        if (name.startsWith("java.util.ImmutableCollections$")) {
            // List.of and the like
            if (value instanceof Map<?, ?> map) {
                addAll(map.keySet(), references);
                addAll(map.values(), references);
            } else {
                addAll((Collection<?>) value, references);
            }
            return true;
        }
        // Object and an empty array count as changeable: they serve as locks and as marks, by their identity.
        if (type.isArray()) {
            return false;
        }
        if (name.startsWith("java.")) {
            return type.getPackageName().equals("java.time") && !(value instanceof Clock);
        }
        boolean ofScala = SCALA_COLLECTIONS.matcher(name).matches();
        for (Class<?> c = type; c != Object.class; c = c.getSuperclass()) {
            if (c.getName().startsWith("java.") && c != Record.class) {
                return false;
            }
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                if (!ofScala && !Modifier.isFinal(field.getModifiers())) {
                    return false;
                }
                if (!field.getType().isPrimitive()) {
                    field.setAccessible(true);
                    Object reference = field.get(value);
                    if (ofScala) {
                        addElements(levels(name, field), reference, references);
                    } else if (reference != null) {
                        references.add(reference);
                    }
                }
            }
        }
        return true;
    }

    /**
     * Whether it is a handle that leads to no object: one that is bound to an object does, and one for a
     * static field leads to that field, whose writes through it are not seen.
     */
    private static boolean isFixedHandle(Object value, String name) {
        if (value instanceof VarHandle handle) {
            return !handle.coordinateTypes().isEmpty()
                    && !name.equals("java.lang.invoke.IndirectVarHandle");
        }
        return name.startsWith("java.lang.invoke.DirectMethodHandle")
                && !name.endsWith("$StaticAccessor");
    }

    /**
     * Adds the elements of the arrays that a collection of Scala consists of. An array below its own
     * levels is an element.
     */
    private static void addElements(int levels, Object reference, Deque<Object> references) {
        if (reference == null) {
            return;
        }
        if (levels == 0) {
            references.add(reference);
        } else if (reference instanceof Object[] array) {
            for (Object element : array) {
                addElements(levels - 1, element, references);
            }
        }
    }

    /** How many levels of arrays in the field are the collection's own. */
    private static int levels(String collection, Field field) {
        String name = field.getName();
        if (collection.equals("scala.collection.immutable.Vector")
                && name.length() == 8
                && name.startsWith("display")) {
            // Scala 2.12 declares all of display0 to display5 as Object[].
            return name.charAt(7) - '0' + 1;
        }
        int levels = 0;
        for (Class<?> type = field.getType(); type.isArray(); type = type.getComponentType()) {
            levels++;
        }
        return levels;
    }

    /** Adds all but {@code null}, which the list of {@code Stream.toList} can contain. */
    private static void addAll(Collection<?> objects, Deque<Object> references) {
        for (Object object : objects) {
            if (object != null) {
                references.add(object);
            }
        }
    }

    static boolean isLogger(Class<?> type) {
        if (type == null) {
            return false;
        }
        if (LOGGERS.contains(type.getName()) || isLogger(type.getSuperclass())) {
            return true;
        }
        for (Class<?> parent : type.getInterfaces()) {
            if (isLogger(parent)) {
                return true;
            }
        }
        return false;
    }
}
