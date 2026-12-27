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

/**
 * Lets the methods of a class that the agent otherwise leaves as it is tell the runtime that they use
 * elements of arrays, which are no events there. Not for an array that {@code values()} of an enum has
 * made or that is being filled where it is made, and not for the table of a switch over an enum. In the
 * static initializer only the calls count that give an array to a library, which can keep it.
 */
final class JmcUntrackedArrays {

    private JmcUntrackedArrays() {}

    /** Finds out where an array comes from, also if a local variable has held it in between. */
    private static final class Origins extends SourceInterpreter {
        Origins() {
            super(Opcodes.ASM9);
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode instruction, SourceValue value) {
            boolean keep =
                    switch (instruction.getOpcode()) {
                        // The copy of a new array fills it; any other copy is the same array.
                        case Opcodes.DUP -> !isNew(value);
                        // From a local variable only what values() has made keeps its origin.
                        case Opcodes.ASTORE, Opcodes.ALOAD -> isValues(value) || isSwitchTable(value);
                        default -> false;
                    };
            return keep ? value : super.copyOperation(instruction, value);
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode instruction, SourceValue value) {
            return instruction.getOpcode() == Opcodes.CHECKCAST
                    ? value
                    : super.unaryOperation(instruction, value);
        }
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
        for (MethodNode method : node.methods) {
            if (method.instructions.size() == 0
                    || method.name.equals("$values")
                    || method.name.equals("values") && method.desc.startsWith("()")) {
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
            frames = new Analyzer<>(new Origins()).analyze(owner, method);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("The code of " + owner + "." + method.name, e);
        }
        AbstractInsnNode[] instructions = method.instructions.toArray();
        boolean noted = false;
        for (int i = 0; i < instructions.length; i++) {
            if (frames[i] != null && isUntracked(method, instructions[i], frames[i], hierarchy)) {
                InsnList note = new InsnList();
                note.add(new LdcInsnNode(owner.replace('/', '.') + "." + method.name));
                note.add(
                        new MethodInsnNode(
                                Opcodes.INVOKESTATIC,
                                "org/mpi_sws/jmc/runtime/JmcArrays",
                                "notTrackedIn",
                                "(Ljava/lang/String;)V",
                                false));
                method.instructions.insertBefore(instructions[i], note);
                noted = true;
            }
        }
        return noted;
    }

    private static boolean isUntracked(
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
            boolean filled = store && all(array, source -> source.getOpcode() == Opcodes.DUP);
            return !filled
                    && !isValues(array)
                    && !isSwitchTable(array)
                    && !method.name.equals("<clinit>");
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
        AbstractInsnNode before = instruction.getPrevious();
        while (before != null && before.getOpcode() < 0) {
            before = before.getPrevious();
        }
        int last = before == null ? -1 : before.getOpcode();
        SourceValue argument =
                frame.getStackSize() == 0 ? null : frame.getStack(frame.getStackSize() - 1);
        // Not if it is stored too: f(field = new int[1]).
        boolean fresh =
                argument != null
                        && last != Opcodes.ASTORE
                        && last != Opcodes.PUTSTATIC
                        && (isNew(argument) || isValues(argument) && last == Opcodes.INVOKESTATIC);
        return JmcArrayCalls.isUnknown(hierarchy, call.owner, call.name, call.desc, false, fresh);
    }

    private static boolean all(SourceValue value, Predicate<AbstractInsnNode> condition) {
        return !value.insns.isEmpty() && value.insns.stream().allMatch(condition);
    }

    private static boolean isNew(SourceValue value) {
        return all(
                value,
                source ->
                        source.getOpcode() == Opcodes.NEWARRAY
                                || source.getOpcode() == Opcodes.ANEWARRAY
                                // Origins gives it to the copies of a new array only.
                                || source.getOpcode() == Opcodes.DUP);
    }

    /** The compiler's table for a switch over an enum, which only its initializer writes. */
    private static boolean isSwitchTable(SourceValue value) {
        return all(
                value,
                source ->
                        source instanceof FieldInsnNode field
                                && field.getOpcode() == Opcodes.GETSTATIC
                                && (field.name.startsWith("$SwitchMap$")
                                        || field.name.startsWith("$EnumSwitchMapping$")));
    }

    private static boolean isValues(SourceValue value) {
        return all(
                value,
                source ->
                        source instanceof MethodInsnNode call
                                && JmcArrayCalls.isValues(
                                        call.getOpcode(), call.owner, call.name, call.desc));
    }
}
