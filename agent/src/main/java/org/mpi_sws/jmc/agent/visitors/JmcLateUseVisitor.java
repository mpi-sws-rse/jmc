package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.HashSet;
import java.util.Set;

/**
 * Tells the runtime of each use for which the JVM would initialize a class, before the use. The JVM can have
 * initialized the class already in clean-up code that is no part of an execution; the runtime then runs the
 * initializer again, for the first use in an execution.
 *
 * <p>The calls are: at the entry of the static methods and constructors of a class that has a static initializer or a
 * superclass that can have one, before an object of another class is made, and before an access to a static field that
 * the class itself does not declare. Not told: a use by reflection or through a handle.
 */
final class JmcLateUseVisitor extends ClassVisitor {

    private static final String ORDER = "org/mpi_sws/jmc/runtime/StaticInitOrder";

    private final boolean hasInitializer;

    /** The static fields that the class itself declares; one that it inherits is accessed under its name as well. */
    private final Set<String> ownStaticFields = new HashSet<>();

    private boolean hasClassConstants;

    private boolean hasHookedParent;

    private String className;

    private boolean isInterface;

    JmcLateUseVisitor(ClassVisitor next, ClassReader reader) {
        super(Opcodes.ASM9, next);
        boolean[] found = new boolean[1];
        reader.accept(
                new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public FieldVisitor visitField(
                            int access, String name, String descriptor, String signature, Object value) {
                        if ((access & Opcodes.ACC_STATIC) != 0) {
                            ownStaticFields.add(name);
                        }
                        return null;
                    }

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
        hasClassConstants = (version & 0xFFFF) >= Opcodes.V1_5;
        hasHookedParent = superName != null && JmcStaticUseVisitor.isHooked(superName);
        super.visit(version, access, name, signature, superName, interfaces);
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
        if (next == null) {
            return null;
        }
        boolean atEntry = (hasInitializer || hasHookedParent)
                && !isInterface
                && !name.equals("<clinit>")
                && ((access & Opcodes.ACC_STATIC) != 0 || name.equals("<init>"));
        return new MethodVisitor(Opcodes.ASM9, next) {
            @Override
            public void visitCode() {
                super.visitCode();
                if (atEntry) {
                    use(className);
                }
            }

            private void use(String type) {
                if (hasClassConstants) {
                    super.visitLdcInsn(Type.getObjectType(type));
                } else {
                    super.visitLdcInsn(type.replace('/', '.'));
                    super.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            "java/lang/Class",
                            "forName",
                            "(Ljava/lang/String;)Ljava/lang/Class;",
                            false);
                }
                super.visitMethodInsn(Opcodes.INVOKESTATIC, ORDER, "firstUse", "(Ljava/lang/Class;)V", false);
            }

            @Override
            public void visitTypeInsn(int opcode, String type) {
                // Before the arguments of the constructor are evaluated.
                if (opcode == Opcodes.NEW && !type.equals(className) && JmcStaticUseVisitor.isHooked(type)) {
                    use(type);
                }
                super.visitTypeInsn(opcode, type);
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String field, String type) {
                if ((opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC)
                        && !(owner.equals(className) && ownStaticFields.contains(field))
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
