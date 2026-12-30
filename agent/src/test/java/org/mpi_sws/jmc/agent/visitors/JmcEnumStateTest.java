package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/** The calls that report an access to a field of an enum constant that can change. */
class JmcEnumStateTest {

    /** Everything in this package, and the classes that a test makes itself. */
    private static final Predicate<String> SCOPE =
            name -> name.startsWith("org.mpi_sws.jmc.agent.visitors.") || name.startsWith("made.");

    private static final String NOT_FINAL = "it is not final";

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

        String all() {
            return number + text + boxed + unit + other;
        }
    }

    enum Changeable {
        ONE;

        final int[] cells = {1};
        final List<String> list = List.of();
        final Object any = "a";
        final TimeUnit[] units = {};

        int sum() {
            return cells.length + list.size() + any.hashCode() + units.length;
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
                && call.name.equals("enumStateUsed");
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

    /** The constant that the first, second or third instruction of a call puts on the stack. */
    private static String argument(FieldInsnNode access, int index) {
        AbstractInsnNode at = access.getPrevious();
        for (int i = 3; i > index; i--) {
            at = at.getPrevious();
        }
        return (String) ((LdcInsnNode) at).cst;
    }

    /**
     * Lists the accesses to a field with a call directly before them: method, access, and the
     * arguments of the call. Asserts that the class has no other call.
     */
    private static List<String> reported(byte[] file) {
        List<String> found = new ArrayList<>();
        for (MethodNode method : node(file).methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof FieldInsnNode access && isCall(access.getPrevious())) {
                    assertEquals(access.name, argument(access, 1));
                    found.add(
                            method.name
                                    + (access.getOpcode() == Opcodes.GETFIELD ? " get " : " put ")
                                    + argument(access, 0)
                                    + "."
                                    + access.name
                                    + ": "
                                    + argument(access, 2));
                }
            }
        }
        assertEquals(found.size(), calls(file), "a call that is not before a field instruction");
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
                        "next get " + of + ".n: " + NOT_FINAL,
                        "next put " + of + ".n: " + NOT_FINAL,
                        "widen get " + of + ".wide: " + NOT_FINAL,
                        "widen put " + of + ".wide: " + NOT_FINAL,
                        "choose get " + of + ".n: " + NOT_FINAL,
                        "lambda$later$0 get " + of + ".n: " + NOT_FINAL),
                reported(changed));
    }

    /**
     * The JVM verifies the class, whose stack is deeper by three below a long. The constructor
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
                for (int i = 0; i < 5; i++) {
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
        byte[] file = classFile(Values.class);
        assertSame(file, addCalls(file));
    }

    /** The declared type decides, so the list that cannot be changed counts too. */
    @Test
    void finalFieldsOfOtherTypes() throws Exception {
        String of = "sum get " + Changeable.class.getName();
        assertEquals(
                sorted(
                        of + ".cells: its type int[] can be changed",
                        of + ".list: its type java.util.List can be changed",
                        of + ".any: its type java.lang.Object can be changed",
                        of + ".units: its type java.util.concurrent.TimeUnit[] can be changed"),
                reported(addCalls(classFile(Changeable.class))));
    }

    /** One field of the constant's own class, and twice the one of the enum. */
    @Test
    void constantWithABody() throws Exception {
        String of = Body.class.getName();
        assertEquals(
                sorted(
                        "get get " + of + "$1.own: " + NOT_FINAL,
                        "get get " + of + ".n: " + NOT_FINAL,
                        "get get " + of + ".n: " + NOT_FINAL),
                reported(addCalls(classFile(internal(Body.class) + "$1"))));
    }

    @Test
    void innerClassOfAnEnum() throws Exception {
        assertEquals(
                List.of("get get " + Outer.class.getName() + ".n: " + NOT_FINAL),
                reported(addCalls(classFile(Outer.Inner.class))));
    }

    /** The constructor of a class that is no enum can run in every execution. */
    @Test
    void callsInAnotherClass() throws Exception {
        String of = Counter.class.getName();
        assertEquals(
                sorted(
                        "<init> put " + of + ".n: " + NOT_FINAL,
                        "<init> get " + of + ".n: " + NOT_FINAL,
                        "read get " + of + ".n: " + NOT_FINAL),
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
                byte[] counter = transform(Counter.class, level, managed);
                byte[] user = transform(User.class, level, managed);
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

    private static byte[] transform(Class<?> type, InstrumentationLevel level, boolean managed)
            throws IOException {
        try {
            return JmcVisitor.transform(
                    classFile(type), level, false, managed, new Files(), SCOPE, name -> null);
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

    /** The version stays, and the stack holds the constant below the three texts: four. */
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
            assertEquals(List.of("read get made.Constant.n: " + NOT_FINAL), reported(changed));
            ClassNode node = node(changed);
            assertEquals(version, node.version);
            assertEquals(4, node.methods.get(0).maxStack, "version " + version);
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
}
