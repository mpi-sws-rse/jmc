package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Renames {@code run()} to {@code run1()} in a class that extends {@code Thread} through another class
 * of the program, and does the same with its calls of {@code super.run()}. {@link JmcThreadVisitor} does
 * it for a class that extends {@code Thread} itself. Without it, the method would replace the one of
 * {@code JmcThread}, which tells the runtime that the task starts and ends, and the check would wait for
 * the task for ever.
 *
 * <p>Must come after {@link JmcThreadVisitor} in the chain. The superclasses are only looked up for a
 * class that has a method {@code run()} and a superclass other than {@code Object}.
 *
 * <p>If the agent leaves out a class between {@code Thread} and this one (an annotation, a finalizer, the
 * scope) that has its own {@code run()}, that method still replaces the one of {@code JmcThread}, and
 * {@code JmcThread.start()} and the pools refuse the thread.
 */
final class JmcThreadSubclassVisitor extends ClassVisitor {

    private static final String OBJECT = "java/lang/Object";

    private static final String JMC_THREAD = "org/mpi_sws/jmc/api/util/concurrent/JmcThread";

    private final ClassHierarchy hierarchy;

    private String className;

    private String superName;

    JmcThreadSubclassVisitor(ClassVisitor next, ClassHierarchy hierarchy) {
        super(Opcodes.ASM9, next);
        this.hierarchy = hierarchy;
    }

    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
        this.className = name;
        this.superName = superName;
        super.visit(version, access, name, signature, superName, interfaces);
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        boolean renamed = isRun(name, descriptor) && extendsThreadIndirectly();
        MethodVisitor next =
                super.visitMethod(access, renamed ? "run1" : name, descriptor, signature, exceptions);
        return new MethodVisitor(Opcodes.ASM9, next) {
            @Override
            public void visitMethodInsn(
                    int opcode, String owner, String name, String descriptor, boolean isInterface) {
                boolean superRun =
                        opcode == Opcodes.INVOKESPECIAL
                                && isRun(name, descriptor)
                                && owner.equals(superName)
                                && extendsThreadIndirectly();
                super.visitMethodInsn(
                        opcode, owner, superRun ? "run1" : name, descriptor, isInterface);
            }
        };
    }

    private static boolean isRun(String name, String descriptor) {
        return name.equals("run") && descriptor.equals("()V");
    }

    private boolean extendsThreadIndirectly() {
        return superName != null
                && !superName.equals(OBJECT)
                && !superName.equals(JMC_THREAD)
                && hierarchy.extendsReplaced(className, JMC_THREAD);
    }
}
