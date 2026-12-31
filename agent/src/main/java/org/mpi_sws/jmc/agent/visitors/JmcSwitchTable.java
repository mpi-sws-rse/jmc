package org.mpi_sws.jmc.agent.visitors;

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
 * <p>Such a class gets no events for its accesses. Its initializer runs once for the JVM, at
 * the first such {@code switch}, and what it stores depends on the enums only, so every
 * execution finds the same arrays. With events inside, the initializer could give the turn to a
 * second thread that comes to its first {@code switch} and then waits in the JVM for the
 * initialization to end, which the first thread cannot end without the turn.
 *
 * <p>Limits. Only the form of {@code javac} is recognized; a class that another compiler adds for
 * the same purpose is instrumented like any class. The initializer calls {@code values()} of each
 * enum, which can be the first use of that enum: then the initializer of the enum runs inside.
 * If that one makes events, then without managed static initialization a strategy that does not
 * follow the calls that tell the beginning and the end of an initializer can still give the
 * turn to a thread that then waits as described; with it, such a strategy refuses the event.
 */
final class JmcSwitchTable {

    private static final String PREFIX = "$SwitchMap$";

    private static final String RUNTIME = "org/mpi_sws/jmc/runtime/JmcRuntimeUtils";

    private static final String ORDER = "org/mpi_sws/jmc/runtime/StaticInitOrder";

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
     * Lets the static initializer of such a class tell the runtime when it begins and ends, and
     * when it ends with a throwable, and changes nothing else. A strategy that follows these
     * calls gives no other thread the turn between them, which matters if the initializer is
     * the first use of an enum whose own initializer makes events.
     *
     * @param classFile a class for which {@link #is} holds
     * @return the class with these calls
     */
    static byte[] bracketed(byte[] classFile) {
        ClassReader reader = new ClassReader(classFile);
        boolean writesFrames = (reader.readInt(4) & 0xFFFF) >= Opcodes.V1_6;
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        ClassVisitor visitor =
                new ClassVisitor(Opcodes.ASM9, writer) {
                    @Override
                    public MethodVisitor visitMethod(
                            int access,
                            String name,
                            String descriptor,
                            String signature,
                            String[] exceptions) {
                        MethodVisitor next =
                                super.visitMethod(access, name, descriptor, signature, exceptions);
                        Type type = Type.getObjectType(reader.getClassName());
                        return name.equals("<clinit>") ? bracketed(next, type, writesFrames) : next;
                    }
                };
        reader.accept(visitor, 0);
        return writer.toByteArray();
    }

    private static MethodVisitor bracketed(MethodVisitor next, Type type, boolean frames) {
        return new MethodVisitor(Opcodes.ASM9, next) {
            private final Label start = new Label();

            private void call(String method) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, method, "()V", false);
            }

            private void order(String method) {
                super.visitLdcInsn(type);
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC, ORDER, method, "(Ljava/lang/Class;)V", false);
            }

            @Override
            public void visitCode() {
                super.visitCode();
                order("begin");
                // From here on a throwable is a failed initializer, also one of the call below.
                super.visitLabel(start);
                call("startStaticInitEventWithoutYield");
            }

            @Override
            public void visitInsn(int opcode) {
                if (opcode == Opcodes.RETURN) {
                    call("endStaticInitEventWithoutYield");
                    order("endForGood");
                }
                super.visitInsn(opcode);
            }

            @Override
            public void visitMaxs(int maxStack, int maxLocals) {
                Label handler = new Label();
                super.visitLabel(handler);
                // After the handlers of the method, which keep their precedence.
                super.visitTryCatchBlock(start, handler, handler, null);
                if (frames) {
                    super.visitFrame(
                            Opcodes.F_FULL,
                            0,
                            new Object[0],
                            1,
                            new Object[] {"java/lang/Throwable"});
                }
                // The runtime refuses to go on with a check in which an initializer has failed.
                // First this: the call after it can throw too.
                super.visitInsn(Opcodes.DUP);
                super.visitLdcInsn(type);
                super.visitInsn(Opcodes.SWAP);
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        ORDER,
                        "failed",
                        "(Ljava/lang/Class;Ljava/lang/Throwable;)V",
                        false);
                call("endStaticInitEventWithoutYield");
                super.visitInsn(Opcodes.ATHROW);
                super.visitMaxs(maxStack, maxLocals);
            }
        };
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
