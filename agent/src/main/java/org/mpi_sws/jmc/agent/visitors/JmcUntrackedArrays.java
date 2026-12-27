package org.mpi_sws.jmc.agent.visitors;

import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * Lets the methods of a class that the agent otherwise leaves as it is tell the runtime that they use
 * elements of arrays, which are no events there. Not for an array that only the method itself has: one that
 * is being filled where it is made, or the constants of an enum from {@code values()}. Not for the table of
 * a switch over an enum either. The static initializer uses its own arrays before others can have them;
 * there the calls count that give an array to a library, and the arrays of other classes.
 */
final class JmcUntrackedArrays {

    private JmcUntrackedArrays() {}

    /**
     * Finds out where an array comes from. A copy on the stack has the origin of the array, but the copies
     * of a new array have the instruction that copies it, or the one that stores the copy, so that others
     * can have the array.
     */
    private static final class Origins extends SourceInterpreter {
        private final ClassHierarchy hierarchy;

        Origins(ClassHierarchy hierarchy) {
            super(Opcodes.ASM9);
            this.hierarchy = hierarchy;
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode instruction, SourceValue value) {
            int opcode = instruction.getOpcode();
            if (opcode == Opcodes.ALOAD) {
                return value;
            }
            if (opcode != Opcodes.DUP) {
                return super.copyOperation(instruction, value);
            }
            if (!isNew(value, hierarchy)) {
                return value;
            }
            AbstractInsnNode next = code(instruction, AbstractInsnNode::getNext);
            boolean stored =
                    next != null
                            && (next.getOpcode() == Opcodes.PUTSTATIC
                                    || next.getOpcode() == Opcodes.ASTORE);
            return new SourceValue(value.size, stored ? next : instruction);
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode instruction, SourceValue value) {
            return instruction.getOpcode() == Opcodes.CHECKCAST
                    ? value
                    : super.unaryOperation(instruction, value);
        }
    }

    /** The next or previous instruction, without labels, lines and frames. */
    private static AbstractInsnNode code(
            AbstractInsnNode instruction, UnaryOperator<AbstractInsnNode> step) {
        AbstractInsnNode found = step.apply(instruction);
        while (found != null && found.getOpcode() < 0) {
            found = step.apply(found);
        }
        return found;
    }

    /**
     * Adds the notes.
     *
     * @param classFile the class
     * @param level the instrumentation level; with that without accesses to fields nothing is added
     * @param hierarchy the hierarchy of the class
     * @return the class with the notes, or {@code classFile} itself if it needs none
     */
    static byte[] note(byte[] classFile, InstrumentationLevel level, ClassHierarchy hierarchy) {
        if (level == InstrumentationLevel.SYNC_POINTS_ONLY) {
            return classFile;
        }
        ClassReader reader = new ClassReader(classFile);
        ClassNode node = new ClassNode();
        reader.accept(node, 0);
        boolean noted = false;
        boolean isEnum = "java/lang/Enum".equals(node.superName);
        for (MethodNode method : node.methods) {
            if (method.instructions.size() == 0
                    || isEnum
                            && method.desc.equals("()[L" + node.name + ";")
                            && (method.name.equals("$values") || method.name.equals("values"))) {
                continue;
            }
            noted |= note(node.name, method, hierarchy);
        }
        if (!noted) {
            return classFile;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean note(String owner, MethodNode method, ClassHierarchy hierarchy) {
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(new Origins(hierarchy)).analyze(owner, method);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("The code of " + owner + "." + method.name, e);
        }
        AbstractInsnNode[] instructions = method.instructions.toArray();
        boolean noted = false;
        for (int i = 0; i < instructions.length; i++) {
            if (frames[i] != null && isUntracked(owner, method, instructions[i], frames[i], hierarchy)) {
                InsnList note = new InsnList();
                note.add(new LdcInsnNode(owner.replace('/', '.') + "." + method.name));
                note.add(
                        new MethodInsnNode(
                                Opcodes.INVOKESTATIC,
                                "org/mpi_sws/jmc/runtime/JmcArrays",
                                keepsArray(instructions[i]) ? "notTrackedIn" : "notTrackedNow",
                                "(Ljava/lang/String;)V",
                                false));
                method.instructions.insertBefore(instructions[i], note);
                noted = true;
            }
        }
        return noted;
    }

    /** Whether a library can still have the array later; a load, a store or a copy gives it to nobody. */
    private static boolean keepsArray(AbstractInsnNode instruction) {
        return instruction instanceof InvokeDynamicInsnNode
                || instruction instanceof MethodInsnNode call
                        && !call.owner.startsWith("[")
                        && JmcArrayCalls.keepsArray(call.owner, call.name);
    }

    private static boolean isUntracked(
            String owner,
            MethodNode method,
            AbstractInsnNode instruction,
            Frame<SourceValue> frame,
            ClassHierarchy hierarchy) {
        int opcode = instruction.getOpcode();
        boolean load = opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD;
        boolean store = opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE;
        if (load || store) {
            // ASM keeps a long or double as one value of the stack.
            SourceValue array = frame.getStack(frame.getStackSize() - (load ? 2 : 3));
            if (method.name.equals("<clinit>")) {
                return array.insns.stream()
                        .anyMatch(
                                source ->
                                        source instanceof FieldInsnNode field
                                                && field.getOpcode() == Opcodes.GETSTATIC
                                                && !field.owner.equals(owner)
                                                && !isSwitchTable(source));
            }
            return load
                    ? !all(array, source -> isSwitchTable(source) || isValues(source, hierarchy))
                    : !all(array, source -> source.getOpcode() == Opcodes.DUP);
        }
        if (instruction instanceof InvokeDynamicInsnNode dynamic) {
            for (Object argument : dynamic.bsmArgs) {
                if (argument instanceof Handle handle
                        && handle.getTag() >= Opcodes.H_INVOKEVIRTUAL
                        && (handle.getOwner().startsWith("[")
                                || JmcArrayCalls.isUnknown(
                                        hierarchy,
                                        handle.getOwner(),
                                        handle.getName(),
                                        handle.getDesc(),
                                        false,
                                        false))) {
                    return true;
                }
            }
            return false;
        }
        if (!(instruction instanceof MethodInsnNode call)) {
            return false;
        }
        if (call.owner.startsWith("[") && call.name.equals("clone")) {
            return true;
        }
        boolean fresh =
                frame.getStackSize() > 0
                        && isNew(frame.getStack(frame.getStackSize() - 1), hierarchy);
        return JmcArrayCalls.isUnknown(hierarchy, call.owner, call.name, call.desc, false, fresh);
    }

    private static boolean all(SourceValue value, Predicate<AbstractInsnNode> condition) {
        return !value.insns.isEmpty() && value.insns.stream().allMatch(condition);
    }

    /** Whether only the code that goes on with the array has it. */
    private static boolean isNew(SourceValue value, ClassHierarchy hierarchy) {
        return all(
                value,
                source ->
                        source.getOpcode() == Opcodes.NEWARRAY
                                || source.getOpcode() == Opcodes.ANEWARRAY
                                // Origins gives it to the copies of a new array only.
                                || source.getOpcode() == Opcodes.DUP
                                || source instanceof MethodInsnNode call
                                        && JmcArrayCalls.makesArray(
                                                hierarchy,
                                                call.getOpcode(),
                                                call.owner,
                                                call.name,
                                                call.desc));
    }

    /** The compiler's table for a switch over an enum, which only its initializer writes. */
    private static boolean isSwitchTable(AbstractInsnNode source) {
        return source instanceof FieldInsnNode field
                && field.getOpcode() == Opcodes.GETSTATIC
                && (field.name.startsWith("$SwitchMap$")
                        || field.name.startsWith("$EnumSwitchMapping$"));
    }

    /** The constants of an enum, also if a local variable holds them, as in a loop. */
    private static boolean isValues(AbstractInsnNode source, ClassHierarchy hierarchy) {
        AbstractInsnNode made =
                source.getOpcode() == Opcodes.ASTORE
                        ? code(source, AbstractInsnNode::getPrevious)
                        : source;
        return made instanceof MethodInsnNode call
                && JmcArrayCalls.isValues(
                        hierarchy, call.getOpcode(), call.owner, call.name, call.desc);
    }
}
