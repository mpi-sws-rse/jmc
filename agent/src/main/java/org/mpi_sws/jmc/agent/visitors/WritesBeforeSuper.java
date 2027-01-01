package org.mpi_sws.jmc.agent.visitors;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.BasicInterpreter;
import org.objectweb.asm.tree.analysis.BasicValue;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.Interpreter;

/**
 * Finds the writes of a constructor to its own object before the call of {@code super(...)} or {@code
 * this(...)}.
 *
 * <p>The object cannot be passed to a method then, so such a write cannot be reported; no other thread
 * can see it. The compiler writes the fields for the outer object and captured variables there; from
 * Java 22 on, and in other languages, the source can contain more. The values are followed as the
 * verifier of the JVM does it. The order of the instructions in the class file does not tell: an
 * argument of the call can make other objects of the same class, jump, or throw.
 */
final class WritesBeforeSuper {

    /** A write to a field of the class in a constructor. */
    private record Write(String field, boolean beforeSuper) {}

    /** The object of the constructor before the call. It is equal only to itself. */
    private static final class NewObject extends BasicValue {
        NewObject() {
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

    private static final BasicValue NEW_OBJECT = new NewObject();

    /** For each constructor, in the order of the class file, its writes in that order. */
    private final List<List<Write>> constructors = new ArrayList<>();

    /**
     * Examines a class.
     *
     * @param reader the class
     */
    WritesBeforeSuper(ClassReader reader) {
        ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (MethodNode method : node.methods) {
            if (method.name.equals("<init>")) {
                constructors.add(writes(node.name, method));
            }
        }
    }

    /**
     * Whether a write is one to the object of the constructor before the call.
     *
     * @param constructor the number of the constructor in the class, from 0
     * @param write the number of the write in it, from 0, among those to fields of the class
     * @param field the name of the field
     * @return whether it cannot be reported
     */
    boolean contains(int constructor, int write, String field) {
        Write found = constructors.get(constructor).get(write);
        if (!found.field.equals(field)) {
            throw new IllegalStateException(
                    "Write " + write + " of constructor " + constructor + " is one to " + found.field
                            + ", not to " + field);
        }
        return found.beforeSuper;
    }

    /** The fields of the class that a constructor, given by its number, writes before the call. */
    Set<String> fields(int constructor) {
        return constructors.get(constructor).stream()
                .filter(Write::beforeSuper)
                .map(Write::field)
                .collect(Collectors.toSet());
    }

    private static List<Write> writes(String className, MethodNode method) {
        Frame<BasicValue>[] frames;
        try {
            frames = new Follower().analyze(className, method);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("Cannot follow a constructor of " + className, e);
        }
        List<Write> writes = new ArrayList<>();
        for (int i = 0; i < method.instructions.size(); i++) {
            AbstractInsnNode insn = method.instructions.get(i);
            if (insn.getOpcode() == Opcodes.PUTFIELD
                    && ((FieldInsnNode) insn).owner.equals(className)) {
                // No frame: the instruction is never reached.
                Frame<BasicValue> frame = frames[i];
                writes.add(
                        new Write(
                                ((FieldInsnNode) insn).name,
                                frame != null
                                        && frame.getStack(frame.getStackSize() - 2) == NEW_OBJECT));
            }
        }
        return writes;
    }

    private static final class Follower extends Analyzer<BasicValue> {
        Follower() {
            super(
                    new BasicInterpreter(Opcodes.ASM9) {
                        @Override
                        public BasicValue newParameterValue(
                                boolean isInstanceMethod, int local, Type type) {
                            return local == 0 ? NEW_OBJECT : super.newValue(type);
                        }
                    });
        }

        @Override
        protected Frame<BasicValue> newFrame(int locals, int stack) {
            return new AfterSuper(locals, stack);
        }

        @Override
        protected Frame<BasicValue> newFrame(Frame<? extends BasicValue> frame) {
            return new AfterSuper(frame);
        }
    }

    /** The call of a constructor on the object makes every copy of it an ordinary one. */
    private static final class AfterSuper extends Frame<BasicValue> {
        AfterSuper(int locals, int stack) {
            super(locals, stack);
        }

        AfterSuper(Frame<? extends BasicValue> frame) {
            super(frame);
        }

        @Override
        public void execute(AbstractInsnNode insn, Interpreter<BasicValue> interpreter)
                throws AnalyzerException {
            boolean ofTheObject =
                    insn.getOpcode() == Opcodes.INVOKESPECIAL
                            && ((MethodInsnNode) insn).name.equals("<init>")
                            && getStack(
                                            getStackSize()
                                                    - 1
                                                    - Type.getArgumentTypes(((MethodInsnNode) insn).desc)
                                                            .length)
                                    == NEW_OBJECT;
            super.execute(insn, interpreter);
            if (ofTheObject) {
                for (int i = 0; i < getLocals(); i++) {
                    if (getLocal(i) == NEW_OBJECT) {
                        setLocal(i, BasicValue.REFERENCE_VALUE);
                    }
                }
                for (int i = 0; i < getStackSize(); i++) {
                    if (getStack(i) == NEW_OBJECT) {
                        setStack(i, BasicValue.REFERENCE_VALUE);
                    }
                }
            }
        }
    }
}
