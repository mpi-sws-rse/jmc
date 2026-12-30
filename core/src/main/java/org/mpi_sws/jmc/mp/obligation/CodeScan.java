package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.security.CodeSource;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Looks, before any run, for calls in the code of the processes that are not known to be functions of their arguments.
 * A call counts if the code can reach it, whether or not a run does.
 *
 * <p>Looked at are all methods of the class of each {@link StateMachine} and of its superclasses, and from there each
 * method that can be called: directly, through a lambda or method reference, by dynamic binding on any class of which
 * the code or the state machine has an object, or by the JDK or JMC on such an object. The objects are those that the
 * code makes and those that the state machine holds in its fields, directly or through others. For a lambda that the
 * state machine holds, these are all lambdas for the same interface in the class that made it.
 *
 * <p>Of the JDK, which are the classes of the bootstrap and the platform loader, only what {@link JdkFunctions} lists
 * may be used, and of JMC, which are the packages {@code org.mpi_sws.jmc} from the same place as this class, the
 * members that it lists. The code of all other classes is looked at; if it cannot be read, the program is refused.
 */
final class CodeScan {

    /** Ends the scan with the reason to refuse the program. */
    private static final class Refused extends Exception {
        private static final long serialVersionUID = 1L;

        Refused(String why) {
            super(why, null, false, false);
        }
    }

    private static final ClassValue<Object> CODE = new ClassValue<>() {
        @Override
        protected Object computeValue(Class<?> c) {
            try {
                return ClassCode.of(c);
            } catch (IOException e) {
                return String.valueOf(e.getMessage());
            }
        }
    };

    private static final String HASH_CODE = "hashCode()I";
    private static final String TO_STRING = "toString()Ljava/lang/String;";

    /** Classes of the JDK of which a state machine may hold objects: collections, by name, and values. */
    private static final Set<String> COLLECTIONS = Set.of("java.util.ArrayList", "java.util.ArrayDeque",
            "java.util.LinkedHashMap", "java.util.LinkedHashSet", "java.util.Arrays$ArrayList",
            "java.util.ImmutableCollections$ListN", "java.util.ImmutableCollections$List12",
            "java.util.Collections$EmptyList", "java.util.Collections$SingletonList",
            "java.util.TreeMap");
    private static final Set<Class<?>> VALUES = Set.of(String.class, Boolean.class, Character.class, Byte.class,
            Short.class, Integer.class, Long.class, Float.class, Double.class, java.math.BigInteger.class,
            java.math.BigDecimal.class, Class.class);
    /** Classes of JMC of which a state machine may hold objects. */
    private static final Set<Class<?>> TERMS = Set.of(State.class, Value.class, Operation.Send.class,
            Operation.Receive.class, Operation.Choose.class, Operation.Stop.class, SymInt.class, SymBool.class);

    /** The classes of which there is an object. */
    private final Set<Class<?>> made = new LinkedHashSet<>();
    /** The name and descriptor of each method that is called with dynamic binding. */
    private final Set<String> called = new LinkedHashSet<>();
    /** Where the code gets a collection that calls {@code equals} by itself, and a class with one of its own. */
    private String collection;
    private String ownEquals;
    /** The classes of the program with a static initialiser that the code can cause to run. */
    private final Set<Class<?>> initialisers = new LinkedHashSet<>();
    /** The classes that have an {@code assert}. */
    private final Set<Class<?>> asserting = new LinkedHashSet<>();
    /** Whether to stop at the first reason to refuse. If not, the scan only finds {@link #initialisers}. */
    private final boolean strict;
    /** The names of the parameters of the templates, each with the name of its template before it. */
    private final Set<String> parameters;
    private String refusal;
    private final Set<List<Object>> seen = new HashSet<>();
    private final Deque<Reached> open = new ArrayDeque<>();
    private final Set<Object> objects = Collections.newSetFromMap(new IdentityHashMap<>());

    private record Reached(Class<?> owner, String method) {}

    private interface Step {
        void run() throws Refused, ClassNotFoundException;
    }

    /**
     * Scans the code of all processes.
     *
     * @param machines the code
     * @param parameters names that no variable of a held object may have
     * @param strict whether to refuse; {@code false} only for tests of what the runs find
     */
    CodeScan(Collection<StateMachine> machines, Set<String> parameters, boolean strict) {
        this.strict = strict;
        this.parameters = parameters;
        try {
            for (StateMachine m : machines) {
                object(m);
                for (Class<?> c = m.getClass(); c != null && !isOutside(c); c = c.getSuperclass()) {
                    Class<?> of = c;
                    step(() -> code(of).methods().keySet().forEach(method -> reach(of, method)));
                }
            }
            close();
            if (strict) {
                refuseCycle();
            }
            if (strict && collection != null && ownEquals != null) {
                refusal = "the code of a process can have a collection by " + collection + ", and an object with "
                        + ownEquals + " of its own; the collection can call that in an order that depends on the"
                        + " identity of objects";
            }
        } catch (Refused r) {
            refusal = r.getMessage();
        } catch (LinkageError | TypeNotPresentException | ClassNotFoundException e) {
            refusal = "the code of a process cannot be scanned: " + e;
        }
    }

    /** Finds the {@link #initialisers} that can run because this one does. */
    private CodeScan(Class<?> first) throws Refused, ClassNotFoundException {
        strict = false;
        parameters = Set.of();
        initialiser(first);
        close();
    }

    /**
     * Refuses two static initialisers of which each can cause the other to run: the one that begins first then sees
     * unset fields of the other, so the values depend on which class a process uses first. Without such a pair each
     * initialiser runs after all that it needs, in whatever order the classes are used.
     */
    private void refuseCycle() throws Refused, ClassNotFoundException {
        Map<Class<?>, Set<Class<?>>> needs = new LinkedHashMap<>();
        if (initialisers.size() > 1) {
            for (Class<?> c : initialisers) {
                needs.put(c, new CodeScan(c).initialisers);
            }
        }
        for (Class<?> a : needs.keySet()) {
            for (Class<?> b : needs.get(a)) {
                if (a != b && needs.getOrDefault(b, Set.of()).contains(a)) {
                    throw new Refused("the static initialisers of " + a.getName() + " and " + b.getName() + " depend on"
                            + " each other; the values depend on the order of first use");
                }
            }
        }
    }

    private void step(Step s) throws Refused, ClassNotFoundException {
        try {
            s.run();
        } catch (Refused | LinkageError | TypeNotPresentException | ClassNotFoundException e) {
            if (strict) {
                throw e;
            }
        }
    }

    /** Why the program is refused, or {@code null}. */
    String refusal() {
        return refusal;
    }

    /** Why an {@code assert} of the program was not checked in a run, or {@code null}. */
    String assertionsOff() {
        return asserting.stream().map(ClassState::assertionsOff).filter(why -> why != null).findFirst().orElse(null);
    }

    /** The classes of the program with a static initialiser. */
    Set<Class<?>> initialisers() {
        return Collections.unmodifiableSet(initialisers);
    }

    /** The classes that are not looked into. */
    private static boolean isOutside(Class<?> c) {
        return isOfTheJdk(c) || c.getName().startsWith("org.mpi_sws.jmc.") && place(c) != null
                && place(c).equals(place(CodeScan.class));
    }

    private static boolean isOfTheJdk(Class<?> c) {
        return c.getClassLoader() == null || c.getClassLoader() == ClassLoader.getPlatformClassLoader();
    }

    private static Object place(Class<?> c) {
        CodeSource source = c.getProtectionDomain().getCodeSource();
        return source == null || source.getLocation() == null ? null : source.getLocation().toString();
    }

    // ---------------------------------------------------------------- the methods

    private static ClassCode code(Class<?> c) throws Refused {
        Object code = CODE.get(c);
        if (code instanceof ClassCode read) {
            return read;
        }
        throw unreadable("the class " + c.getName() + ": " + code);
    }

    private static Refused unreadable(String what) {
        return new Refused("the code of a process cannot be scanned: " + what);
    }

    private void reach(Class<?> c, String method) {
        if (method.equals("<clinit>()V")) {
            initialisers.add(c);
        }
        if (seen.add(List.of(c, method))) {
            open.add(new Reached(c, method));
        }
    }

    /** Follows the references until nothing new is found. */
    private void close() throws Refused, ClassNotFoundException {
        int before = -1;
        while (!open.isEmpty() || before != seen.size()) {
            before = seen.size();
            while (!open.isEmpty()) {
                Reached r = open.remove();
                step(() -> follow(r, code(r.owner()).method(r.method())));
            }
            for (Class<?> c : List.copyOf(made)) {
                step(() -> bind(c));
            }
        }
    }

    /** The methods of a class of the program that can run by dynamic binding on its objects. */
    private void bind(Class<?> c) throws Refused {
        Set<String> outside = outsideMethods(c);
        for (Class<?> d : supertypes(c)) {
            if (!isOutside(d)) {
                code(d).methods().forEach((key, m) -> {
                    if (!m.isStatic() && !key.startsWith("<") && (called.contains(key) || outside.contains(key))) {
                        reach(d, key);
                    }
                });
            }
        }
    }

    private void follow(Reached from, ClassCode.Method m) throws Refused, ClassNotFoundException {
        String where = " in " + from.owner().getName() + "." + from.method().substring(0, from.method().indexOf('('));
        if (m.isNative()) {
            throw unreadable("the native method" + where);
        }
        for (ClassCode.Ref ref : m.refs()) {
            step(() -> look(ref, from.owner(), where));
        }
    }

    /** Looks at one reference of the code of a class. */
    private void look(ClassCode.Ref ref, Class<?> from, String where) throws Refused, ClassNotFoundException {
        if (ref.use() == ClassCode.Use.SAME) {
            // The constants of an enum are unique, so the result is that of a comparison by value.
            if (!Enum.class.isAssignableFrom(load(ref.owner(), from))) {
                throw new Refused("the code of a process compares two objects by identity" + where + ", and their types"
                        + " are not seen to be enums; use equals instead of == and !=");
            }
            return;
        }
        if (ref.use() == ClassCode.Use.HIDE) {
            throw new Refused("a finally" + where + " can end by return, break, continue or throw and so hide"
                    + " any error; this makes the result depend on the limits of stack and memory and on what this"
                    + " JVM did before");
        }
        if (ref.owner().startsWith("[")) {
            if (ref.use() == ClassCode.Use.CONCAT || ref.name().matches("hashCode|toString")) {
                throw notKnown("the hashCode or toString of an array", where);
            }
            return;
        }
        Class<?> owner = load(ref.owner(), from);
        if (ref.use() == ClassCode.Use.CATCH) {
            if (isOutside(owner) && !isOfTheJdk(owner)) {
                ofJmc(owner, null, null, where);
            }
            if (owner.isAssignableFrom(VirtualMachineError.class)
                    || VirtualMachineError.class.isAssignableFrom(owner)) {
                throw new Refused("a catch of " + owner.getName() + where + " makes the result depend on the limits"
                        + " of stack and memory");
            }
            if (owner.isAssignableFrom(NoClassDefFoundError.class) || owner == ExceptionInInitializerError.class) {
                throw new Refused("a catch of " + owner.getName() + where + " makes the result depend on what this"
                        + " JVM did before: a class whose static initialiser has failed once stays unusable");
            }
            return;
        }
        if (ref.use() == ClassCode.Use.ASSERT) {
            asserting.add(from);
            if (!owner.desiredAssertionStatus()) {
                throw new Refused("assertions are disabled for " + owner.getName() + ", so an assert" + where
                        + " would not be checked: run the JVM with -ea, or use JmcAssert.check");
            }
            String off = ClassState.assertionsOff(from);
            if (off != null) {
                throw new Refused(off);
            }
            return;
        }
        if (ref.use() == ClassCode.Use.CLASS || ref.use() == ClassCode.Use.TYPE) {
            // As if there were an object: whoever gets the class could initialise it and make one.
            if (!isOutside(owner)) {
                made(owner);
            } else if (ref.use() == ClassCode.Use.CLASS && !isOfTheJdk(owner)) {
                ofJmc(owner, null, null, where);
            }
            return;
        }
        if (isOutside(owner) && !isOfTheJdk(owner)) {
            ofJmc(owner, ref.use() == ClassCode.Use.CONCAT ? "toString" : ref.name(), ref.descriptor(), where);
            return;
        }
        String shown = ref.use() == ClassCode.Use.CONCAT || TO_STRING.equals(ref.name() + ref.descriptor())
                ? TO_STRING : HASH_CODE.equals(ref.name() + ref.descriptor()) ? HASH_CODE : null;
        if (shown != null && !hidesNoIdentity(owner, shown, new HashSet<>())) {
            throw notKnown(owner.getName() + "." + shown.substring(0, shown.indexOf('(')) + ", which can show the"
                    + " identity of an object,", where);
        }
        // The constructor is a reference of its own.
        if (ref.use() == ClassCode.Use.CONCAT || ref.use() == ClassCode.Use.NEW && isOfTheJdk(owner)) {
            return;
        }
        if (isOfTheJdk(owner)) {
            ofTheJdk(ref, where);
            return;
        }
        inherits(owner);
        switch (ref.use()) {
            case NEW -> made(owner);
            case VIRTUAL ->
            {
                called.add(ref.name() + ref.descriptor());
                resolve(owner, ref, where);
            }
            case SPECIAL, STATIC -> resolve(owner, ref, where);
            default -> { }
        }
        initialiser(owner);
    }

    private static Refused notKnown(String what, String where) {
        return new Refused("the code of a process can call " + what + where + ", which is not known to be a function of"
                + " its arguments");
    }

    private void ofTheJdk(ClassCode.Ref ref, String where) throws Refused {
        if (!JdkFunctions.isAllowed(ref)) {
            String type = ref.descriptor();
            throw notKnown(ref.owner().replace('/', '.') + (ref.name() == null ? "" : "." + ref.name()
                    + (type.startsWith("(") ? type.substring(0, type.indexOf(')') + 1).replace('/', '.') : "")), where);
        }
        if (JdkFunctions.callsEquals(ref.owner()) && ref.name().equals("<init>")) {
            collection = ref.owner().replace('/', '.') + ".<init>" + where;
        }
    }

    private static void ofJmc(Class<?> owner, String name, String descriptor, String where) throws Refused {
        String not = JdkFunctions.notOfJmc(owner.getName().replace('.', '/'), name, descriptor);
        if (not != null) {
            throw new Refused("the code of a process uses " + not + where
                    + ", which is not on the list of what it may use of JMC; " + (not.endsWith(".times(SymInt)")
                    ? "it throws an exception if no factor is a constant: write x.times(2) instead of"
                    + " x.times(SymInt.of(2)) and SymInt.of(2).times(x)"
                    : "it compares data by Symbolic.eval, raises events only by its operations, and makes no variables:"
                    + " keep those of the templates in a class that it does not use"));
        }
    }

    /** Whether the compiler has made the method for a record. */
    private static boolean isOfARecord(ClassCode.Method m) {
        return m.refs().stream().anyMatch(r -> r.owner().equals("java/lang/runtime/ObjectMethods"));
    }

    /**
     * Whether the hash code or the text of an object of this static type is one of its value: a final class of
     * the JDK, a class that has the method itself, and for a record without it, if so for all components.
     */
    private boolean hidesNoIdentity(Class<?> type, String key, Set<Class<?>> above) throws Refused {
        if (type.isPrimitive() || type != Class.class && VALUES.contains(type)
                || key.equals(TO_STRING) && type == StringBuilder.class) {
            return true;
        }
        if (type.isArray() || isOutside(type)) {
            return false;
        }
        if (!above.add(type)) {
            return true;
        }
        ClassCode.Method m = code(type).method(key);
        if (m == null || m.isAbstract()) {
            return m == null && type.isEnum() && key.equals(TO_STRING);
        }
        called.add(key);
        if (isOfARecord(m)) {
            for (java.lang.reflect.RecordComponent part : type.getRecordComponents()) {
                if (!hidesNoIdentity(part.getType(), key, above)) {
                    return false;
                }
            }
        }
        return true;
    }

    /**
     * Refuses a class of the program with a superclass of the JDK whose methods are not all known, or that is a text:
     * methods of the JDK that take a {@link CharSequence} ask it for its string.
     */
    private static void inherits(Class<?> c) throws Refused {
        if (CharSequence.class.isAssignableFrom(c)) {
            throw notKnown("the methods of java.lang.CharSequence", ", an interface of " + c.getName());
        }
        for (Class<?> d : supertypes(c)) {
            if (d != StateMachine.class && isOutside(d) && !isOfTheJdk(d)) {
                ofJmc(d, null, null, ", a supertype of " + c.getName());
            }
        }
        for (Class<?> d = c; d != null; d = d.getSuperclass()) {
            if (isOfTheJdk(d)) {
                if (!JdkFunctions.isSuperclass(d.getName().replace('.', '/'))) {
                    throw notKnown("the methods of " + d.getName(), ", the superclass of " + c.getName());
                }
                return;
            }
        }
    }

    /** The method that a call names: of the class, or of the first supertype that has it, which can be of the JDK. */
    private void resolve(Class<?> owner, ClassCode.Ref ref, String where) throws Refused {
        String method = ref.name() + ref.descriptor();
        Set<Class<?>> all = supertypes(owner);
        all.add(Object.class);
        for (Class<?> c : all) {
            if (!isOutside(c) && code(c).method(method) != null) {
                reach(c, method);
                return;
            }
            if (isOutside(c) && (declares(c, method) || ref.name().equals("<init>"))) {
                if (isOfTheJdk(c)) {
                    ofTheJdk(new ClassCode.Ref(ref.use(), c.getName().replace('.', '/'), ref.name(), ref.descriptor()),
                            where);
                } else {
                    ofJmc(c, ref.name(), ref.descriptor(), where);
                }
                return;
            }
        }
        throw notKnown(owner.getName() + "." + ref.name() + ", which was not found,", where);
    }

    private static boolean declares(Class<?> c, String method) {
        return Arrays.stream(c.getDeclaredMethods()).anyMatch(m -> method.equals(signature(m)));
    }

    private static String signature(java.lang.reflect.Method m) {
        return m.getName() + java.lang.invoke.MethodType.methodType(m.getReturnType(), m.getParameterTypes())
                .toMethodDescriptorString();
    }

    private void made(Class<?> c) throws Refused {
        if (made.add(c)) {
            inherits(c);
            initialiser(c);
            for (Class<?> d : supertypes(c)) {
                if (!isOutside(d)) {
                    code(d).methods().forEach((key, m) -> {
                        // The methods that the compiler makes for a record only call those of its components.
                        if (key.matches("equals\\(Ljava/lang/Object;\\)Z|hashCode\\(\\)I|compareTo\\(L[^;]*;\\)I")
                                && !m.isStatic() && !m.isAbstract() && !isOfARecord(m)) {
                            ownEquals = d.getName() + "." + key.substring(0, key.indexOf('('));
                        }
                    });
                }
            }
        }
    }

    private void initialiser(Class<?> c) throws Refused {
        for (Class<?> d : supertypes(c)) {
            if (!isOutside(d) && code(d).method("<clinit>()V") != null) {
                reach(d, "<clinit>()V");
            }
        }
    }

    private static Class<?> load(String internalName, Class<?> from) throws ClassNotFoundException {
        return Class.forName(internalName.replace('/', '.'), false, from.getClassLoader());
    }

    /** The class, its superclasses, and then all interfaces. */
    private static Set<Class<?>> supertypes(Class<?> c) {
        Set<Class<?>> all = new LinkedHashSet<>();
        for (Class<?> d = c; d != null; d = d.getSuperclass()) {
            all.add(d);
        }
        for (Class<?> d : List.copyOf(all)) {
            interfaces(d, all);
        }
        return all;
    }

    private static void interfaces(Class<?> c, Set<Class<?>> all) {
        for (Class<?> i : c.getInterfaces()) {
            all.add(i);
            interfaces(i, all);
        }
    }

    /** What the JDK or JMC can call on an object of the class: the methods that one of their types declares. */
    private static Set<String> outsideMethods(Class<?> c) {
        Set<String> names = new HashSet<>();
        for (Class<?> d : supertypes(c)) {
            if (isOutside(d)) {
                for (java.lang.reflect.Method m : d.getDeclaredMethods()) {
                    names.add(signature(m));
                }
            }
        }
        return names;
    }

    // ---------------------------------------------------------------- the objects

    /** Looks at an object that a state machine holds, and at those that it holds itself. */
    private void object(Object first) throws Refused, ClassNotFoundException {
        Deque<Object> left = new ArrayDeque<>(List.of(first));
        while (!left.isEmpty()) {
            Object o = left.remove();
            if (!objects.add(o)) {
                continue;
            }
            step(() -> object(o, left));
        }
    }

    private void object(Object o, Deque<Object> left) throws Refused, ClassNotFoundException {
        Class<?> c = o.getClass();
        if (c.isArray()) {
            if (o instanceof Object[] elements) {
                addAll(left, Arrays.asList(elements));
            }
        } else if (isOfTheJdk(c)) {
            held(o, c, left);
        } else if (!isOutside(c)) {
            step(() -> lambdaOrClass(c));
            for (Class<?> d = c; d != null && !isOfTheJdk(d); d = d.getSuperclass()) {
                fields(o, d, left);
            }
        } else if (!TERMS.contains(c)) {
            throw new Refused("the code of a process has an object of " + c.getName() + ", which is not known to be a"
                    + " value");
        } else {
            variables(o);
        }
    }

    /** Refuses parameters in the terms, conditions, states, values and operations that a state machine holds. */
    private void variables(Object o) throws Refused {
        Set<String> used = new TreeSet<>();
        if (o instanceof SymBool condition) {
            Terms.variables(condition, used);
        }
        List<SymInt> data = o instanceof SymInt term ? List.of(term) : o instanceof State s ? s.data()
                : o instanceof Value v ? v.data() : o instanceof Operation.Send send ? send.value().data()
                : o instanceof Operation.Choose c ? c.options().stream().flatMap(v -> v.data().stream()).toList()
                : List.of();
        data.forEach(a -> Terms.variables(a, used));
        used.retainAll(parameters);
        if (!used.isEmpty()) {
            throw new Refused(Driver.foreign("an object that a state machine holds", used));
        }
    }

    private static void addAll(Deque<Object> left, Collection<?> more) {
        more.stream().filter(x -> x != null).forEach(left::add);
    }

    private static void fields(Object o, Class<?> c, Deque<Object> left) throws Refused {
        for (Field f : c.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object value = f.get(o);
                if (value != null) {
                    left.add(value);
                }
            } catch (IllegalAccessException | RuntimeException e) {
                throw unreadable("the field " + c.getName() + "." + f.getName() + ": " + e);
            }
        }
    }

    /** The class of a lambda has no class file. Its code is one of those that its class makes for its interface. */
    private void lambdaOrClass(Class<?> c) throws Refused, ClassNotFoundException {
        if (!c.isHidden()) {
            made(c);
            return;
        }
        int end = c.getName().indexOf("$$Lambda");
        if (end < 0 || c.getInterfaces().length == 0) {
            throw unreadable("the class " + c.getName() + " has no class file");
        }
        Class<?> maker = Class.forName(c.getName().substring(0, end), false, c.getClassLoader());
        String type = c.getInterfaces()[0].descriptorString();
        boolean found = false;
        for (ClassCode.Method m : code(maker).methods().values()) {
            if (m.lambdas().containsKey(type)) {
                found = true;
                follow(new Reached(maker, "a lambda("), new ClassCode.Method(true, false, false, m.lambdas().get(type),
                        Map.of()));
            }
        }
        if (!found) {
            throw unreadable("the origin of the class " + c.getName() + " was not found");
        }
    }

    /** An object of the JDK: a value, or a collection whose elements are looked at. */
    private void held(Object o, Class<?> c, Deque<Object> left) throws Refused {
        String name = c.getName();
        if (o instanceof Collection<?> all && COLLECTIONS.contains(name)) {
            addAll(left, Arrays.asList(all.toArray()));
        } else if (o instanceof Map<?, ?> map && COLLECTIONS.contains(name)) {
            addAll(left, map.keySet());
            addAll(left, map.values());
            if (o instanceof TreeMap<?, ?> sorted && sorted.comparator() != null) {
                left.add(sorted.comparator());
            }
        } else if (o instanceof Optional<?> maybe) {
            maybe.ifPresent(left::add);
        } else if (o instanceof Class<?> type) {
            if (!isOutside(type) && !type.isArray() && !type.isHidden()) {
                made(type);
            }
        } else if (!VALUES.contains(c) && !(o instanceof Enum)) {
            throw new Refused("the code of a process has an object of " + name + ", which is not known to be a value");
        }
        if (JdkFunctions.callsEquals(name.replace('.', '/'))) {
            collection = "an object of " + name + " that a state machine holds";
        }
    }
}
