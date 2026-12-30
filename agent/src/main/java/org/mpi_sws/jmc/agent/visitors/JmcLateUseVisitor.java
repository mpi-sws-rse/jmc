package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Tells the runtime of each use for which the JVM would initialize a class, before the use. The JVM can have
 * initialized the class already in clean-up code that is no part of an execution; the runtime then runs the
 * initializer again, for the first use in an execution.
 *
 * <p>The calls are: at the entry of the static methods and constructors of a class with a static initializer, and
 * before an access to a static field of another class. Not told: an access by reflection or through a handle.
 */
final class JmcLateUseVisitor extends ClassVisitor {

    private static final String ORDER = "org/mpi_sws/jmc/runtime/StaticInitOrder";

    private final boolean hasInitializer;

    private String className;

    private boolean isInterface;

    JmcLateUseVisitor(ClassVisitor next, ClassReader reader) {
        super(Opcodes.ASM9, next);
        boolean[] found = new boolean[1];
        reader.accept(
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(
                            int access, String name, String descriptor, String signature, String[] exceptions) {
                        found[0] |= name.equals("<clinit>");
                        return null;
                    }
                },
                ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG);
        hasInitializer = found[0];
    }

    @Override
    public void visit(
            int version, int access, String name, String signature, String superName, String[] interfaces) {
        className = name;
        isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
        super.visit(version, access, name, signature, superName, interfaces);
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
        if (next == null) {
            return null;
        }
        boolean atEntry = hasInitializer
                && !isInterface
                && !name.equals("<clinit>")
                && ((access & Opcodes.ACC_STATIC) != 0 || name.equals("<init>"));
        return new MethodVisitor(Opcodes.ASM9, next) {
            @Override
            public void visitCode() {
                super.visitCode();
                if (atEntry) {
                    super.visitLdcInsn(Type.getObjectType(className));
                    super.visitMethodInsn(
                            Opcodes.INVOKESTATIC, ORDER, "firstUse", "(Ljava/lang/Class;)V", false);
                }
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String field, String type) {
                if ((opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC)
                        && !owner.equals(className)
                        && JmcStaticUseVisitor.isHooked(owner)) {
                    super.visitLdcInsn(owner);
                    super.visitLdcInsn(field);
                    super.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            ORDER,
                            "firstUse",
                            "(Ljava/lang/String;Ljava/lang/String;)V",
                            false);
                }
                super.visitFieldInsn(opcode, owner, field, type);
            }
        };
    }
}
