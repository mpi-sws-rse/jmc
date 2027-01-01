package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.FrameNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.JumpInsnNode;
import org.objectweb.asm.tree.LabelNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LineNumberNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * Which classes are taken for the table that the compiler adds for a switch on an enum, and what
 * the agent does with one.
 */
class JmcSwitchTableTest {

    private static final String TABLE = "made/Outer$1";
    private static final String ARRAY = "$SwitchMap$made$Color";
    private static final String COLOR = "made/Color";
    private static final int ARRAY_FLAGS =
            Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC;

    enum Op {
        ONE,
        TWO
    }

    /** Has a switch on an enum of the program and one on an enum of the JDK. */
    static class Switcher {
        int seen;

        static int number(Op op) {
            switch (op) {
                case ONE:
                    return 1;
                case TWO:
                    return 2;
                default:
                    return 9;
            }
        }

        void note(TimeUnit unit) {
            seen =
                    switch (unit) {
                        case SECONDS -> 1;
                        case DAYS -> 2;
                        default -> 9;
                    };
        }
    }

    private static byte[] classFile(String internalName) throws IOException {
        ClassLoader loader = JmcSwitchTableTest.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(internalName + ".class")) {
            return in.readAllBytes();
        }
    }

    private static byte[] classFile(Class<?> type) throws IOException {
        return classFile(internal(type));
    }

    private static String internal(Class<?> type) {
        return type.getName().replace('.', '/');
    }

    private static ClassNode node(byte[] file) {
        ClassNode node = new ClassNode();
        new ClassReader(file).accept(node, 0);
        return node;
    }

    /** The class with the arrays that {@link Switcher} reads. */
    private static byte[] compiledTable() throws IOException {
        Set<String> owners = new TreeSet<>();
        for (MethodNode method : node(classFile(Switcher.class)).methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof FieldInsnNode access
                        && access.name.startsWith("$SwitchMap$")) {
                    owners.add(access.owner);
                }
            }
        }
        assertEquals(1, owners.size(), owners.toString());
        return classFile(owners.iterator().next());
    }

    /** Makes a table for constants with the numbers, as the compiler does. */
    private static byte[] made(int... numbers) {
        ClassWriter writer = new ClassWriter(0);
        // This version needs no stack map frames.
        writer.visit(
                Opcodes.V1_5,
                Opcodes.ACC_SUPER | Opcodes.ACC_SYNTHETIC,
                TABLE,
                null,
                "java/lang/Object",
                null);
        writer.visitField(ARRAY_FLAGS, ARRAY, "[I", null, null).visitEnd();
        MethodVisitor code =
                writer.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        code.visitCode();
        code.visitMethodInsn(
                Opcodes.INVOKESTATIC, COLOR, "values", "()[L" + COLOR + ";", false);
        code.visitInsn(Opcodes.ARRAYLENGTH);
        code.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT);
        code.visitFieldInsn(Opcodes.PUTSTATIC, TABLE, ARRAY, "[I");
        for (int number : numbers) {
            Label start = new Label();
            Label end = new Label();
            Label handler = new Label();
            Label next = new Label();
            code.visitTryCatchBlock(start, end, handler, "java/lang/NoSuchFieldError");
            code.visitLabel(start);
            code.visitFieldInsn(Opcodes.GETSTATIC, TABLE, ARRAY, "[I");
            code.visitFieldInsn(Opcodes.GETSTATIC, COLOR, "C" + number, "L" + COLOR + ";");
            code.visitMethodInsn(Opcodes.INVOKEVIRTUAL, COLOR, "ordinal", "()I", false);
            if (number <= 5) {
                code.visitInsn(Opcodes.ICONST_0 + number);
            } else {
                code.visitIntInsn(
                        number <= Byte.MAX_VALUE ? Opcodes.BIPUSH : Opcodes.SIPUSH, number);
            }
            code.visitInsn(Opcodes.IASTORE);
            code.visitLabel(end);
            code.visitJumpInsn(Opcodes.GOTO, next);
            code.visitLabel(handler);
            code.visitVarInsn(Opcodes.ASTORE, 0);
            code.visitLabel(next);
        }
        code.visitInsn(Opcodes.RETURN);
        code.visitMaxs(3, 1);
        code.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /** Asserts that a table is recognized, and is not after the one change. */
    private static void assertNotAfter(String what, Consumer<ClassNode> change) {
        byte[] file = made(1, 2);
        assertTrue(JmcSwitchTable.is(file), "without the change");
        ClassNode node = node(file);
        change.accept(node);
        ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        assertFalse(JmcSwitchTable.is(writer.toByteArray()), what);
    }

    private static MethodNode initializer(ClassNode node) {
        return node.methods.get(0);
    }

    /** The first instruction of the initializer with the opcode. */
    private static AbstractInsnNode first(ClassNode node, int opcode) {
        for (AbstractInsnNode instruction : initializer(node).instructions) {
            if (instruction.getOpcode() == opcode) {
                return instruction;
            }
        }
        throw new AssertionError("no instruction " + opcode);
    }

    /** Asserts that a table is not recognized with one more instruction at its beginning. */
    private static void assertNotWith(String what, AbstractInsnNode added) {
        assertNotAfter(what, node -> initializer(node).instructions.insert(added));
    }

    /** Asserts that a table is not recognized with another instruction for the first of a kind. */
    private static void assertNotWithInstead(String what, int opcode, AbstractInsnNode other) {
        assertNotAfter(
                what, node -> initializer(node).instructions.set(first(node, opcode), other));
    }

    /** One class with two arrays, for enums inside and outside the program. */
    @Test
    void tableOfTheCompiler() throws Exception {
        byte[] table = compiledTable();
        assertEquals(2, node(table).fields.size());
        assertTrue(JmcSwitchTable.is(table));
    }

    /** The class with the switches and the enum are ordinary classes. */
    @Test
    void classesAroundTheTable() throws Exception {
        assertFalse(JmcSwitchTable.is(classFile(Switcher.class)));
        assertFalse(JmcSwitchTable.is(classFile(Op.class)));
        assertFalse(JmcSwitchTable.is(classFile(JmcSwitchTableTest.class)));
    }

    /** The compiler has several instructions for a number, depending on its size. */
    @Test
    void numbersOfEverySize() {
        assertTrue(JmcSwitchTable.is(made(1, 2, 3, 4, 5, 6, 127, 128, 2000)));
    }

    private static byte[] transform(
            byte[] file, InstrumentationLevel level, boolean readValues, boolean managed) {
        return JmcVisitor.transform(
                file,
                level,
                readValues,
                managed,
                JmcSwitchTableTest.class.getClassLoader(),
                name -> true,
                name -> null);
    }

    /** With managed static initialization the table gets the calls that an enum gets. */
    @Test
    void managedTableGetsTheCallsOfAnEnum() throws Exception {
        for (byte[] table : List.of(compiledTable(), made(1, 2, 6), made())) {
            byte[] expected = JmcVisitor.staticUseCalls(table);
            for (InstrumentationLevel level : InstrumentationLevel.values()) {
                for (boolean readValues : new boolean[] {false, true}) {
                    String where = level + ", readValues " + readValues;
                    // Clears the answer for an earlier class.
                    JmcVisitor.lastGotOnlyCalls();
                    assertArrayEquals(expected, transform(table, level, readValues, true), where);
                    assertTrue(JmcVisitor.lastGotOnlyCalls(), where);
                    assertFalse(JmcVisitor.lastGotOnlyCalls(), where + ": the answer is cleared");
                }
            }
        }
    }

    /**
     * These calls: around the initializer, and at each constant. The accesses to the array get
     * none. The last call is that of the handler for every throwable.
     */
    @Test
    void callsInAManagedTable() {
        byte[] changed = transform(made(1, 2), InstrumentationLevel.FULL, false, true);
        JmcVisitor.lastGotOnlyCalls();
        List<String> calls = new ArrayList<>();
        for (AbstractInsnNode instruction : initializer(node(changed)).instructions) {
            if (instruction instanceof MethodInsnNode call
                    && call.owner.startsWith("org/mpi_sws/jmc/runtime/")) {
                calls.add(call.name);
            }
        }
        assertEquals(
                List.of(
                        "enterRunOnce",
                        "ensureField",
                        "read",
                        "ensureField",
                        "read",
                        "exitRunOnce",
                        "exitRunOnce"),
                calls);
    }

    /** Without it the initializer tells when it begins, ends and fails, and is else as before. */
    @Test
    void tableIsBracketed() throws Exception {
        for (byte[] table :
                List.of(
                        compiledTable(),
                        inVersion(compiledTable(), Opcodes.V1_5),
                        inVersion(compiledTable(), Opcodes.V1_6),
                        made(1, 2, 6),
                        made())) {
            for (InstrumentationLevel level : InstrumentationLevel.values()) {
                for (boolean readValues : new boolean[] {false, true}) {
                    String where = level + ", readValues " + readValues;
                    JmcVisitor.lastGotOnlyCalls();
                    byte[] result = transform(table, level, readValues, false);
                    assertTrue(JmcVisitor.lastGotOnlyCalls(), where);
                    assertFalse(JmcVisitor.lastGotOnlyCalls(), where + ": the answer is cleared");
                    assertBracketed(table, result);
                }
            }
        }
    }

    /** Names an instruction that the agent can add; another one by its number. */
    private static String named(AbstractInsnNode instruction) {
        if (instruction instanceof MethodInsnNode call) {
            return call.owner + "." + call.name + call.desc;
        }
        if (instruction instanceof LdcInsnNode constant && constant.cst instanceof Type type) {
            return "class " + type.getInternalName();
        }
        return switch (instruction.getOpcode()) {
            case Opcodes.DUP -> "dup";
            case Opcodes.SWAP -> "swap";
            case Opcodes.ATHROW -> "athrow";
            default -> String.valueOf(instruction.getOpcode());
        };
    }

    /** Asserts that the instructions from a place on are the given ones, and returns them. */
    private static List<AbstractInsnNode> assertAt(
            List<AbstractInsnNode> code, int from, List<String> expected) {
        List<AbstractInsnNode> part = code.subList(from, from + expected.size());
        assertEquals(expected, part.stream().map(JmcSwitchTableTest::named).toList());
        return part;
    }

    /**
     * Asserts that the initializer tells the runtime first that it begins, directly before each
     * return that it ends, and in a last handler, for every throwable, that it fails; and that
     * nothing else is new.
     */
    private static void assertBracketed(byte[] before, byte[] after) {
        ClassNode old = node(before);
        ClassNode changed = node(after);
        assertEquals(header(old), header(changed));
        assertEquals(1, changed.methods.size());
        MethodNode code = initializer(changed);

        List<AbstractInsnNode> real = new ArrayList<>();
        FrameNode lastFrame = null;
        for (AbstractInsnNode instruction : code.instructions) {
            if (instruction.getOpcode() >= 0) {
                real.add(instruction);
            } else if (instruction instanceof FrameNode frame) {
                lastFrame = frame;
            }
        }
        String self = "class " + old.name;
        String events = "org/mpi_sws/jmc/runtime/JmcRuntimeUtils.";
        String order = "org/mpi_sws/jmc/runtime/StaticInitOrder.";
        String endEvent = events + "endStaticInitEventWithoutYield()V";
        List<String> first =
                List.of(
                        self,
                        order + "begin(Ljava/lang/Class;)V",
                        events + "startStaticInitEventWithoutYield()V");
        List<String> atReturn = List.of(endEvent, self, order + "endForGood(Ljava/lang/Class;)V");
        List<String> last =
                List.of(
                        "dup",
                        self,
                        "swap",
                        order + "failed(Ljava/lang/Class;Ljava/lang/Throwable;)V",
                        endEvent,
                        "athrow");
        Set<AbstractInsnNode> added = new HashSet<>();
        added.addAll(assertAt(real, 0, first));
        added.addAll(assertAt(real, real.size() - last.size(), last));
        for (int i = 0; i < real.size(); i++) {
            if (real.get(i).getOpcode() == Opcodes.RETURN) {
                added.addAll(assertAt(real, i - atReturn.size(), atReturn));
            }
        }
        if ((changed.version & 0xFFFF) >= Opcodes.V1_6) {
            assertEquals(List.of("java/lang/Throwable"), lastFrame.stack);
            assertEquals(List.of(), lastFrame.local);
            added.add(lastFrame);
        } else {
            assertNull(lastFrame);
        }

        List<String> expected = described(initializer(old), Set.of());
        int instructions = 0;
        for (AbstractInsnNode instruction : initializer(old).instructions) {
            instructions += instruction.getOpcode() >= 0 ? 1 : 0;
        }
        // The new handler comes after those of the method, so theirs keep their precedence.
        expected.add("handler 0 " + instructions + " " + instructions + " null");
        assertEquals(expected, described(code, added));
    }

    /** What a class has besides the code of its methods. */
    private static List<String> header(ClassNode node) {
        List<String> found = new ArrayList<>();
        found.add(node.version + " " + node.access + " " + node.name + " " + node.superName);
        found.add(node.interfaces + " " + node.sourceFile + " " + node.nestHostClass);
        found.add(node.outerClass + " " + node.innerClasses.size());
        for (FieldNode field : node.fields) {
            found.add(field.access + " " + field.name + " " + field.desc + " " + field.value);
        }
        for (MethodNode method : node.methods) {
            found.add(method.access + " " + method.name + " " + method.desc);
        }
        return found;
    }

    /**
     * The instructions, line numbers, frames and handlers of a method, without some of its nodes. A
     * place in the code is given by the number of instructions before it that are not left out.
     */
    private static List<String> described(MethodNode method, Set<AbstractInsnNode> without) {
        Map<LabelNode, Integer> places = new HashMap<>();
        int place = 0;
        for (AbstractInsnNode node : method.instructions) {
            if (node instanceof LabelNode label) {
                places.put(label, place);
            } else if (node.getOpcode() >= 0 && !without.contains(node)) {
                place++;
            }
        }
        List<String> found = new ArrayList<>();
        place = 0;
        for (AbstractInsnNode node : method.instructions) {
            if (without.contains(node) || node instanceof LabelNode) {
                continue;
            }
            String text = place + ": " + node.getOpcode();
            if (node instanceof FieldInsnNode field) {
                text += " " + field.owner + "." + field.name + " " + field.desc;
            } else if (node instanceof MethodInsnNode call) {
                text += " " + call.owner + "." + call.name + call.desc + " " + call.itf;
            } else if (node instanceof IntInsnNode number) {
                text += " " + number.operand;
            } else if (node instanceof LdcInsnNode constant) {
                text += " " + constant.cst;
            } else if (node instanceof VarInsnNode variable) {
                text += " " + variable.var;
            } else if (node instanceof JumpInsnNode jump) {
                text += " to " + places.get(jump.label);
            } else if (node instanceof LineNumberNode line) {
                text += " line " + line.line;
            } else if (node instanceof FrameNode frame) {
                text += " frame " + frame.type + " " + frame.local + " " + frame.stack;
            } else {
                assertTrue(node instanceof InsnNode, "another instruction " + text);
            }
            found.add(text);
            if (node.getOpcode() >= 0) {
                place++;
            }
        }
        for (TryCatchBlockNode block : method.tryCatchBlocks) {
            found.add(
                    "handler "
                            + places.get(block.start)
                            + " "
                            + places.get(block.end)
                            + " "
                            + places.get(block.handler)
                            + " "
                            + block.type);
        }
        return found;
    }

    /** Defines the table from the given bytes, and this class and its other parts from files. */
    private static final class TableLoader extends ClassLoader {
        private final String table;
        private final byte[] file;

        TableLoader(byte[] file) {
            super(JmcSwitchTableTest.class.getClassLoader());
            this.table = node(file).name.replace('/', '.');
            this.file = file;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (!name.startsWith(JmcSwitchTableTest.class.getName())) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded != null) {
                    return loaded;
                }
                try {
                    byte[] bytes = name.equals(table) ? file : classFile(name.replace('.', '/'));
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }
        }
    }

    /** The same class in a class file of another version; one before Java 6 has no frames. */
    private static byte[] inVersion(byte[] file, int other) {
        ClassWriter writer = new ClassWriter(0);
        new ClassReader(file)
                .accept(
                        new ClassVisitor(Opcodes.ASM9, writer) {
                            @Override
                            public void visit(
                                    int version,
                                    int access,
                                    String name,
                                    String signature,
                                    String superName,
                                    String[] interfaces) {
                                super.visit(
                                        other, access, name, signature, superName, interfaces);
                            }
                        },
                        other < Opcodes.V1_6 ? ClassReader.SKIP_FRAMES : 0);
        return writer.toByteArray();
    }

    /** Asserts that the JVM verifies the compiled table and fills both arrays, outside a check. */
    private static void assertRuns(byte[] changed, String where) throws Exception {
        TableLoader loader = new TableLoader(changed);
        Class<?> loaded = Class.forName(loader.table, true, loader);
        assertSame(loader, loaded.getClassLoader(), where);
        int[] ofUnits = new int[TimeUnit.values().length];
        ofUnits[TimeUnit.SECONDS.ordinal()] = 1;
        ofUnits[TimeUnit.DAYS.ordinal()] = 2;
        int fields = 0;
        for (Field field : loaded.getDeclaredFields()) {
            field.setAccessible(true);
            int[] expected = field.getName().endsWith("TimeUnit") ? ofUnits : new int[] {1, 2};
            assertArrayEquals(expected, (int[]) field.get(null), where + ", " + field.getName());
            fields++;
        }
        assertEquals(2, fields, where);
    }

    /** The changed table still works, with stack map frames and without. */
    @Test
    void changedTableRuns() throws Exception {
        for (int version : new int[] {Opcodes.V1_5, Opcodes.V1_6, Opcodes.V17}) {
            byte[] table = inVersion(compiledTable(), version);
            for (boolean managed : new boolean[] {false, true}) {
                byte[] changed = transform(table, InstrumentationLevel.FULL, false, managed);
                JmcVisitor.lastGotOnlyCalls();
                assertRuns(changed, "version " + version + ", managed " + managed);
            }
        }
    }

    /** The class with the switches is instrumented like any class. */
    @Test
    void classWithTheSwitchesIsInstrumented() throws Exception {
        byte[] switcher = classFile(Switcher.class);
        for (boolean managed : new boolean[] {false, true}) {
            JmcVisitor.lastGotOnlyCalls();
            byte[] changed = transform(switcher, InstrumentationLevel.FULL, false, managed);
            assertNotSame(switcher, changed, "managed " + managed);
            assertFalse(JmcVisitor.lastGotOnlyCalls(), "managed " + managed);
        }
    }

    /** The class itself: its flags, its superclass and its interfaces. */
    @Test
    void otherClasses() {
        assertNotAfter("not of the compiler", node -> node.access &= ~Opcodes.ACC_SYNTHETIC);
        assertNotAfter("an enum", node -> node.access |= Opcodes.ACC_ENUM);
        assertNotAfter(
                "an interface",
                node ->
                        node.access =
                                Opcodes.ACC_INTERFACE
                                        | Opcodes.ACC_ABSTRACT
                                        | Opcodes.ACC_SYNTHETIC);
        assertNotAfter("another superclass", node -> node.superName = "made/Base");
        assertNotAfter("an interface above", node -> node.interfaces = List.of("made/Face"));
    }

    /** The methods: only the initializer. */
    @Test
    void otherMethods() {
        assertNotAfter(
                "another method",
                node -> {
                    MethodNode method =
                            new MethodNode(Opcodes.ACC_STATIC, "other", "()V", null, null);
                    method.instructions.add(new InsnNode(Opcodes.RETURN));
                    node.methods.add(method);
                });
        assertNotAfter("another name", node -> initializer(node).name = "other");
        assertNotAfter("no method", node -> node.methods.clear());
    }

    /** The fields: only arrays that the compiler has named and that nothing can set again. */
    @Test
    void otherFields() {
        assertNotAfter("no field", node -> node.fields.clear());
        assertNotAfter("another type", node -> node.fields.get(0).desc = "[J");
        assertNotAfter("another name", node -> node.fields.get(0).name = "table");
        for (int flag : new int[] {Opcodes.ACC_STATIC, Opcodes.ACC_FINAL, Opcodes.ACC_SYNTHETIC}) {
            assertNotAfter("without the flag " + flag, node -> node.fields.get(0).access &= ~flag);
        }
        assertNotAfter(
                "a second field with another name",
                node -> node.fields.add(new FieldNode(ARRAY_FLAGS, "table", "[I", null, null)));
        assertNotAfter(
                "the flag for assertions",
                node ->
                        node.fields.add(
                                new FieldNode(
                                        ARRAY_FLAGS, "$assertionsDisabled", "Z", null, null)));
    }

    /** The initializer calls {@code values} and {@code ordinal}, and nothing else. */
    @Test
    void otherCalls() {
        assertNotWith(
                "a call",
                new MethodInsnNode(Opcodes.INVOKESTATIC, "made/Other", "run", "()V", false));
        assertNotWithInstead(
                "values of another type",
                Opcodes.INVOKESTATIC,
                new MethodInsnNode(
                        Opcodes.INVOKESTATIC, COLOR, "values", "()[Lmade/Other;", false));
        assertNotWithInstead(
                "another static method",
                Opcodes.INVOKESTATIC,
                new MethodInsnNode(
                        Opcodes.INVOKESTATIC, COLOR, "some", "()[L" + COLOR + ";", false));
        assertNotWithInstead(
                "another method of the constant",
                Opcodes.INVOKEVIRTUAL,
                new MethodInsnNode(Opcodes.INVOKEVIRTUAL, COLOR, "hashCode", "()I", false));
        assertNotWithInstead(
                "a method of an interface",
                Opcodes.INVOKEVIRTUAL,
                new MethodInsnNode(Opcodes.INVOKEINTERFACE, "made/Face", "ordinal", "()I", true));
    }

    /** The initializer writes its own arrays, and reads these and constants. */
    @Test
    void otherAccesses() {
        assertNotWithInstead(
                "a write to another class",
                Opcodes.PUTSTATIC,
                new FieldInsnNode(Opcodes.PUTSTATIC, "made/Other", ARRAY, "[I"));
        assertNotWithInstead(
                "a write to another field",
                Opcodes.PUTSTATIC,
                new FieldInsnNode(Opcodes.PUTSTATIC, TABLE, "table", "[I"));
        assertNotWithInstead(
                "an array of another class",
                Opcodes.GETSTATIC,
                new FieldInsnNode(Opcodes.GETSTATIC, "made/Other", ARRAY, "[I"));
        assertNotWith(
                "a field that is no constant",
                new FieldInsnNode(Opcodes.GETSTATIC, COLOR, "count", "I"));
        assertNotWith(
                "a constant in another class",
                new FieldInsnNode(Opcodes.GETSTATIC, "made/Other", "RED", "L" + COLOR + ";"));
    }

    /** Instructions that filling an array of numbers does not need. */
    @Test
    void otherInstructions() {
        assertNotWithInstead(
                "an array of another type",
                Opcodes.NEWARRAY,
                new IntInsnNode(Opcodes.NEWARRAY, Opcodes.T_LONG));
        assertNotWith("a text", new LdcInsnNode("text"));
        assertNotWith("a new object", new TypeInsnNode(Opcodes.NEW, "made/Other"));
        assertNotWith("a monitor", new InsnNode(Opcodes.MONITORENTER));
        assertNotWith("a throw", new InsnNode(Opcodes.ATHROW));
        assertNotWith(
                "a write to an object", new FieldInsnNode(Opcodes.PUTFIELD, COLOR, "count", "I"));
    }

    /** The initializer catches only the error for a constant that the enum no longer has. */
    @Test
    void otherHandlers() {
        assertNotAfter(
                "another error",
                node -> initializer(node).tryCatchBlocks.get(1).type = "java/lang/Error");
        assertNotAfter("everything", node -> initializer(node).tryCatchBlocks.get(1).type = null);
    }
}
