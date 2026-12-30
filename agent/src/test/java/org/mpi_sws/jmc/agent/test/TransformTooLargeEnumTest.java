package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.instrument.IllegalClassFormatException;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * An enum with a method that gets too large by the calls for its state. The JVM keeps the first
 * class that is recorded, so this class needs a JVM of its own to show that the record is made
 * here.
 */
class TransformTooLargeEnumTest {

    /** Makes an enum with a method that reads a field, which is not final, so many times. */
    private static byte[] reading(int times) {
        String name = FailingPipeline.INTERNAL_NAME;
        ClassWriter writer = new ClassWriter(0);
        int access = Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER | Opcodes.ACC_ENUM;
        writer.visit(Opcodes.V17, access, name, null, "java/lang/Enum", null);
        writer.visitField(Opcodes.ACC_PUBLIC, "n", "I", null, null).visitEnd();
        MethodVisitor method =
                writer.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                        "read",
                        "(L" + name + ";)V",
                        null,
                        null);
        method.visitCode();
        for (int i = 0; i < times; i++) {
            method.visitVarInsn(Opcodes.ALOAD, 0);
            method.visitFieldInsn(Opcodes.GETFIELD, name, "n", "I");
            method.visitInsn(Opcodes.POP);
        }
        method.visitInsn(Opcodes.RETURN);
        method.visitMaxs(1, 1);
        method.visitEnd();
        writer.visitEnd();
        return writer.toByteArray();
    }

    /**
     * A read takes 5 bytes, so 12,000 of them are 60,001 bytes with the return: below the limit of
     * 65,535. A call adds 7 bytes to a read, two texts of 2 and the call of 3, which gives
     * 144,001. The JVM then loads the class without the calls, so no later check may pass.
     */
    @Test
    void everyCheckIsRefusedAndNamesTheClass() throws Exception {
        String before = JmcRefusal.notInstrumented();
        FailingPipeline.transform(null, null, reading(100));
        assertEquals(before, JmcRefusal.notInstrumented());

        IllegalClassFormatException thrown =
                assertThrows(
                        IllegalClassFormatException.class,
                        () -> FailingPipeline.transform(null, null, reading(12_000)));
        String text = thrown.getMessage();
        assertTrue(text.contains(FailingPipeline.NAME), text);
        assertTrue(text.contains("MethodTooLargeException"), text);
        assertEquals(FailingPipeline.NAME, JmcRefusal.notInstrumented());

        // The program is correct and does not use the class.
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(3)
                        .seed(1L)
                        .reportPath("build/test-results/too-large-enum")
                        .build();
        JmcCheckerException refused =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(config)
                                        .check(new JmcFunctionalTestTarget("empty", () -> {})));
        assertEquals(
                "not supported: class " + FailingPipeline.NAME + " could not be instrumented",
                refused.getMessage());
        assertEquals(JmcUnsupportedFeatureException.class, refused.getCause().getClass());
    }
}
