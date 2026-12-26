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
 * Replaces {@code ConcurrentHashMap}, and its view of the keys, by JMC's version of them wherever a
 * class names them: as a superclass, in descriptors, in instructions and in constants.
 *
 * <p>The replacement is no subclass of the JDK's class: {@code keySet()} returns a final class of the
 * JDK that reads the JDK's own table. Code that is not instrumented and names the class in a
 * signature does not accept the replacement.
 */
public class JmcConcurrentHashMapVisitor extends ClassVisitor {

    private static final String JDK = "java/util/concurrent/ConcurrentHashMap";
    private static final String JMC = "org/mpi_sws/jmc/api/util/concurrent/JmcConcurrentHashMap";
    private static final String VIEW = "$KeySetView";

    /**
     * Creates the visitor.
     *
     * @param cv the next visitor
     */
    public JmcConcurrentHashMapVisitor(ClassVisitor cv) {
        super(Opcodes.ASM9, cv);
    }

    private static String descriptor(String descriptor) {
        return descriptor
                .replace("L" + JDK + ";", "L" + JMC + ";")
                .replace("L" + JDK + VIEW + ";", "L" + JMC + VIEW + ";");
    }

    /** Replaces an internal name, or the descriptor of an array. */
    private static String type(String type) {
        if (type == null) {
            return null;
        }
        if (type.equals(JDK) || type.equals(JDK + VIEW)) {
            return JMC + type.substring(JDK.length());
        }
        return type.startsWith("[") ? descriptor(type) : type;
    }

    private static Handle handle(Handle h) {
        return new Handle(
                h.getTag(), type(h.getOwner()), h.getName(), descriptor(h.getDesc()), h.isInterface());
    }

    private static Object constant(Object value) {
        if (value instanceof Type t) {
            return Type.getType(descriptor(t.getDescriptor()));
        }
        return value instanceof Handle h ? handle(h) : value;
    }

    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
        super.visit(version, access, name, signature, type(superName), interfaces);
    }

    @Override
    public FieldVisitor visitField(
            int access, String name, String descriptor, String signature, Object value) {
        return super.visitField(access, name, descriptor(descriptor), signature, value);
    }

    @Override
    public RecordComponentVisitor visitRecordComponent(
            String name, String descriptor, String signature) {
        return super.visitRecordComponent(name, descriptor(descriptor), signature);
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        return new MethodVisitor(
                Opcodes.ASM9,
                super.visitMethod(access, name, descriptor(descriptor), signature, exceptions)) {
            @Override
            public void visitTypeInsn(int opcode, String type) {
                super.visitTypeInsn(opcode, type(type));
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String field, String desc) {
                super.visitFieldInsn(opcode, type(owner), field, descriptor(desc));
            }

            @Override
            public void visitMethodInsn(
                    int opcode, String owner, String method, String desc, boolean isInterface) {
                super.visitMethodInsn(opcode, type(owner), method, descriptor(desc), isInterface);
            }

            @Override
            public void visitInvokeDynamicInsn(
                    String method, String desc, Handle bootstrap, Object... arguments) {
                Object[] replaced = new Object[arguments.length];
                for (int i = 0; i < replaced.length; i++) {
                    replaced[i] = constant(arguments[i]);
                }
                super.visitInvokeDynamicInsn(
                        method, descriptor(desc), handle(bootstrap), replaced);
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
                    String signature,
                    Label start,
                    Label end,
                    int index) {
                super.visitLocalVariable(
                        variable, descriptor(desc), signature, start, end, index);
            }
        };
    }
}
