package org.mpi_sws.jmc.agent.test;

import java.lang.instrument.IllegalClassFormatException;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Proxy;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * A class whose transformation asks for the loaded classes, and an {@link Instrumentation} that
 * throws when it is asked for them.
 *
 * <p>The method of the class returns a String on one path and an Integer on the other. Where the
 * paths meet, the stack frame needs the common superclass of the two types, and the agent looks
 * for them among the loaded classes first.
 */
final class FailingPipeline {

    /** The name of the class, with slashes. It is not in a package that the agent leaves out. */
    static final String INTERNAL_NAME = "com/example/TwoTypes";

    /** The name of the class, with dots. */
    static final String NAME = "com.example.TwoTypes";

    private FailingPipeline() {}

    /** The class file. */
    static byte[] classFile() {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS | ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, INTERNAL_NAME, null, "java/lang/Object", null);
        MethodVisitor mv =
                cw.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                        "pick",
                        "(Z)Ljava/lang/Object;",
                        null,
                        null);
        Label otherwise = new Label();
        Label end = new Label();
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ILOAD, 0);
        mv.visitJumpInsn(Opcodes.IFEQ, otherwise);
        mv.visitLdcInsn("text");
        mv.visitJumpInsn(Opcodes.GOTO, end);
        mv.visitLabel(otherwise);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                "java/lang/Integer",
                "valueOf",
                "(I)Ljava/lang/Integer;",
                false);
        mv.visitLabel(end);
        mv.visitInsn(Opcodes.ARETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** An instrumentation whose methods throw {@code failure}, which must be unchecked. */
    static Instrumentation throwing(Throwable failure) {
        return (Instrumentation)
                Proxy.newProxyInstance(
                        FailingPipeline.class.getClassLoader(),
                        new Class<?>[] {Instrumentation.class},
                        (proxy, method, args) -> {
                            throw failure;
                        });
    }

    /** Transforms the class with the agent options and the instrumentation, which can be null. */
    static byte[] transform(String options, Instrumentation instrumentation, byte[] classFile)
            throws IllegalClassFormatException {
        return new PremainInstrumentor(new AgentArgs(options), instrumentation)
                .transform(
                        FailingPipeline.class.getClassLoader(),
                        INTERNAL_NAME,
                        null,
                        null,
                        classFile);
    }
}
