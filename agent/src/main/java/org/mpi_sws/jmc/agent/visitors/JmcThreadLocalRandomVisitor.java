package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.RecordComponentVisitor;
import org.objectweb.asm.Type;

/**
 * Writes {@code JmcThreadLocalRandom} wherever a class names {@code ThreadLocalRandom}. The JDK's
 * class is final, so its replacement is another type, and all descriptors have to change with it.
 */
public class JmcThreadLocalRandomVisitor extends ClassVisitor {

    private static final String JDK = "java/util/concurrent/ThreadLocalRandom";
    private static final String JMC = "org/mpi_sws/jmc/api/util/concurrent/JmcThreadLocalRandom";

    /**
     * Creates the visitor.
     *
     * @param cv the next visitor
     */
    public JmcThreadLocalRandomVisitor(ClassVisitor cv) {
        super(Opcodes.ASM9, cv);
    }

    /** Replaces the class in a descriptor or a generic signature. */
    private static String descriptor(String d) {
        return d == null ? null : d.replace("L" + JDK + ";", "L" + JMC + ";");
    }

    /** Replaces an internal name; that of an array is a descriptor. */
    private static String name(String n) {
        return n.equals(JDK) ? JMC : n.startsWith("[") ? descriptor(n) : n;
    }

    private static Object constant(Object c) {
        if (c instanceof Type t) {
            return Type.getType(descriptor(t.getDescriptor()));
        }
        if (c instanceof Handle h) {
            return new Handle(
                    h.getTag(),
                    name(h.getOwner()),
                    h.getName(),
                    descriptor(h.getDesc()),
                    h.isInterface());
        }
        return c;
    }

    @Override
    public FieldVisitor visitField(
            int access, String name, String descriptor, String signature, Object value) {
        return super.visitField(
                access, name, descriptor(descriptor), descriptor(signature), value);
    }

    @Override
    public RecordComponentVisitor visitRecordComponent(
            String name, String descriptor, String signature) {
        return super.visitRecordComponent(name, descriptor(descriptor), descriptor(signature));
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        return new MethodVisitor(
                Opcodes.ASM9,
                super.visitMethod(
                        access,
                        name,
                        descriptor(descriptor),
                        descriptor(signature),
                        exceptions)) {
            @Override
            public void visitTypeInsn(int opcode, String type) {
                super.visitTypeInsn(opcode, name(type));
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String field, String desc) {
                super.visitFieldInsn(opcode, owner, field, descriptor(desc));
            }

            @Override
            public void visitMethodInsn(
                    int opcode, String owner, String method, String desc, boolean isInterface) {
                super.visitMethodInsn(
                        opcode, name(owner), method, descriptor(desc), isInterface);
            }

            @Override
            public void visitInvokeDynamicInsn(
                    String method, String desc, Handle bootstrap, Object... arguments) {
                Object[] replaced = new Object[arguments.length];
                for (int i = 0; i < replaced.length; i++) {
                    replaced[i] = constant(arguments[i]);
                }
                super.visitInvokeDynamicInsn(method, descriptor(desc), bootstrap, replaced);
            }

            @Override
            public void visitLdcInsn(Object value) {
                super.visitLdcInsn(constant(value));
            }

            @Override
            public void visitMultiANewArrayInsn(String desc, int dimensions) {
                super.visitMultiANewArrayInsn(descriptor(desc), dimensions);
            }

            @Override
            public void visitLocalVariable(
                    String variable,
                    String desc,
                    String sig,
                    Label start,
                    Label end,
                    int index) {
                super.visitLocalVariable(
                        variable, descriptor(desc), descriptor(sig), start, end, index);
            }
        };
    }
}
