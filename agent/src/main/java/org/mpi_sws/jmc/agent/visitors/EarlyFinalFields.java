package org.mpi_sws.jmc.agent.visitors;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;

/**
 * Finds the final instance fields that another thread can read before they are written.
 *
 * <p>This needs a constructor that lets its object out before it writes the field: it starts a thread
 * that uses the object, stores the object somewhere, or passes it to a method. Such a field is shared
 * like any other. Every other final field is written before anyone else has the object, so its reads
 * have one possible value, and neither they nor the write have to be reported. Most classes have only
 * such fields.
 *
 * <p>The answer errs to the side of too many fields. Every use of the object in a constructor counts as
 * letting it out, except accesses to its own fields, comparisons and {@code synchronized}. The
 * constructor of the superclass is examined in the same way, and counts if its class file is not
 * found. The constructors of {@code Object}, {@code Record}, {@code Enum} and {@code Thread} do not count.
 * Those of the throwables do: they call {@code fillInStackTrace()}, which a subclass can override.
 *
 * <p>Not found: a write by deserialization, which the report of a check names when the program makes such a
 * call, and one by reflection, which ends the check as not supported.
 */
final class EarlyFinalFields {

    /** The object of the constructor. Compared by identity, unlike other values. */
    private static final class ThisObject extends BasicValue {
        ThisObject() {
            super(Type.getObjectType("java/lang/Object"));
        }

        @Override
        public boolean equals(Object other) {
            return this == other;
        }

        @Override
        public int hashCode() {
            return System.identityHashCode(this);
        }
    }

    private static final BasicValue THIS = new ThisObject();

    /** Constructors of the JDK that do not let the object out. */
    private static final Set<String> HARMLESS =
            Set.of(
                    "java/lang/Object",
                    "java/lang/Record",
                    "java/lang/Enum",
                    "java/lang/Thread");

    private final ClassHierarchy hierarchy;

    private final Map<String, ClassNode> classes = new HashMap<>();

    /**
     * What {@link #of} has found about a constructor.
     *
     * @param finals the final instance fields of the class that it writes
     * @param letsOut whether another thread can have the object before the end of the constructor, which is where Java
     *     guarantees the fields from; known only if it writes one
     */
    record Constructor(Set<String> finals, boolean letsOut) {}

    private final List<Constructor> constructors = new ArrayList<>();

    /** Whether a constructor lets its object out, by class and descriptor. */
    private final Map<String, Boolean> letsOut = new HashMap<>();

    EarlyFinalFields(ClassHierarchy hierarchy) {
        this.hierarchy = hierarchy;
    }

    /**
     * The final instance fields of a class that can be read before they are written.
     *
     * @param reader the class
     * @return the names of the fields. Those that a compiler has added are treated as the others: javac
     *     writes them before the superclass's constructor, Kotlin some of them after it
     */
    Set<String> of(ClassReader reader) {
        ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        classes.put(node.name, node);
        constructors.clear();
        Set<String> candidates = new HashSet<>();
        for (FieldNode field : node.fields) {
            if ((field.access & Opcodes.ACC_FINAL) != 0
                    && (field.access & Opcodes.ACC_STATIC) == 0) {
                candidates.add(field.name);
            }
        }
        Set<String> early = new HashSet<>();
        for (MethodNode method : node.methods) {
            Set<String> written = writes(node, method, null);
            written.retainAll(candidates);
            if (written.isEmpty()) {
                if (method.name.equals("<init>")) {
                    constructors.add(new Constructor(Set.of(), false));
                }
                continue;
            }
            if (!method.name.equals("<init>")) {
                // Allowed in class files before Java 9.
                early.addAll(written);
                continue;
            }
            Body body = analyze(node, method);
            constructors.add(
                    new Constructor(Set.copyOf(written), body == null || !body.exits.isEmpty()));
            if (body == null) {
                early.addAll(written);
            } else {
                written = writes(node, method, body.after(body.exits));
                written.retainAll(candidates);
                early.addAll(written);
            }
        }
        return early;
    }

    /** The constructors of the class in the order of the class file. To be called after {@link #of}. */
    List<Constructor> constructors() {
        return constructors;
    }

    /** The fields of the class that a method writes, at the given places or, if null, at any. */
    private static Set<String> writes(ClassNode node, MethodNode method, Set<Integer> places) {
        Set<String> written = new HashSet<>();
        for (int i = 0; i < method.instructions.size(); i++) {
            AbstractInsnNode insn = method.instructions.get(i);
            if (insn.getOpcode() == Opcodes.PUTFIELD
                    && ((FieldInsnNode) insn).owner.equals(node.name)
                    && (places == null || places.contains(i))) {
                written.add(((FieldInsnNode) insn).name);
            }
        }
        return written;
    }

    /** Whether the object can be in other hands when the constructor returns. */
    private boolean letsOut(String type, String descriptor) {
        if (HARMLESS.contains(type)) {
            return false;
        }
        String key = type + descriptor;
        Boolean known = letsOut.get(key);
        if (known != null) {
            return known;
        }
        letsOut.put(key, true); // for a class file with constructors that call each other
        boolean result = true;
        ClassNode node = classes.computeIfAbsent(type, this::read);
        if (node != null) {
            for (MethodNode method : node.methods) {
                if (method.name.equals("<init>") && method.desc.equals(descriptor)) {
                    Body body = analyze(node, method);
                    result = body == null || !body.exits.isEmpty();
                }
            }
        }
        letsOut.put(key, result);
        return result;
    }

    private ClassNode read(String type) {
        ClassReader reader = hierarchy.reader(type);
        if (reader == null) {
            return null;
        }
        ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return node;
    }

    /** The instructions of a constructor that let its object out, and what can follow each instruction. */
    private static final class Body {
        final Set<Integer> exits = new HashSet<>();
        final Map<Integer, List<Integer>> next = new HashMap<>();

        /** The instructions that can run after one of the given ones, which are included only by a loop. */
        Set<Integer> after(Set<Integer> starts) {
            Set<Integer> reached = new HashSet<>();
            Deque<Integer> open = new ArrayDeque<>(starts);
            while (!open.isEmpty()) {
                for (int following : next.getOrDefault(open.remove(), List.of())) {
                    if (reached.add(following)) {
                        open.add(following);
                    }
                }
            }
            return reached;
        }
    }

    /** Follows the object of a constructor through its code; null if ASM cannot do it. */
    private Body analyze(ClassNode node, MethodNode method) {
        Body body = new Body();
        Analyzer<BasicValue> analyzer =
                new Analyzer<>(new Follower(method, body.exits)) {
                    @Override
                    protected void newControlFlowEdge(int from, int to) {
                        body.next.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
                    }

                    @Override
                    protected boolean newControlFlowExceptionEdge(int from, int to) {
                        body.next.computeIfAbsent(from, k -> new ArrayList<>()).add(to);
                        return true;
                    }
                };
        try {
            analyzer.analyze(node.name, method);
        } catch (AnalyzerException | RuntimeException e) {
            return null;
        }
        return body;
    }

    /** Marks the values that can be the object of the constructor, and notes where it gets out. */
    private final class Follower extends BasicInterpreter {

        private final MethodNode method;
        private final Set<Integer> exits;

        Follower(MethodNode method, Set<Integer> exits) {
            super(Opcodes.ASM9);
            this.method = method;
            this.exits = exits;
        }

        private void out(AbstractInsnNode insn) {
            exits.add(method.instructions.indexOf(insn));
        }

        @Override
        public BasicValue newParameterValue(boolean isInstanceMethod, int local, Type type) {
            return isInstanceMethod && local == 0 ? THIS : super.newValue(type);
        }

        @Override
        public BasicValue unaryOperation(AbstractInsnNode insn, BasicValue value)
                throws AnalyzerException {
            if (value == THIS) {
                switch (insn.getOpcode()) {
                    case Opcodes.CHECKCAST:
                        return THIS;
                    case Opcodes.GETFIELD:
                    case Opcodes.INSTANCEOF:
                    case Opcodes.IFNULL:
                    case Opcodes.IFNONNULL:
                    case Opcodes.MONITORENTER:
                    case Opcodes.MONITOREXIT:
                        break;
                    default:
                        out(insn);
                }
            }
            return super.unaryOperation(insn, value);
        }

        @Override
        public BasicValue binaryOperation(
                AbstractInsnNode insn, BasicValue first, BasicValue second)
                throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.PUTFIELD && second == THIS) {
                out(insn);
            }
            return super.binaryOperation(insn, first, second);
        }

        @Override
        public BasicValue ternaryOperation(
                AbstractInsnNode insn, BasicValue first, BasicValue second, BasicValue third)
                throws AnalyzerException {
            if (third == THIS) {
                out(insn);
            }
            return super.ternaryOperation(insn, first, second, third);
        }

        @Override
        public BasicValue naryOperation(AbstractInsnNode insn, List<? extends BasicValue> values)
                throws AnalyzerException {
            if (insn.getOpcode() == Opcodes.INVOKESPECIAL
                    && ((MethodInsnNode) insn).name.equals("<init>")
                    && values.get(0) == THIS) {
                MethodInsnNode call = (MethodInsnNode) insn;
                if (letsOut(call.owner, call.desc)) {
                    out(insn);
                }
            } else {
                for (BasicValue value : values) {
                    if (value == THIS) {
                        out(insn);
                    }
                }
            }
            return super.naryOperation(insn, values);
        }

        @Override
        public BasicValue merge(BasicValue first, BasicValue second) {
            return first == THIS || second == THIS ? THIS : super.merge(first, second);
        }
    }
}
