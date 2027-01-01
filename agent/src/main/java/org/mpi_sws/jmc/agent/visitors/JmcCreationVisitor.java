package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayDeque;
import java.util.Deque;

/**
 * Tells the runtime of each object and array that a class creates, for a strategy that names objects by the task that
 * creates them. An object of an instrumented class is known from its first constructor on, right after the constructor
 * of the superclass; every other one when its constructor, the instruction for the array or {@code clone()} returns.
 *
 * <p>Not seen: what reflection, a lambda expression or code that is not instrumented creates, strings, boxes, and an
 * object of a class that is not instrumented if the code does not keep it ({@code new} without a copy of the reference).
 */
final class JmcCreationVisitor extends ClassVisitor {

    private static final String UTILS = "org/mpi_sws/jmc/runtime/JmcRuntimeUtils";

    private final ClassHierarchy hierarchy;

    JmcCreationVisitor(ClassVisitor next, ClassHierarchy hierarchy) {
        super(Opcodes.ASM9, next);
        this.hierarchy = hierarchy;
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
        return next == null ? null : new Creations(api, next, hierarchy, name.equals("<init>"));
    }

    private static final class Creations extends MethodVisitor {

        /** For each {@code new} whose constructor has not been called yet, whether the stack has a second copy. */
        private final Deque<Boolean> open = new ArrayDeque<>();

        /** Whether the last instruction was a {@code new}. */
        private boolean afterNew;

        /** Whether the constructor has not called {@code super(...)} or {@code this(...)} yet. */
        private boolean beforeSuper;

        private final ClassHierarchy hierarchy;

        Creations(int api, MethodVisitor next, ClassHierarchy hierarchy, boolean isConstructor) {
            super(api, next);
            this.hierarchy = hierarchy;
            beforeSuper = isConstructor;
        }

        /** Tells of the object on top of the stack, which stays there. */
        private void created() {
            super.visitInsn(Opcodes.DUP);
            super.visitMethodInsn(Opcodes.INVOKESTATIC, UTILS, "created", "(Ljava/lang/Object;)V", false);
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            super.visitTypeInsn(opcode, type);
            afterNew = opcode == Opcodes.NEW;
            if (afterNew) {
                open.push(false);
            } else if (opcode == Opcodes.ANEWARRAY) {
                created();
            }
        }

        @Override
        public void visitInsn(int opcode) {
            super.visitInsn(opcode);
            if (afterNew && opcode == Opcodes.DUP) {
                open.pop();
                open.push(true);
            }
            afterNew = false;
        }

        @Override
        public void visitIntInsn(int opcode, int operand) {
            super.visitIntInsn(opcode, operand);
            afterNew = false;
            if (opcode == Opcodes.NEWARRAY) {
                created();
            }
        }

        @Override
        public void visitMultiANewArrayInsn(String descriptor, int dimensions) {
            super.visitMultiANewArrayInsn(descriptor, dimensions);
            afterNew = false;
            super.visitInsn(Opcodes.DUP);
            super.visitMethodInsn(
                    Opcodes.INVOKESTATIC, UTILS, "createdWithInner", "([Ljava/lang/Object;)V", false);
        }

        @Override
        public void visitMethodInsn(
                int opcode, String owner, String name, String descriptor, boolean isInterface) {
            super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            afterNew = false;
            if (opcode == Opcodes.INVOKESPECIAL && name.equals("<init>")) {
                if (!open.isEmpty()) {
                    if (open.pop()) {
                        created();
                    }
                } else if (beforeSuper) {
                    beforeSuper = false;
                    super.visitVarInsn(Opcodes.ALOAD, 0);
                    super.visitMethodInsn(
                            Opcodes.INVOKESTATIC, UTILS, "created", "(Ljava/lang/Object;)V", false);
                }
            } else if (makesObject(opcode, owner, name, descriptor)) {
                created();
            }
        }

        /**
         * Whether a call gives a new object that no constructor of an instrumented class has made. Not each {@code
         * clone()}: that of the program can return an object that another task has made.
         */
        private boolean makesObject(int opcode, String owner, String name, String descriptor) {
            return JmcArrayCalls.makesArray(hierarchy, opcode, owner, name, descriptor)
                    || opcode == Opcodes.INVOKESPECIAL
                            && owner.startsWith("java/")
                            && name.equals("clone")
                            && descriptor.equals("()Ljava/lang/Object;")
                    || owner.startsWith("java/util/")
                            && name.equals("toArray")
                            && descriptor.equals("()[Ljava/lang/Object;")
                    || owner.equals("java/lang/reflect/Array") && name.equals("newInstance");
        }

        @Override
        public void visitVarInsn(int opcode, int local) {
            super.visitVarInsn(opcode, local);
            afterNew = false;
        }

        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            super.visitFieldInsn(opcode, owner, name, descriptor);
            afterNew = false;
        }

        @Override
        public void visitLdcInsn(Object value) {
            super.visitLdcInsn(value);
            afterNew = false;
        }

        @Override
        public void visitJumpInsn(int opcode, Label label) {
            super.visitJumpInsn(opcode, label);
            afterNew = false;
        }

        @Override
        public void visitInvokeDynamicInsn(
                String name, String descriptor, Handle bootstrap, Object... arguments) {
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, arguments);
            afterNew = false;
        }
    }
}
