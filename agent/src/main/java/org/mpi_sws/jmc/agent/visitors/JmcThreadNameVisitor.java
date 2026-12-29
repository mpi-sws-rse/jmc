package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Replaces {@code getName()} and {@code setName(String)} of a thread, which are final, by the static
 * methods of {@code JmcThread} that know the name of main and of the threads of a pool; also in
 * method references such as {@code Thread::getName}.
 *
 * <p>Not seen: a call through an interface that a thread implements, and a call by reflection. They
 * get the name that the JVM's thread has. A serializable reference cannot be read back.
 */
final class JmcThreadNameVisitor extends ClassVisitor {

    private static final String JMC_THREAD = "org/mpi_sws/jmc/api/util/concurrent/JmcThread";

    private static final String LAMBDAS = "java/lang/invoke/LambdaMetafactory";

    /** The start of a descriptor whose first parameter is a thread. */
    private static final String THREAD_FIRST = "(Ljava/lang/Thread;";

    private final ClassHierarchy hierarchy;

    /**
     * Creates the visitor.
     *
     * @param cv the next visitor
     * @param hierarchy tells which classes are threads
     */
    JmcThreadNameVisitor(ClassVisitor cv, ClassHierarchy hierarchy) {
        super(Opcodes.ASM9, cv);
        this.hierarchy = hierarchy;
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        return new MethodVisitor(
                Opcodes.ASM9, super.visitMethod(access, name, descriptor, signature, exceptions)) {
            @Override
            public void visitMethodInsn(
                    int opcode, String owner, String name, String descriptor, boolean itf) {
                Handle replacement =
                        opcode == Opcodes.INVOKEVIRTUAL || opcode == Opcodes.INVOKESPECIAL
                                ? replacement(owner, name, descriptor)
                                : null;
                if (replacement == null) {
                    super.visitMethodInsn(opcode, owner, name, descriptor, itf);
                } else {
                    super.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            JMC_THREAD,
                            replacement.getName(),
                            replacement.getDesc(),
                            false);
                }
            }

            @Override
            public void visitInvokeDynamicInsn(
                    String name, String descriptor, Handle bootstrap, Object... arguments) {
                Handle replacement =
                        bootstrap.getOwner().equals(LAMBDAS)
                                        && arguments[1] instanceof Handle h
                                        && h.getTag() == Opcodes.H_INVOKEVIRTUAL
                                ? replacement(h.getOwner(), h.getName(), h.getDesc())
                                : null;
                if (replacement == null) {
                    super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
                    return;
                }
                Object[] replaced = arguments.clone();
                replaced[1] = replacement;
                // a thread that the reference holds has to have the type of the parameter
                String factory =
                        descriptor.startsWith("()")
                                ? descriptor
                                : THREAD_FIRST + descriptor.substring(descriptor.indexOf(';') + 1);
                super.visitInvokeDynamicInsn(name, factory, bootstrap, replaced);
            }
        };
    }

    /** The static method that replaces a method, or null. */
    private Handle replacement(String owner, String name, String descriptor) {
        String method =
                switch (name + descriptor) {
                    case "getName()Ljava/lang/String;" -> "nameOf";
                    case "setName(Ljava/lang/String;)V" -> "rename";
                    default -> null;
                };
        if (method == null || !hierarchy.extendsReplaced(owner, "java/lang/Thread")) {
            return null;
        }
        return new Handle(
                Opcodes.H_INVOKESTATIC,
                JMC_THREAD,
                method,
                THREAD_FIRST + descriptor.substring(1),
                false);
    }
}
