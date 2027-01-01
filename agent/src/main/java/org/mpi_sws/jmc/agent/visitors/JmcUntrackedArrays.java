package org.mpi_sws.jmc.agent.visitors;

import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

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
        /** The origin of every parameter; without one it would be lost where branches meet. */
        private static final AbstractInsnNode CALLER = new InsnNode(Opcodes.NOP);

        private final ClassHierarchy hierarchy;
        /** What each instruction stores in a local variable; the last analysis of it knows all origins. */
        private final Map<AbstractInsnNode, SourceValue> stored = new HashMap<>();

        Origins(ClassHierarchy hierarchy) {
            super(Opcodes.ASM9);
            this.hierarchy = hierarchy;
        }

        @Override
        public SourceValue newParameterValue(boolean isInstanceMethod, int local, Type type) {
            return new SourceValue(type.getSize(), CALLER);
        }

        @Override
        public SourceValue copyOperation(AbstractInsnNode instruction, SourceValue value) {
            int opcode = instruction.getOpcode();
            if (opcode == Opcodes.ALOAD) {
                return value;
            }
            if (opcode == Opcodes.ASTORE) {
                stored.put(instruction, value);
            }
            if (opcode != Opcodes.DUP) {
                return super.copyOperation(instruction, value);
            }
            if (!isNew(value, hierarchy)) {
                return value;
            }
            AbstractInsnNode next = next(instruction);
            boolean isStored =
                    next != null
                            && (next.getOpcode() == Opcodes.PUTSTATIC
                                    || next.getOpcode() == Opcodes.ASTORE);
            return new SourceValue(value.size, isStored ? next : instruction);
        }

        /** The origins of the array before it was stored in local variables. */
        Set<AbstractInsnNode> first(SourceValue array) {
            Set<AbstractInsnNode> found = new HashSet<>();
            Set<AbstractInsnNode> seen = new HashSet<>();
            Deque<AbstractInsnNode> open = new ArrayDeque<>(array.insns);
            while (!open.isEmpty()) {
                AbstractInsnNode source = open.remove();
                if (seen.add(source)) {
                    SourceValue value = stored.get(source);
                    if (value == null || value.insns.isEmpty()) {
                        found.add(source);
                    } else {
                        open.addAll(value.insns);
                    }
                }
            }
            return found;
        }

        @Override
        public SourceValue unaryOperation(AbstractInsnNode instruction, SourceValue value) {
            return instruction.getOpcode() == Opcodes.CHECKCAST
                    ? value
                    : super.unaryOperation(instruction, value);
        }
    }

    /** The next instruction, without labels, lines and frames. */
    private static AbstractInsnNode next(AbstractInsnNode instruction) {
        AbstractInsnNode found = instruction.getNext();
        while (found != null && found.getOpcode() < 0) {
            found = found.getNext();
        }
        return found;
    }

    /**
     * Adds the notes.
     *
     * @param classFile the class
     * @param level the instrumentation level; with that without accesses to fields nothing is added
     * @param hierarchy the hierarchy of the class
     * @param showsAccesses whether the runtime gets the arrays and the indexes too, to look for races; not for a
     *     class that is named as a limit anyway
     * @return the class with the notes, or {@code classFile} itself if it needs none
     */
    static byte[] note(
            byte[] classFile, InstrumentationLevel level, ClassHierarchy hierarchy, boolean showsAccesses) {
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
            noted |= note(node.name, method, hierarchy, showsAccesses);
        }
        if (!noted) {
            return classFile;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean note(
            String owner, MethodNode method, ClassHierarchy hierarchy, boolean showsAccesses) {
        Origins origins = new Origins(hierarchy);
        Frame<SourceValue>[] frames;
        try {
            frames = new Analyzer<>(origins).analyze(owner, method);
        } catch (AnalyzerException e) {
            throw new IllegalStateException("The code of " + owner + "." + method.name, e);
        }
        AbstractInsnNode[] instructions = method.instructions.toArray();
        boolean noted = false;
        for (int i = 0; i < instructions.length; i++) {
            if (frames[i] != null && isUntracked(owner, method, instructions[i], frames[i], origins)) {
                InsnList note = new InsnList();
                String where = owner.replace('/', '.') + "." + method.name;
                note.add(new LdcInsnNode(where));
                note.add(
                        new MethodInsnNode(
                                Opcodes.INVOKESTATIC,
                                "org/mpi_sws/jmc/runtime/JmcArrays",
                                noteFor(
                                        instructions[i],
                                        hierarchy,
                                        showsAccesses && !method.name.equals("<clinit>")),
                                "(Ljava/lang/String;)V",
                                false));
                if (showsAccesses && (isLoad(instructions[i]) || isStore(instructions[i]))) {
                    showAccess(note, instructions[i], where);
                }
                method.instructions.insertBefore(instructions[i], note);
                noted = true;
            } else if (frames[i] != null && instructions[i] instanceof MethodInsnNode call) {
                MethodNode note = new MethodNode();
                if (JmcArrayCalls.noteObjects(
                        note,
                        hierarchy,
                        call.owner,
                        call.name,
                        call.desc,
                        isLastNew(frames[i], hierarchy))) {
                    method.instructions.insertBefore(call, note.instructions);
                    noted = true;
                }
            }
        }
        return noted;
    }

    /**
     * The method of {@code JmcArrays} that notes the instruction. A call that would be replaced elsewhere makes
     * events in other classes, so it is a limit here ({@code isLimit}), but not in a static initializer, which
     * mostly fills arrays of its own. A load or store is shown by {@link #showAccess}.
     */
    private static String noteFor(
            AbstractInsnNode instruction, ClassHierarchy hierarchy, boolean isLimit) {
        if (keepsArray(instruction)) {
            return "notTrackedIn";
        }
        if (isLimit && instruction instanceof MethodInsnNode call) {
            MethodNode events = new MethodNode();
            JmcArrayCalls.replace(events, hierarchy, call.getOpcode(), call.owner, call.name, call.desc);
            return events.instructions.size() > 0 ? "notTrackedHere" : "notTrackedNow";
        }
        return "notTrackedNow";
    }

    private static boolean isLoad(AbstractInsnNode instruction) {
        return instruction.getOpcode() >= Opcodes.IALOAD && instruction.getOpcode() <= Opcodes.SALOAD;
    }

    private static boolean isStore(AbstractInsnNode instruction) {
        return instruction.getOpcode() >= Opcodes.IASTORE && instruction.getOpcode() <= Opcodes.SASTORE;
    }

    /** Tells the runtime the array and the index of a load or a store, which stay on the stack. */
    private static void showAccess(InsnList added, AbstractInsnNode access, String where) {
        boolean store = isStore(access);
        boolean wide = access.getOpcode() == Opcodes.LASTORE || access.getOpcode() == Opcodes.DASTORE;
        if (store) {
            // array, index, value -> value, array, index
            added.add(new InsnNode(wide ? Opcodes.DUP2_X2 : Opcodes.DUP_X2));
            added.add(new InsnNode(wide ? Opcodes.POP2 : Opcodes.POP));
        }
        // a copy of the array and the index; for a store the first ones go below the value again
        added.add(new InsnNode(!store ? Opcodes.DUP2 : wide ? Opcodes.DUP2_X2 : Opcodes.DUP2_X1));
        added.add(new LdcInsnNode(where));
        added.add(
                new MethodInsnNode(
                        Opcodes.INVOKESTATIC,
                        "org/mpi_sws/jmc/runtime/JmcArrays",
                        store ? "plainStore" : "plainLoad",
                        "(Ljava/lang/Object;ILjava/lang/String;)V",
                        false));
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
            Origins origins) {
        ClassHierarchy hierarchy = origins.hierarchy;
        boolean load = isLoad(instruction);
        if (load || isStore(instruction)) {
            // ASM keeps a long or double as one value of the stack.
            SourceValue array = frame.getStack(frame.getStackSize() - (load ? 2 : 3));
            if (method.name.equals("<clinit>")) {
                return origins.first(array).stream()
                        .anyMatch(
                                source ->
                                        source instanceof FieldInsnNode field
                                                && field.getOpcode() == Opcodes.GETSTATIC
                                                && !field.owner.equals(owner)
                                                && !isSwitchTable(source));
            }
            return load
                    ? !all(
                            origins.first(array),
                            source -> isSwitchTable(source) || isValues(source, hierarchy))
                    : !all(array.insns, source -> source.getOpcode() == Opcodes.DUP);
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
        return JmcArrayCalls.isUnknown(
                hierarchy, call.owner, call.name, call.desc, false, isLastNew(frame, hierarchy));
    }

    /** Whether the value on top of the stack, the last argument of a call, is a new array. */
    private static boolean isLastNew(Frame<SourceValue> frame, ClassHierarchy hierarchy) {
        return frame.getStackSize() > 0
                && isNew(frame.getStack(frame.getStackSize() - 1), hierarchy);
    }

    private static boolean all(
            Set<AbstractInsnNode> sources, Predicate<AbstractInsnNode> condition) {
        return !sources.isEmpty() && sources.stream().allMatch(condition);
    }

    /** Whether only the code that goes on with the array has it. */
    private static boolean isNew(SourceValue value, ClassHierarchy hierarchy) {
        return all(
                value.insns,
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

    private static boolean isValues(AbstractInsnNode source, ClassHierarchy hierarchy) {
        return source instanceof MethodInsnNode call
                && JmcArrayCalls.isValues(
                        hierarchy, call.getOpcode(), call.owner, call.name, call.desc);
    }
}
