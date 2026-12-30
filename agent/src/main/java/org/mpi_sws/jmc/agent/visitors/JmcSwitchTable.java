package org.mpi_sws.jmc.agent.visitors;

import java.util.LinkedHashSet;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;

/**
 * Recognizes the class that {@code javac} adds for a {@code switch} on an enum: it has no source,
 * holds one array of numbers for each enum that the surrounding class switches on, and fills the
 * arrays in its static initializer from the constants of those enums.
 *
 * <p>Such a class stays as it is. Its initializer runs once for the JVM, at the first such
 * {@code switch}, and what it stores depends on the enums only, so every execution finds the same
 * arrays. With events inside, the initializer could give the turn to a second thread that comes
 * to its first {@code switch} and then waits in the JVM for the initialization to end, which the
 * first thread cannot end without the turn.
 *
 * <p>Limits. Only the form of {@code javac} is recognized; a class that another compiler adds for
 * the same purpose is instrumented like any class. The initializer calls {@code values()} of each
 * enum, which can be the first use of that enum: then the initializer of the enum runs inside,
 * and it can make events. Whoever leaves such a class as it is has to know that its enums are in
 * use already ({@link #enums}); one that is loaded but not yet initialized is not told apart.
 */
final class JmcSwitchTable {

    private static final String PREFIX = "$SwitchMap$";

    private JmcSwitchTable() {}

    /**
     * Whether a class file is such a class: a class without source and with {@code Object} above
     * it, whose fields are all static final arrays of {@code int} that the compiler added and
     * named for a {@code switch}, and whose only method is a static initializer that does nothing
     * but make those arrays and store into them the numbers for the constants of enums.
     *
     * @param classFile the class file
     * @return whether the class is one that the compiler added for a {@code switch} on an enum
     */
    static boolean is(byte[] classFile) {
        ClassReader reader = new ClassReader(classFile);
        if ((reader.getAccess() & Opcodes.ACC_SYNTHETIC) == 0
                || (reader.getAccess() & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ENUM)) != 0
                || !"java/lang/Object".equals(reader.getSuperName())
                || reader.getInterfaces().length != 0) {
            return false;
        }
        ClassNode node = new ClassNode();
        reader.accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        if (node.fields.isEmpty() || node.methods.size() != 1) {
            return false;
        }
        int needed = Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC;
        for (FieldNode field : node.fields) {
            if ((field.access & needed) != needed
                    || !field.desc.equals("[I")
                    || !field.name.startsWith(PREFIX)) {
                return false;
            }
        }
        MethodNode initializer = node.methods.get(0);
        if (!initializer.name.equals("<clinit>")) {
            return false;
        }
        for (TryCatchBlockNode handled : initializer.tryCatchBlocks) {
            // A constant that the enum no longer has: the compiler lets its number out.
            if (!"java/lang/NoSuchFieldError".equals(handled.type)) {
                return false;
            }
        }
        for (AbstractInsnNode instruction : initializer.instructions) {
            if (!isOfATable(instruction, node.name)) {
                return false;
            }
        }
        return true;
    }

    /**
     * The enums whose constants the initializer of such a class reads.
     *
     * @param classFile a class for which {@link #is} holds
     * @return the internal names of the enums
     */
    static Set<String> enums(byte[] classFile) {
        Set<String> enums = new LinkedHashSet<>();
        ClassNode node = new ClassNode();
        new ClassReader(classFile).accept(node, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        for (MethodNode method : node.methods) {
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction.getOpcode() == Opcodes.INVOKESTATIC) {
                    enums.add(((MethodInsnNode) instruction).owner);
                } else if (instruction.getOpcode() == Opcodes.GETSTATIC
                        && !((FieldInsnNode) instruction).owner.equals(node.name)) {
                    enums.add(((FieldInsnNode) instruction).owner);
                }
            }
        }
        return enums;
    }

    /** Whether an instruction is one that filling such an array needs. */
    private static boolean isOfATable(AbstractInsnNode instruction, String className) {
        int opcode = instruction.getOpcode();
        if (opcode < 0) {
            // A label, a line number or a frame.
            return true;
        }
        switch (opcode) {
            case Opcodes.ICONST_0:
            case Opcodes.ICONST_1:
            case Opcodes.ICONST_2:
            case Opcodes.ICONST_3:
            case Opcodes.ICONST_4:
            case Opcodes.ICONST_5:
            case Opcodes.BIPUSH:
            case Opcodes.SIPUSH:
            case Opcodes.ARRAYLENGTH:
            case Opcodes.IASTORE:
            case Opcodes.GOTO:
            case Opcodes.ASTORE:
            case Opcodes.RETURN:
                return true;
            case Opcodes.LDC:
                return ((LdcInsnNode) instruction).cst instanceof Integer;
            case Opcodes.NEWARRAY:
                return ((IntInsnNode) instruction).operand == Opcodes.T_INT;
            case Opcodes.PUTSTATIC:
                return isOwnArray((FieldInsnNode) instruction, className);
            case Opcodes.GETSTATIC:
                {
                    FieldInsnNode field = (FieldInsnNode) instruction;
                    // One of the arrays, or a constant of an enum: a field of its own type.
                    return isOwnArray(field, className)
                            || field.desc.equals("L" + field.owner + ";");
                }
            case Opcodes.INVOKESTATIC:
                {
                    MethodInsnNode call = (MethodInsnNode) instruction;
                    return call.name.equals("values")
                            && call.desc.equals("()[L" + call.owner + ";");
                }
            case Opcodes.INVOKEVIRTUAL:
                {
                    MethodInsnNode call = (MethodInsnNode) instruction;
                    return call.name.equals("ordinal") && call.desc.equals("()I");
                }
            default:
                return false;
        }
    }

    private static boolean isOwnArray(FieldInsnNode field, String className) {
        return field.owner.equals(className)
                && field.desc.equals("[I")
                && field.name.startsWith(PREFIX);
    }
}
