package org.mpi_sws.jmc.agent.visitors;

import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * Lets the methods of a class that the agent otherwise leaves as it is tell the runtime that they use
 * elements of arrays, which are no events there. Not in the static initializer, and not for an array that
 * {@code values()} of an enum has made or that is being filled where it is made.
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
            return instruction.getOpcode() == Opcodes.DUP
                    ? super.copyOperation(instruction, value)
                    : value;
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
                    || method.name.equals("<clinit>")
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
            if (frames[i] != null && isUntracked(owner, instructions[i], frames[i], hierarchy)) {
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
            String owner,
            AbstractInsnNode instruction,
            Frame<SourceValue> frame,
            ClassHierarchy hierarchy) {
        int opcode = instruction.getOpcode();
        boolean load = opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD;
        boolean store = opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE;
        if (load || store) {
            SourceValue array = frame.getStack(frame.getStackSize() - (load ? 2 : 3));
            return array.insns.isEmpty()
                    || !array.insns.stream()
                            .allMatch(
                                    source ->
                                            store && source.getOpcode() == Opcodes.DUP
                                                    || isValues(owner, source));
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
        boolean fresh =
                last == Opcodes.ANEWARRAY
                        || last == Opcodes.NEWARRAY
                        || last >= Opcodes.IASTORE && last <= Opcodes.SASTORE;
        return JmcArrayCalls.isUnknown(hierarchy, call.owner, call.name, call.desc, fresh);
    }

    private static boolean isValues(String owner, AbstractInsnNode source) {
        return source instanceof MethodInsnNode call
                && call.owner.equals(owner)
                && call.name.equals("values")
                && call.desc.equals("()[" + Type.getObjectType(owner).getDescriptor());
    }
}
