package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * An enum with a method that gets too large by the calls for its state. The JVM keeps the first
 * class that is recorded as not instrumented, so the classes are loaded in a JVM of their own,
 * which has the agent.
 */
public class TransformTooLargeEnumTest {

    /** The package of the made classes, which the agent of the other JVM instruments. */
    private static final String PACKAGE = "org.mpi_sws.jmcagentfixtures.enums.";

    private static final String SMALL = PACKAGE + "FewReads";
    private static final String LARGE = PACKAGE + "ManyReads";

    /** Makes an enum with a method that reads a field, which is not final, so many times. */
    private static byte[] reading(String binaryName, int times) {
        String name = binaryName.replace('.', '/');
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

    /** Runs a check of a correct program that uses no class of its own, and gives its message. */
    private static String check() throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(3)
                        .seed(1L)
                        .reportPath("build/test-results/too-large-enum")
                        .build();
        try {
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget("empty", () -> {}));
            return "passed";
        } catch (JmcCheckerException e) {
            return e.getMessage();
        }
    }

    /** Loads the two enums and runs a check after each; prints what happens. */
    public static void main(String[] args) throws Exception {
        for (String name : List.of(SMALL, LARGE)) {
            byte[] file = reading(name, name.equals(SMALL) ? 100 : 12_000);
            ClassLoader loader = new StaticsAsm.BytesLoader(Collections.singletonMap(name, file));
            String key = name.equals(SMALL) ? "SMALL" : "LARGE";
            System.out.println(key + "_LOADED=" + Class.forName(name, true, loader).getName());
            System.out.println(key + "_RECORDED=" + JmcRefusal.notInstrumented());
            System.out.println(key + "_CHECK=" + check());
        }
        System.out.println("DONE=1");
        System.out.flush();
        System.exit(0);
    }

    /**
     * A read takes 5 bytes, so 12,000 of them are 60,001 bytes with the return: below the limit of
     * 65,535. A call adds 7 bytes to a read, two texts of 2 and the call of 3, which gives
     * 144,001. The JVM then loads the class without the calls, so no later check may pass.
     */
    @Test
    void everyLaterCheckIsRefusedAndNamesTheClass() throws Exception {
        File jar = new File("build/libs/agent.jar").getCanonicalFile();
        assertTrue(jar.isFile(), "agent jar missing: " + jar);
        String options = ManagedStaticsSupport.SCOPE + ",jmcRuntimeJarPath=" + jar;
        ChildJvm.Result result =
                ChildJvm.run(
                        List.of("-javaagent:" + jar + "=" + options),
                        List.of(),
                        TransformTooLargeEnumTest.class.getName(),
                        List.of(),
                        120);
        assertFalse(result.timedOut, result.describe());
        assertEquals("1", result.get("DONE"), result.describe());
        assertEquals(SMALL, result.get("SMALL_LOADED"), result.describe());
        assertEquals("null", result.get("SMALL_RECORDED"), result.describe());
        assertEquals("passed", result.get("SMALL_CHECK"), result.describe());
        assertEquals(LARGE, result.get("LARGE_LOADED"), result.describe());
        assertEquals(LARGE, result.get("LARGE_RECORDED"), result.describe());
        assertEquals(
                "not supported: class " + LARGE + " could not be instrumented",
                result.get("LARGE_CHECK"),
                result.describe());
    }
}
