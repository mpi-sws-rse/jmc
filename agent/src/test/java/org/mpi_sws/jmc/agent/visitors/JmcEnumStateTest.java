package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Stack;
import java.util.Vector;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.StaticInit;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * The calls that report an access to a field of an enum constant, or of an enum, that can change.
 */
class JmcEnumStateTest {

    /** Everything in this package, and the classes that a test makes itself. */
    private static final Predicate<String> SCOPE =
            name -> name.startsWith("org.mpi_sws.jmc.agent.visitors.") || name.startsWith("made.");

    /** The call for a field that is not final: before the access, with the enum and the field. */
    private static final String BEFORE = "before";

    /** The call for a final field: after the read, with the object as well. */
    private static final String AFTER = "after";

    enum Counter {
        ONE;

        static {
            ONE.n = 4;
        }

        int n = 1;
        long wide;

        Counter() {
            n++;
            wide = n;
        }

        int next() {
            return ++n;
        }

        long widen(long by) {
            wide += by;
            return by;
        }

        int choose(boolean own, Counter other) {
            return (own ? this : other).n;
        }

        Supplier<Integer> later() {
            return () -> n;
        }
    }

    enum Values {
        ONE;

        final int number = Integer.parseInt("5");
        final String text = String.valueOf(5);
        final Integer boxed = 1000;
        final TimeUnit unit = TimeUnit.SECONDS;
        final Counter other = Counter.ONE;
        final Class<?> type = String.class;
        final Duration duration = Duration.ZERO;
        final Pattern pattern = Pattern.compile("a");
        final URI uri = URI.create("a");

        String all() {
            return number + text + boxed + unit + other + type + duration + pattern + uri;
        }
    }

    enum Changeable {
        ONE;

        final int[] cells = {1};
        final List<String> list = List.of();
        final Object any = "a";
        final TimeUnit[] units = {};
        final BigDecimal price = BigDecimal.ONE;

        int sum() {
            return cells.length
                    + list.size()
                    + any.hashCode()
                    + units.length
                    + price.intValue();
        }
    }

    /** Has final fields of types for concurrency, and one for a task, which is judged as others. */
    enum Concurrent {
        ONE;

        final AtomicInteger counter = new AtomicInteger(2);
        final Thread thread = null;
        final ThreadLocal<String> local = null;
        final Callable<String> task = null;
        final AtomicInteger[] counters = {new AtomicInteger(3)};
        final Thread[][] threads = {};

        int get() {
            return thread == null && local == null && task == null
                    ? counter.get() + counters[0].get() + threads.length
                    : 0;
        }
    }

    /** Has a vector, a stack in a static field, and an array of vectors. */
    enum Vectors {
        ONE;

        static final Stack<Integer> STACK = new Stack<>();

        final Vector<Integer> vector = new Vector<>(List.of(4, 5));
        final Vector<?>[] vectors = {new Vector<>(List.of(6))};

        int sizes() {
            return 100 * vector.size() + 10 * vectors[0].size() + STACK.size();
        }
    }

    enum Body {
        ONE {
            int own;

            @Override
            int get() {
                return own + n + super.n;
            }
        };

        int n;

        abstract int get();
    }

    enum Outer {
        ONE;

        int n;

        class Inner {
            int get() {
                return n;
            }
        }
    }

    /** Has static fields: two that can change, three final ones with objects, and values. */
    enum Statics {
        ONE,
        TWO;

        static int count;
        static long wide = 1;
        static final int[] CELLS = {3};
        static final List<Statics> ALL = List.of(values());
        static final AtomicInteger COUNTER = new AtomicInteger(2);
        static final String TEXT = String.valueOf(5);
        static final int NUMBER = Integer.parseInt("6");
        static final int LIMIT = 7;
        static final Statics FIRST = ONE;

        static {
            count = CELLS[0] + COUNTER.get();
        }

        static int next() {
            return ++count;
        }

        static long widen(long by) {
            wide += by;
            return by;
        }

        int sum() {
            return CELLS.length + ALL.size() + COUNTER.get();
        }

        static String all() {
            return TEXT + NUMBER + LIMIT + FIRST + TWO + values().length;
        }
    }

    static class StaticUser {
        int seen;

        StaticUser() {
            Statics.count = 3;
            seen = Statics.CELLS[0];
        }

        static int read() {
            return Statics.count
                    + Statics.NUMBER
                    + Statics.ALL.size()
                    + Statics.COUNTER.get()
                    + Statics.ONE.ordinal();
        }
    }

    static class SwitchUser {
        static int number(Statics constant) {
            switch (constant) {
                case ONE:
                    return 1;
                case TWO:
                    return 2;
                default:
                    return 0;
            }
        }
    }

    /** The class of the constant declares a static field and uses one of the enum. */
    enum StaticBody {
        ONE {
            static int own;

            @Override
            int get() {
                return own + shared;
            }
        };

        static int shared;

        abstract int get();
    }

    static class User {
        int seen;

        User(Counter counter) {
            counter.n = 3;
            seen = counter.n;
        }

        static int read(Counter counter) {
            return counter.n;
        }
    }

    /** Has a field named like one of the enum, and uses the enum without its fields. */
    static class SameName {
        int n;

        int get(Counter counter) {
            return n + counter.ordinal();
        }
    }

    /** Gives class files, and defines classes from them before it asks its parent. */
    private static final class Files extends ClassLoader {
        private final Map<String, byte[]> files = new HashMap<>();
        private String failing;

        Files() {
            super(JmcEnumStateTest.class.getClassLoader());
        }

        Files with(String internalName, byte[] file) {
            files.put(internalName, file);
            return this;
        }

        /** The file of this class cannot be asked for. */
        Files failingAt(String internalName) {
            failing = internalName + ".class";
            return this;
        }

        @Override
        public InputStream getResourceAsStream(String name) {
            if (name.equals(failing)) {
                throw new IllegalStateException("no files");
            }
            byte[] file =
                    name.endsWith(".class")
                            ? files.get(name.substring(0, name.length() - ".class".length()))
                            : null;
            return file == null
                    ? super.getResourceAsStream(name)
                    : new ByteArrayInputStream(file);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                byte[] file = files.get(name.replace('.', '/'));
                if (loaded == null && file != null) {
                    loaded = defineClass(name, file, 0, file.length);
                }
                return loaded == null ? super.loadClass(name, resolve) : loaded;
            }
        }
    }

    private static String internal(Class<?> type) {
        return type.getName().replace('.', '/');
    }

    private static byte[] classFile(String internalName) throws IOException {
        ClassLoader loader = JmcEnumStateTest.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(internalName + ".class")) {
            return in.readAllBytes();
        }
    }

    private static byte[] classFile(Class<?> type) throws IOException {
        return classFile(internal(type));
    }

    private static byte[] addCalls(byte[] file) {
        return JmcEnumState.addCalls(file, new Files(), SCOPE);
    }

    private static ClassNode node(byte[] file) {
        ClassNode node = new ClassNode();
        new ClassReader(file).accept(node, 0);
        return node;
    }

    private static boolean isCall(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call
                && call.getOpcode() == Opcodes.INVOKESTATIC
                && call.owner.equals("org/mpi_sws/jmc/runtime/JmcRefusal")
                && (call.name.startsWith("enumState") || call.name.startsWith("enumStatic"));
    }

    private static boolean isCall(AbstractInsnNode instruction, String name, String descriptor) {
        return isCall(instruction)
                && ((MethodInsnNode) instruction).name.equals(name)
                && ((MethodInsnNode) instruction).desc.equals(descriptor);
    }

    private static int calls(byte[] file) {
        int calls = 0;
        for (MethodNode method : node(file).methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                calls += isCall(instruction) ? 1 : 0;
            }
        }
        return calls;
    }

    private static String text(AbstractInsnNode instruction) {
        return (String) ((LdcInsnNode) instruction).cst;
    }

    private static boolean isStatic(FieldInsnNode access) {
        return access.getOpcode() == Opcodes.GETSTATIC || access.getOpcode() == Opcodes.PUTSTATIC;
    }

    private static boolean isRead(FieldInsnNode access) {
        return access.getOpcode() == Opcodes.GETFIELD || access.getOpcode() == Opcodes.GETSTATIC;
    }

    /** The enum that the call for an access names and where the call stands; null without one. */
    private static String callOf(FieldInsnNode access) {
        AbstractInsnNode call = access.getPrevious();
        String prefix = isStatic(access) ? "enumStatic" : "enumState";
        if (isCall(call, prefix + "Used", "(Ljava/lang/String;Ljava/lang/String;)V")) {
            assertEquals(access.name, text(call.getPrevious()));
            return text(call.getPrevious().getPrevious()) + "." + access.name + ": " + BEFORE;
        }
        if (isCall(
                call,
                prefix + "OfType",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)V")) {
            AbstractInsnNode fieldType = call.getPrevious();
            AbstractInsnNode name = fieldType.getPrevious();
            assertEquals(access.name, text(name));
            return text(name.getPrevious()) + "." + access.name + ": " + text(fieldType);
        }
        AbstractInsnNode copy = access.getNext();
        if (!isRead(access) || copy.getOpcode() != Opcodes.DUP) {
            return null;
        }
        AbstractInsnNode type = copy.getNext();
        AbstractInsnNode field = type.getNext();
        if (!isCall(
                field.getNext(),
                prefix + "Read",
                "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V")) {
            return null;
        }
        assertEquals(access.name, text(field));
        return text(type) + "." + access.name + ": " + AFTER;
    }

    /**
     * Lists the accesses to a field that have a call: method, access, enum, field, and where the
     * call stands. Asserts that the class has no other call.
     */
    private static List<String> reported(byte[] file) {
        List<String> found = new ArrayList<>();
        for (MethodNode method : node(file).methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof FieldInsnNode access) {
                    String call = callOf(access);
                    if (call != null) {
                        String kind = isRead(access) ? " get " : " put ";
                        found.add(method.name + kind + (isStatic(access) ? "static " : "") + call);
                    }
                }
            }
        }
        assertEquals(found.size(), calls(file), "a call that belongs to no field instruction");
        Collections.sort(found);
        return found;
    }

    private static List<String> sorted(String... expected) {
        List<String> list = new ArrayList<>(List.of(expected));
        Collections.sort(list);
        return list;
    }

    private static Object call(Class<?> type, Object object, String name, Object... arguments)
            throws ReflectiveOperationException {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name)) {
                method.setAccessible(true);
                return method.invoke(object, arguments);
            }
        }
        throw new NoSuchMethodException(name);
    }

    /**
     * Six accesses are in methods. Those in the constructor and in the static initialiser of the
     * enum have no call; the lambda is a method.
     */
    @Test
    void callsInAnEnum() throws Exception {
        String of = Counter.class.getName();
        byte[] changed = addCalls(classFile(Counter.class));
        assertEquals(
                sorted(
                        "next get " + of + ".n: " + BEFORE,
                        "next put " + of + ".n: " + BEFORE,
                        "widen get " + of + ".wide: " + BEFORE,
                        "widen put " + of + ".wide: " + BEFORE,
                        "choose get " + of + ".n: " + BEFORE,
                        "lambda$later$0 get " + of + ".n: " + BEFORE),
                reported(changed));
    }

    /**
     * The JVM verifies the class, whose stack is deeper by two above a long. The constructor
     * leaves 2 and the initialiser 4, so the first call of next gives 5.
     */
    @Test
    void changedEnumRunsAsBefore() throws Exception {
        Files loader = new Files();
        loader.with(internal(Counter.class), addCalls(classFile(Counter.class)));
        Class<?> type = Class.forName(Counter.class.getName(), true, loader);
        assertSame(loader, type.getClassLoader());
        Object one = type.getEnumConstants()[0];
        assertEquals(5, call(type, one, "next"));
        assertEquals(5, call(type, one, "choose", true, null));
        assertEquals(7L, call(type, one, "widen", 7L));
    }

    /** A class file without names of variables and lines gets the same calls and verifies. */
    @Test
    void classFileWithoutDebugInformation() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(classFile(Counter.class)).accept(writer, ClassReader.SKIP_DEBUG);
        byte[] changed = addCalls(writer.toByteArray());
        assertEquals(reported(addCalls(classFile(Counter.class))), reported(changed));
        Files loader = new Files().with(internal(Counter.class), changed);
        Class<?> type = Class.forName(Counter.class.getName(), true, loader);
        assertEquals(5, call(type, type.getEnumConstants()[0], "next"));
    }

    /** The access in choose is where two branches meet: the call comes after the frame there. */
    @Test
    void frameBeforeAnAccessStays() throws Exception {
        MethodNode before = choose(classFile(Counter.class));
        MethodNode after = choose(addCalls(classFile(Counter.class)));
        assertTrue(frames(before) > 0);
        assertEquals(frames(before), frames(after));
        for (AbstractInsnNode instruction : after.instructions) {
            if (instruction instanceof FieldInsnNode) {
                AbstractInsnNode first = instruction;
                for (int i = 0; i < 4; i++) {
                    first = first.getPrevious();
                }
                assertTrue(first instanceof FrameNode, "before the call: " + first);
            }
        }
    }

    private static MethodNode choose(byte[] file) {
        return node(file).methods.stream()
                .filter(method -> method.name.equals("choose"))
                .findFirst()
                .orElseThrow();
    }

    private static int frames(MethodNode method) {
        int frames = 0;
        for (AbstractInsnNode instruction : method.instructions) {
            frames += instruction instanceof FrameNode ? 1 : 0;
        }
        return frames;
    }

    /** Final fields of the known types and of an enum, also one outside the scope. */
    @Test
    void finalValuesGetNoCall() throws Exception {
        byte[] changed = addCalls(classFile(Values.class));
        assertEquals(0, calls(changed));
        assertBracketed(changed, 0);
    }

    /** The object decides at run time, so every such read has a call, which gets the object. */
    @Test
    void finalFieldsOfOtherTypes() throws Exception {
        String of = "sum get " + Changeable.class.getName();
        assertEquals(
                sorted(
                        of + ".cells: " + AFTER,
                        of + ".list: " + AFTER,
                        of + ".any: " + AFTER,
                        of + ".units: " + AFTER,
                        of + ".price: " + AFTER),
                reported(addCalls(classFile(Changeable.class))));
    }

    /** The type stands in the call, which comes before the read. The class verifies: 2 + 3 + 0. */
    @Test
    void finalFieldsOfTypesForConcurrency() throws Exception {
        String of = "get get " + Concurrent.class.getName();
        byte[] changed = addCalls(classFile(Concurrent.class));
        assertEquals(
                sorted(
                        of + ".counter: java.util.concurrent.atomic.AtomicInteger",
                        of + ".thread: java.lang.Thread",
                        of + ".local: java.lang.ThreadLocal",
                        of + ".counters: java.util.concurrent.atomic.AtomicInteger[]",
                        of + ".threads: java.lang.Thread[][]",
                        of + ".task: " + AFTER),
                reported(changed));
        Files loader = new Files().with(internal(Concurrent.class), changed);
        Class<?> type = Class.forName(Concurrent.class.getName(), true, loader);
        assertSame(loader, type.getClassLoader());
        assertEquals(5, call(type, type.getEnumConstants()[0], "get"));
    }

    /** The call comes before the read, also for an array. Sizes 2, 1 and 0 give 210. */
    @Test
    void finalFieldsOfVectorTypes() throws Exception {
        String of = Vectors.class.getName();
        byte[] changed = addCalls(classFile(Vectors.class));
        assertEquals(
                sorted(
                        "sizes get " + of + ".vector: java.util.Vector",
                        "sizes get " + of + ".vectors: java.util.Vector[]",
                        "sizes get static " + of + ".STACK: java.util.Stack"),
                reported(changed));
        Files loader = new Files().with(internal(Vectors.class), changed);
        Class<?> type = Class.forName(Vectors.class.getName(), true, loader);
        assertSame(loader, type.getClassLoader());
        assertEquals(210, call(type, type.getEnumConstants()[0], "sizes"));
    }

    /** The JVM verifies the class in every mode. One cell, 97 for "a" and 1 are 99. */
    @Test
    void readsOfFinalFieldsRunAsBefore() throws Exception {
        for (InstrumentationLevel level : InstrumentationLevel.values()) {
            for (boolean managed : new boolean[] {false, true}) {
                String where = level + ", managed " + managed;
                byte[] changed = transform(classFile(Changeable.class), level, managed);
                assertEquals(5, calls(changed), where);
                Files loader = new Files().with(internal(Changeable.class), changed);
                Class<?> type = Class.forName(Changeable.class.getName(), true, loader);
                assertSame(loader, type.getClassLoader(), where);
                assertEquals(99, call(type, type.getEnumConstants()[0], "sum"), where);
            }
        }
    }

    /** One field of the constant's own class, and twice the one of the enum. */
    @Test
    void constantWithABody() throws Exception {
        String of = Body.class.getName();
        assertEquals(
                sorted(
                        "get get " + of + "$1.own: " + BEFORE,
                        "get get " + of + ".n: " + BEFORE,
                        "get get " + of + ".n: " + BEFORE),
                reported(addCalls(classFile(internal(Body.class) + "$1"))));
    }

    /** Not every compiler marks the class of a constant as an enum; its superclass is one. */
    @Test
    void constantWithABodyThatIsNotMarked() throws Exception {
        byte[] marked = classFile(internal(Body.class) + "$1");
        ClassNode node = node(marked);
        assertTrue((node.access & Opcodes.ACC_ENUM) != 0);
        node.access &= ~Opcodes.ACC_ENUM;
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        List<String> expected = reported(addCalls(marked));
        assertEquals(3, expected.size());
        assertEquals(expected, reported(addCalls(writer.toByteArray())));
    }

    /** The same for an access in another class, which names the class of the constant. */
    @Test
    void useOfAConstantThatIsNotMarked() {
        Files loader =
                new Files()
                        .with(
                                "made/Constant",
                                made("made/Constant", "java/lang/Enum", Opcodes.ACC_ENUM, false))
                        .with(
                                "made/Constant$1",
                                made("made/Constant$1", "made/Constant", 0, true));
        byte[] file = reader(Opcodes.V17, "made/Constant$1");
        assertEquals(
                List.of("read get made.Constant$1.n: " + BEFORE),
                reported(JmcEnumState.addCalls(file, loader, SCOPE)));
    }

    @Test
    void innerClassOfAnEnum() throws Exception {
        assertEquals(
                List.of("get get " + Outer.class.getName() + ".n: " + BEFORE),
                reported(addCalls(classFile(Outer.Inner.class))));
    }

    /** The constructor of a class that is no enum can run in every execution. */
    @Test
    void callsInAnotherClass() throws Exception {
        String of = Counter.class.getName();
        assertEquals(
                sorted(
                        "<init> put " + of + ".n: " + BEFORE,
                        "<init> get " + of + ".n: " + BEFORE,
                        "read get " + of + ".n: " + BEFORE),
                reported(addCalls(classFile(User.class))));
    }

    @Test
    void classWithoutSuchAnAccessIsReturnedItself() throws Exception {
        byte[] file = classFile(SameName.class);
        byte[] copy = file.clone();
        assertSame(file, addCalls(file));
        assertArrayEquals(copy, file);
    }

    /** The same class, with the enum outside the instrumented packages. */
    @Test
    void enumOutsideTheScope() throws Exception {
        byte[] file = classFile(User.class);
        String outside = Counter.class.getName();
        assertSame(
                file,
                JmcEnumState.addCalls(
                        file, new Files(), name -> SCOPE.test(name) && !name.equals(outside)));
        assertNotSame(file, addCalls(file));
    }

    /** The calls stay in the whole transformation, in every mode, and the result verifies. */
    @Test
    void wholeTransformation() throws Exception {
        for (InstrumentationLevel level : InstrumentationLevel.values()) {
            for (boolean managed : new boolean[] {false, true}) {
                String where = level + ", managed " + managed;
                byte[] counter = transform(classFile(Counter.class), level, managed);
                byte[] user = transform(classFile(User.class), level, managed);
                assertEquals(6, calls(counter), where);
                assertEquals(3, calls(user), where);
                Files loader =
                        new Files()
                                .with(internal(Counter.class), counter)
                                .with(internal(User.class), user);
                for (Class<?> type : List.of(Counter.class, User.class)) {
                    Class<?> loaded = Class.forName(type.getName(), true, loader);
                    assertSame(loader, loaded.getClassLoader(), where);
                }
            }
        }
    }

    private static byte[] transform(byte[] file, InstrumentationLevel level, boolean managed) {
        try {
            return JmcVisitor.transform(
                    file, level, false, managed, new Files(), SCOPE, name -> null);
        } finally {
            // Clears the answer, which another test in this thread would get.
            JmcVisitor.lastGotOnlyCalls();
        }
    }

    /** Makes a class with a field {@code public int n}, or without a field. */
    private static byte[] made(String name, String superName, int access, boolean field) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | access, name, null, superName, null);
        if (field) {
            writer.visitField(Opcodes.ACC_PUBLIC, "n", "I", null, null).visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** Makes a class with a static method that reads the field {@code n} of the owner. */
    private static byte[] reader(int version, String owner) {
        ClassWriter writer = new ClassWriter(0);
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
        writer.visit(version, access, "made/Reader", null, "java/lang/Object", null);
        MethodVisitor method =
                writer.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                        "read",
                        "(L" + owner + ";)I",
                        null,
                        null);
        method.visitCode();
        method.visitVarInsn(Opcodes.ALOAD, 0);
        method.visitFieldInsn(Opcodes.GETFIELD, owner, "n", "I");
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** The version stays, and the stack holds the constant below the two texts: three. */
    @Test
    void oldVersionsOfTheClassFile() throws Exception {
        byte[] constant = made("made/Constant", "java/lang/Enum", Opcodes.ACC_ENUM, true);
        int[] versions = {
            Opcodes.V1_1, Opcodes.V1_4, Opcodes.V1_5, Opcodes.V1_6, Opcodes.V1_7, Opcodes.V17
        };
        for (int version : versions) {
            Files loader = new Files().with("made/Constant", constant);
            byte[] changed =
                    JmcEnumState.addCalls(reader(version, "made/Constant"), loader, SCOPE);
            assertEquals(List.of("read get made.Constant.n: " + BEFORE), reported(changed));
            ClassNode node = node(changed);
            assertEquals(version, node.version);
            assertEquals(3, node.methods.get(0).maxStack, "version " + version);
            loader.with("made/Reader", changed);
            Class<?> loaded = Class.forName("made.Reader", true, loader);
            assertSame(loader, loaded.getClassLoader());
        }
    }

    /** An enum inherits the field from a class that is none: the declaring class decides. */
    @Test
    void fieldOfASuperclassThatIsNoEnum() {
        Files loader =
                new Files()
                        .with("made/Base", made("made/Base", "java/lang/Object", 0, true))
                        .with(
                                "made/Constant",
                                made("made/Constant", "made/Base", Opcodes.ACC_ENUM, false));
        byte[] file = reader(Opcodes.V17, "made/Constant");
        assertSame(file, JmcEnumState.addCalls(file, loader, SCOPE));
    }

    /** How often the code of an enum, or of a constant without the mark, tells that it uses a field of another class. */
    private static long usesOfOthers(boolean marked, byte[] reader, Files loader) {
        ClassNode node = node(reader);
        node.superName = marked ? "java/lang/Enum" : "made/Marked";
        node.access |= marked ? Opcodes.ACC_ENUM : 0;
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        loader.with("made/Marked", made("made/Marked", "java/lang/Enum", Opcodes.ACC_ENUM, false));
        byte[] changed = JmcEnumState.addCalls(writer.toByteArray(), loader, SCOPE);
        return node(changed).methods.stream()
                .flatMap(method -> Stream.of(method.instructions.toArray()))
                .filter(i -> i instanceof MethodInsnNode call && call.name.equals("noteEnumUsesFields"))
                .count();
    }

    @Test
    void fieldsOfOtherClassesInTheCodeOfAnEnum() {
        byte[] own = reader(Opcodes.V17, "made/Other");
        byte[] variable = made("made/Other", "java/lang/Object", 0, true);
        assertEquals(1, usesOfOthers(true, own, new Files().with("made/Other", variable)));
        assertEquals(
                1,
                usesOfOthers(
                        true,
                        own,
                        new Files()
                                .with("made/Other", made("made/Other", "made/Base", 0, false))
                                .with("made/Base", made("made/Base", "java/lang/Object", 0, true))),
                "of a superclass");
        assertEquals(1, usesOfOthers(true, reader(Opcodes.V17, "java/awt/Point"), new Files()), "outside the scope");
        assertEquals(1, usesOfOthers(true, own, new Files()), "missing");
        assertEquals(1, usesOfOthers(true, own, new Files().failingAt("made/Other")), "a loader that throws");
        assertEquals(
                0,
                usesOfOthers(
                        true,
                        own,
                        new Files().with("made/Other", made("made/Other", "java/lang/Enum", Opcodes.ACC_ENUM, true))),
                "of another enum, which has a call of its own");
        assertEquals(
                1,
                usesOfOthers(
                        true,
                        staticReader("made/Other"),
                        new Files().with("made/Other", madeStatic("made/Other", 0, 0))),
                "static");
        assertEquals(
                0,
                usesOfOthers(
                        true,
                        staticReader("made/Other"),
                        new Files().with("made/Other", madeStatic("made/Other", 0, Opcodes.ACC_FINAL))),
                "static and final");
        assertEquals(
                0,
                usesOfOthers(
                        true,
                        staticReader("made/Other"),
                        new Files().with("made/Other", made("made/Other", "java/lang/Object", 0, false))),
                "a constant of an interface of the class");
    }

    /** The agent makes events in the class of a constant that is not marked as an enum. */
    @Test
    void fieldsOfOtherClassesInAConstantThatIsNotMarked() {
        byte[] variable = made("made/Other", "java/lang/Object", 0, true);
        byte[] own = reader(Opcodes.V17, "made/Other");
        assertEquals(0, usesOfOthers(false, own, new Files().with("made/Other", variable)));
    }

    /** Pins a limit: an owner whose class file cannot be read counts as no enum. */
    @Test
    void ownerThatCannotBeRead() {
        byte[] file = reader(Opcodes.V17, "made/Constant");
        assertSame(file, JmcEnumState.addCalls(file, new Files(), SCOPE), "missing");
        assertSame(
                file,
                JmcEnumState.addCalls(
                        file, new Files().with("made/Constant", new byte[] {1, 2, 3}), SCOPE),
                "no class file");
        assertSame(
                file,
                JmcEnumState.addCalls(file, new Files().failingAt("made/Constant"), SCOPE),
                "a loader that throws");
    }

    /** Has no field that can change; the class of its constant has one. */
    enum FieldInBodyOnly {
        ONE {
            int own;

            @Override
            int get() {
                return own;
            }
        };

        final int number = Integer.parseInt("5");

        abstract int get();
    }

    /** Has fields that can change, and no method uses them. */
    enum NoAccess {
        ONE;

        int n;
    }

    /**
     * The enum itself declares nothing that can change. Its initialiser gets the calls all the
     * same: what it runs can use the class of the constant, or another enum.
     */
    @Test
    void initializerOfAnEnumWithoutSuchAField() throws Exception {
        byte[] changed = addCalls(classFile(FieldInBodyOnly.class));
        assertEquals(0, calls(changed));
        assertBracketed(changed, 0);
    }

    /**
     * The two fields that are not final and the counter have the call before the access, the array
     * and the list after the read. No call: the static initialiser, the four values, the constants,
     * and the compiler's array of them, which values() reads.
     */
    @Test
    void staticFieldsInAnEnum() throws Exception {
        String of = "static " + Statics.class.getName();
        byte[] changed = addCalls(classFile(Statics.class));
        assertEquals(
                sorted(
                        "next get " + of + ".count: " + BEFORE,
                        "next put " + of + ".count: " + BEFORE,
                        "widen get " + of + ".wide: " + BEFORE,
                        "widen put " + of + ".wide: " + BEFORE,
                        "sum get " + of + ".CELLS: " + AFTER,
                        "sum get " + of + ".ALL: " + AFTER,
                        "sum get " + of + ".COUNTER: java.util.concurrent.atomic.AtomicInteger"),
                reported(changed));
        assertBracketed(changed, 0);
    }

    /** Also in a constructor, which is one of a class that is no enum. */
    @Test
    void staticFieldsInAnotherClass() throws Exception {
        String of = "static " + Statics.class.getName();
        assertEquals(
                sorted(
                        "<init> put " + of + ".count: " + BEFORE,
                        "<init> get " + of + ".CELLS: " + AFTER,
                        "read get " + of + ".count: " + BEFORE,
                        "read get " + of + ".ALL: " + AFTER,
                        "read get " + of + ".COUNTER: java.util.concurrent.atomic.AtomicInteger"),
                reported(addCalls(classFile(StaticUser.class))));
    }

    /**
     * The JVM verifies the classes in every mode, with seven calls and five. The initialiser leaves
     * 3 + 2 in the count, so the next one is 6; one cell, two constants and 2 are 5.
     */
    @Test
    void usesOfStaticFieldsRunAsBefore() throws Exception {
        for (InstrumentationLevel level : InstrumentationLevel.values()) {
            for (boolean managed : new boolean[] {false, true}) {
                String where = level + ", managed " + managed;
                byte[] changed = transform(classFile(Statics.class), level, managed);
                byte[] user = transform(classFile(StaticUser.class), level, managed);
                assertEquals(7, calls(changed), where);
                assertEquals(5, calls(user), where);
                Files loader =
                        new Files()
                                .with(internal(Statics.class), changed)
                                .with(internal(StaticUser.class), user);
                Class<?> type = Class.forName(Statics.class.getName(), true, loader);
                assertSame(loader, type.getClassLoader(), where);
                assertEquals(6, call(type, null, "next"), where);
                assertEquals(7L, call(type, null, "widen", 7L), where);
                assertEquals(5, call(type, type.getEnumConstants()[0], "sum"), where);
                assertEquals("567ONETWO2", call(type, null, "all"), where);
                Class<?> loaded = Class.forName(StaticUser.class.getName(), true, loader);
                assertSame(loader, loaded.getClassLoader(), where);
            }
        }
    }

    /** The access names either class; the call names the one that declares the field. */
    @Test
    void staticFieldsOfAConstantWithABody() throws Exception {
        String of = "get get static " + StaticBody.class.getName();
        assertEquals(
                sorted(of + "$1.own: " + BEFORE, of + ".shared: " + BEFORE),
                reported(addCalls(classFile(internal(StaticBody.class) + "$1"))));
    }

    /** The class with the switch reads the compiler's table, whose class reads the constants. */
    @Test
    void switchOverAnEnum() throws Exception {
        byte[] file = classFile(SwitchUser.class);
        List<String> tables = new ArrayList<>();
        for (MethodNode method : node(file).methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof FieldInsnNode access) {
                    assertTrue(access.name.startsWith("$SwitchMap$"), access.name);
                    tables.add(access.owner);
                }
            }
        }
        assertEquals(1, tables.size());
        assertSame(file, addCalls(file));
        byte[] table = classFile(tables.get(0));
        assertSame(table, addCalls(table));
    }

    /** Makes a class with a field {@code public static int n} that has more flags. */
    private static byte[] madeStatic(String name, int access, int more) {
        ClassWriter writer = new ClassWriter(0);
        int all = Opcodes.ACC_PUBLIC | access;
        writer.visit(Opcodes.V17, all, name, null, "java/lang/Object", null);
        int flags = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | more;
        writer.visitField(flags, "n", "I", null, null).visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** Makes a class with a static method that reads the static field {@code n} of the owner. */
    private static byte[] staticReader(String owner) {
        ClassWriter writer = new ClassWriter(0);
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER;
        writer.visit(Opcodes.V17, access, "made/Reader", null, "java/lang/Object", null);
        MethodVisitor method =
                writer.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "read", "()I", null, null);
        method.visitCode();
        method.visitFieldInsn(Opcodes.GETSTATIC, owner, "n", "I");
        method.visitInsn(Opcodes.IRETURN);
        method.visitMaxs(1, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** The access names the class of a constant, which inherits the field from the enum. */
    @Test
    void staticFieldNamedThroughAConstantWithABody() {
        Files loader =
                new Files()
                        .with("made/Constant", madeStatic("made/Constant", Opcodes.ACC_ENUM, 0))
                        .with(
                                "made/Constant$1",
                                made("made/Constant$1", "made/Constant", 0, false));
        for (String owner : List.of("made/Constant", "made/Constant$1")) {
            assertEquals(
                    List.of("read get static made.Constant.n: " + BEFORE),
                    reported(JmcEnumState.addCalls(staticReader(owner), loader, SCOPE)),
                    owner);
        }
    }

    /**
     * None of these fields is final, so that only what is named decides: the flag of a constant,
     * the flag of the compiler, a class that is no enum, and an enum outside the scope.
     */
    @Test
    void staticFieldsWithoutACall() {
        byte[] file = staticReader("made/Constant");
        Map<String, byte[]> owners = new HashMap<>();
        owners.put("constant", madeStatic("made/Constant", Opcodes.ACC_ENUM, Opcodes.ACC_ENUM));
        owners.put(
                "added by the compiler",
                madeStatic("made/Constant", Opcodes.ACC_ENUM, Opcodes.ACC_SYNTHETIC));
        owners.put("no enum", madeStatic("made/Constant", 0, 0));
        owners.forEach(
                (what, owner) ->
                        assertSame(
                                file,
                                JmcEnumState.addCalls(
                                        file, new Files().with("made/Constant", owner), SCOPE),
                                what));
        Files loader =
                new Files().with("made/Constant", madeStatic("made/Constant", Opcodes.ACC_ENUM, 0));
        assertSame(
                file,
                JmcEnumState.addCalls(
                        file, loader, name -> SCOPE.test(name) && !name.equals("made.Constant")),
                "outside the scope");
    }

    /** Such an enum without an initialiser needs no call. */
    @Test
    void enumWithoutAnInitializer() {
        byte[] file = made("made/Constant", "java/lang/Enum", Opcodes.ACC_ENUM, true);
        assertSame(file, addCalls(file));
    }

    /** The initialiser alone is changed. */
    @Test
    void initializerOfAnEnumWithoutAnAccess() throws Exception {
        byte[] changed = addCalls(classFile(NoAccess.class));
        assertEquals(0, calls(changed));
        assertBracketed(changed, 0);
    }

    /** With and without names of variables and lines. */
    @Test
    void initializerWithoutDebugInformation() throws Exception {
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(classFile(Counter.class)).accept(writer, ClassReader.SKIP_DEBUG);
        assertBracketed(addCalls(classFile(Counter.class)), 0);
        assertBracketed(addCalls(writer.toByteArray()), 0);
    }

    /** The name of the method of {@code JmcRefusal} that the instruction calls, or null. */
    private static String refusalCall(AbstractInsnNode instruction) {
        return instruction instanceof MethodInsnNode call
                        && call.owner.equals("org/mpi_sws/jmc/runtime/JmcRefusal")
                ? call.name
                : null;
    }

    /**
     * Asserts that the initialiser begins with the one call, has the other one directly before its
     * return and in a handler at its end, and that this handler catches everything and comes last.
     */
    private static void assertBracketed(byte[] file, int otherHandlers) {
        MethodNode initializer =
                node(file).methods.stream()
                        .filter(method -> method.name.equals("<clinit>"))
                        .findFirst()
                        .orElseThrow();
        List<AbstractInsnNode> code = new ArrayList<>();
        for (AbstractInsnNode instruction : initializer.instructions) {
            if (instruction.getOpcode() >= 0) {
                code.add(instruction);
            }
        }
        int size = code.size();
        assertEquals("enumInitializerBegins", refusalCall(code.get(0)));
        assertEquals(Opcodes.ATHROW, code.get(size - 1).getOpcode());
        assertEquals("enumInitializerEnds", refusalCall(code.get(size - 2)));
        int returns = 0;
        for (int i = 0; i < size; i++) {
            if (code.get(i).getOpcode() == Opcodes.RETURN) {
                returns++;
                assertEquals("enumInitializerEnds", refusalCall(code.get(i - 1)));
            }
        }
        assertEquals(1, returns);
        assertEquals(otherHandlers + 1, initializer.tryCatchBlocks.size());
        assertEquals(null, initializer.tryCatchBlocks.get(otherHandlers).type);
    }

    /**
     * Makes an enum with a field that can change. Its initialiser throws an
     * IllegalStateException, which it catches if asked to: it then sets {@code caught} to 1.
     */
    private static byte[] throwing(int version, boolean catches) {
        boolean frames = version >= Opcodes.V1_6;
        String thrown = "java/lang/IllegalStateException";
        ClassWriter writer = new ClassWriter(0);
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_ENUM;
        writer.visit(version, access, "made/Throwing", null, "java/lang/Object", null);
        writer.visitField(Opcodes.ACC_PUBLIC, "n", "I", null, null).visitEnd();
        writer.visitField(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "caught", "I", null, null)
                .visitEnd();
        MethodVisitor method =
                writer.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        Label start = new Label();
        Label handler = new Label();
        method.visitCode();
        if (catches) {
            method.visitTryCatchBlock(start, handler, handler, thrown);
        }
        method.visitLabel(start);
        method.visitTypeInsn(Opcodes.NEW, thrown);
        method.visitInsn(Opcodes.DUP);
        method.visitMethodInsn(Opcodes.INVOKESPECIAL, thrown, "<init>", "()V", false);
        method.visitInsn(Opcodes.ATHROW);
        if (catches) {
            method.visitLabel(handler);
            if (frames) {
                method.visitFrame(Opcodes.F_SAME1, 0, null, 1, new Object[] {thrown});
            }
            method.visitInsn(Opcodes.POP);
            method.visitInsn(Opcodes.ICONST_1);
            method.visitFieldInsn(Opcodes.PUTSTATIC, "made/Throwing", "caught", "I");
            method.visitInsn(Opcodes.RETURN);
        }
        method.visitMaxs(2, 0);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** The value of a field in the object that a thread local variable of the runtime holds. */
    private static int depth(Class<?> runtime, String variable, String field) throws Exception {
        Field holder = runtime.getDeclaredField(variable);
        holder.setAccessible(true);
        Object state = ((ThreadLocal<?>) holder.get(null)).get();
        if (field == null) {
            return ((int[]) state)[0];
        }
        Field depth = state.getClass().getDeclaredField(field);
        depth.setAccessible(true);
        return depth.getInt(state);
    }

    private static void assertNoInitializerRuns(String where) throws Exception {
        assertEquals(0, depth(JmcRefusal.class, "ENUM_INITIALIZERS", null), where);
        assertEquals(0, depth(StaticInit.class, "RUN_ONCE", "depth"), where);
    }

    /**
     * Loads the enum twice: its own handler still gets the exception first and the class is usable,
     * or the exception comes out as it was thrown. The runtime then counts no initialiser.
     */
    private static void assertRuns(byte[] catching, byte[] throwing, String where)
            throws Exception {
        assertNoInitializerRuns("before, " + where);
        Files usable = new Files().with("made/Throwing", catching);
        Class<?> type = Class.forName("made.Throwing", true, usable);
        assertEquals(1, type.getField("caught").getInt(null), where);
        assertNoInitializerRuns("caught, " + where);
        Files failing = new Files().with("made/Throwing", throwing);
        ExceptionInInitializerError error =
                assertThrows(
                        ExceptionInInitializerError.class,
                        () -> Class.forName("made.Throwing", true, failing),
                        where);
        assertEquals(IllegalStateException.class, error.getCause().getClass(), where);
        assertNoInitializerRuns("thrown, " + where);
    }

    /** Version 49 has no frames, 50 may have them and 61 must. */
    private static final int[] VERSIONS = {Opcodes.V1_5, Opcodes.V1_6, Opcodes.V17};

    @Test
    void initializerThatThrowsInEveryVersion() throws Exception {
        for (int version : VERSIONS) {
            byte[] catching = addCalls(throwing(version, true));
            assertBracketed(catching, 1);
            assertEquals(
                    "java/lang/IllegalStateException",
                    node(catching).methods.get(0).tryCatchBlocks.get(0).type);
            assertRuns(catching, addCalls(throwing(version, false)), "version " + version);
        }
    }

    /**
     * With managed statics the initialiser gets the calls of an initialiser that runs once around
     * these. An exception reaches the inner handler, whose own throw is only in the range of
     * the outer one, so each end is told once.
     */
    @Test
    void initializerWithBothPairsOfCalls() throws Exception {
        for (int version : VERSIONS) {
            byte[] catching = transform(throwing(version, true), InstrumentationLevel.FULL, true);
            byte[] throwing = transform(throwing(version, false), InstrumentationLevel.FULL, true);
            MethodNode initializer = node(catching).methods.get(0);
            assertEquals(3, initializer.tryCatchBlocks.size());
            List<String> told = new ArrayList<>();
            for (AbstractInsnNode instruction : initializer.instructions) {
                if (instruction instanceof MethodInsnNode call
                        && (call.name.startsWith("enumInitializer")
                                || call.name.endsWith("RunOnce"))) {
                    told.add(call.name);
                }
            }
            assertEquals(
                    List.of(
                            "enterRunOnce",
                            "enumInitializerBegins",
                            "enumInitializerEnds",
                            "exitRunOnce",
                            "enumInitializerEnds",
                            "exitRunOnce"),
                    told);
            assertRuns(catching, throwing, "version " + version);
        }
    }

    /**
     * With both pairs of calls, the end of the outer pair stands before the return and in the range
     * of the inner handler, after the inner end. It can throw, and the handler then tells the inner
     * end again. Such an end must change nothing, or accesses of this thread are never reported.
     */
    @Test
    void initializerThatEndsTwice() throws Exception {
        assertNoInitializerRuns("before");
        JmcRefusal.enumInitializerBegins();
        JmcRefusal.enumInitializerEnds();
        JmcRefusal.enumInitializerEnds();
        int left = depth(JmcRefusal.class, "ENUM_INITIALIZERS", null);
        if (left < 0) {
            // The other tests can run in this thread.
            JmcRefusal.enumInitializerBegins();
        }
        assertEquals(0, left);
    }
}
