package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.Map;

/**
 * Replaces the creation of JDK collections and read-write locks by the creation of JMC's versions
 * of them.
 *
 * <p>JMC's versions are subclasses of the JDK's classes. Declared types, casts and calls therefore
 * stay as they are; what changes is {@code new}, constructor references, and the superclass of a
 * class that extends such a class, with its calls to the superclass.
 *
 * <p>Objects created by code that is not instrumented are not replaced.
 */
public class JmcCollectionVisitor extends ClassVisitor {

    /** Internal names of the JDK's classes and of their replacements. */
    private static final Map<String, String> REPLACEMENTS =
            Map.of(
                    "java/util/concurrent/CopyOnWriteArrayList",
                    "org/mpi_sws/jmc/api/util/concurrent/JmcCopyOnWriteArrayList",
                    "java/util/concurrent/ConcurrentSkipListMap",
                    "org/mpi_sws/jmc/api/util/concurrent/JmcConcurrentSkipListMap",
                    "java/util/concurrent/locks/ReentrantReadWriteLock",
                    "org/mpi_sws/jmc/api/util/concurrent/JmcReentrantReadWriteLock",
                    "java/util/Vector",
                    "org/mpi_sws/jmc/api/util/concurrent/JmcVector",
                    "java/util/Stack",
                    "org/mpi_sws/jmc/api/util/concurrent/JmcStack");

    private boolean enabled = true;

    /**
     * Creates the visitor.
     *
     * @param cv the next visitor
     */
    public JmcCollectionVisitor(ClassVisitor cv) {
        super(Opcodes.ASM9, cv);
    }

    private String replace(String type) {
        return !enabled ? type : REPLACEMENTS.getOrDefault(type, type);
    }

    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
        // A replacement extends the class that it replaces.
        enabled = !REPLACEMENTS.containsValue(name);
        super.visit(version, access, name, signature, replace(superName), interfaces);
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        return new MethodVisitor(
                Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
            @Override
            public void visitTypeInsn(int opcode, String type) {
                super.visitTypeInsn(opcode, opcode == Opcodes.NEW ? replace(type) : type);
            }

            @Override
            public void visitMethodInsn(
                    int opcode, String owner, String method, String desc, boolean isInterface) {
                super.visitMethodInsn(
                        opcode,
                        opcode == Opcodes.INVOKESPECIAL ? replace(owner) : owner,
                        method,
                        desc,
                        isInterface);
            }

            @Override
            public void visitInvokeDynamicInsn(
                    String method, String desc, Handle bootstrap, Object... arguments) {
                Object[] replaced = arguments.clone();
                for (int i = 0; i < replaced.length; i++) {
                    if (replaced[i] instanceof Handle handle
                            && (handle.getTag() == Opcodes.H_NEWINVOKESPECIAL
                                    || handle.getTag() == Opcodes.H_INVOKESPECIAL)) {
                        replaced[i] =
                                new Handle(
                                        handle.getTag(),
                                        replace(handle.getOwner()),
                                        handle.getName(),
                                        handle.getDesc(),
                                        handle.isInterface());
                    }
                }
                super.visitInvokeDynamicInsn(method, desc, bootstrap, replaced);
            }
        };
    }
}
