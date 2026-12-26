package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Keeps the types of the interface method that a lambda implements, if that method is not rewritten.
 *
 * <p>The visitors that replace classes of the JDK replace them in all arguments of a lambda's {@code
 * invokedynamic}. That is right for the method with the lambda's code and for an interface that the
 * agent instruments. An interface of the JDK, or of a library outside the agent's scope, still names
 * the JDK's class, as {@code ThreadFactory.newThread} returns a {@code Thread}; an object without
 * exactly that method would fail when it is called.
 *
 * <p>Two visitors enclose those that replace: {@link #before} notes the arguments, {@link #after} puts
 * back those of a method that is not rewritten. In between, an instruction must be passed on at once.
 *
 * <p>If the interface keeps a replaced type as a parameter, {@link JmcLibraryMethodVisitor} checks the
 * objects that the lambda receives. An interface of the program that declares a library interface's
 * method again counts as the method's interface; it has the library's one from {@link
 * JmcLibraryMethodVisitor}.
 */
final class JmcLambdaVisitor {

    private static final String LAMBDAS = "java/lang/invoke/LambdaMetafactory";

    /** The position of the type with which the program uses the method; not one of the interface. */
    private static final int INSTANTIATED = 2;

    private final ClassHierarchy hierarchy;

    /** The arguments of the instruction that is being passed on. */
    private Object[] original;

    /** The interface that its object implements. */
    private String implemented;

    /**
     * Creates the pair for one transformation.
     *
     * @param hierarchy knows which classes the agent rewrites
     */
    JmcLambdaVisitor(ClassHierarchy hierarchy) {
        this.hierarchy = hierarchy;
    }

    /**
     * The visitor in front of those that replace.
     *
     * @param next the first of them
     * @return the visitor
     */
    ClassVisitor before(ClassVisitor next) {
        return new Lambdas(next) {
            @Override
            Object[] arguments(String name, String descriptor, Object[] arguments) {
                original = arguments.clone();
                implemented = Type.getReturnType(descriptor).getInternalName();
                return arguments;
            }
        };
    }

    /**
     * The visitor behind those that replace.
     *
     * @param next the visitor that receives the result
     * @return the visitor
     */
    ClassVisitor after(ClassVisitor next) {
        return new Lambdas(next) {
            @Override
            Object[] arguments(String name, String descriptor, Object[] arguments) {
                Object[] result = arguments.clone();
                for (int i = 0; i < result.length; i++) {
                    // The method itself, and further signatures of it that need a bridge.
                    if (i != INSTANTIATED
                            && original[i] instanceof Type t
                            && t.getSort() == Type.METHOD
                            && !t.equals(result[i])
                            && !hierarchy.isRewritten(implemented, name, t.getDescriptor())) {
                        result[i] = t;
                    }
                }
                return result;
            }
        };
    }

    /** Passes everything on and changes the arguments of lambdas. */
    private abstract static class Lambdas extends ClassVisitor {
        private Lambdas(ClassVisitor next) {
            super(Opcodes.ASM9, next);
        }

        abstract Object[] arguments(String name, String descriptor, Object[] arguments);

        @Override
        public MethodVisitor visitMethod(
                int access, String name, String descriptor, String signature, String[] exceptions) {
            return new MethodVisitor(
                    Opcodes.ASM9,
                    super.visitMethod(access, name, descriptor, signature, exceptions)) {
                @Override
                public void visitInvokeDynamicInsn(
                        String method, String desc, Handle bootstrap, Object... arguments) {
                    super.visitInvokeDynamicInsn(
                            method,
                            desc,
                            bootstrap,
                            bootstrap.getOwner().equals(LAMBDAS)
                                    ? arguments(method, desc, arguments)
                                    : arguments);
                }
            };
        }
    }
}
