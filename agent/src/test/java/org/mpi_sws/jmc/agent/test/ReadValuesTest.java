package org.mpi_sws.jmc.agent.test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.InstrumentationLevel;
import org.mpi_sws.jmc.agent.test.test_programs.FieldReads;
import org.mpi_sws.jmc.agent.visitors.JmcVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.util.CheckClassAdapter;

import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashMap;
import java.util.Map;

/**
 * Tests for the agent option {@code readValues}: without it the instrumentation is unchanged;
 * with it every instrumented field read, and no field write, is followed by the yield that
 * returns the value of the read, and the result is valid bytecode.
 */
class ReadValuesTest {

    private static byte[] fieldReads() throws IOException {
        String resource = FieldReads.class.getName().replace('.', '/') + ".class";
        try (InputStream in = FieldReads.class.getClassLoader().getResourceAsStream(resource)) {
            return in.readAllBytes();
        }
    }

    /** Counts, per method name, the calls of the runtime method {@code name}. */
    private static Map<String, Integer> calls(byte[] classFile, String owner, String name) {
        Map<String, Integer> counts = new HashMap<>();
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String method, String descriptor,
                                    String signature, String[] exceptions) {
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visitMethodInsn(
                                            int opcode, String o, String n, String d, boolean itf) {
                                        if (o.equals(owner) && n.equals(name)) {
                                            counts.merge(method, 1, Integer::sum);
                                        }
                                    }
                                };
                            }
                        },
                        0);
        return counts;
    }

    private static final String UTILS = "org/mpi_sws/jmc/runtime/JmcRuntimeUtils";
    private static final String RUNTIME = "org/mpi_sws/jmc/runtime/JmcRuntime";

    @Test
    void agentArgs_readValues_defaultsToFalse() {
        assertFalse(new AgentArgs("debug,instrumentingPackages=com.example").isReadValues());
        assertFalse(new AgentArgs(null).isReadValues());
    }

    @Test
    void agentArgs_parsesReadValues() {
        assertTrue(new AgentArgs("instrumentingPackages=com.example,readValues=true").isReadValues());
        assertFalse(new AgentArgs("readValues=false").isReadValues());
    }

    @Test
    void withoutReadValues_instrumentationIsUnchanged() throws IOException {
        byte[] input = fieldReads();
        byte[] byDefault = JmcVisitor.transform(input, InstrumentationLevel.FULL);
        byte[] disabled = JmcVisitor.transform(input, InstrumentationLevel.FULL, false);
        assertArrayEquals(byDefault, disabled);
        assertTrue(calls(byDefault, UTILS, "yieldRead").isEmpty());
        assertEquals(17, calls(byDefault, RUNTIME, "yield").get("readAll"));
        assertEquals(2, calls(byDefault, RUNTIME, "yield").get("writeThenRead"));
    }

    @Test
    void withReadValues_everyReadAndNoWriteReturnsItsValueFromTheYield() throws IOException {
        byte[] enabled = JmcVisitor.transform(fieldReads(), InstrumentationLevel.FULL, true);
        assertEquals(17, calls(enabled, UTILS, "yieldRead").get("readAll"));
        assertEquals(17, calls(enabled, UTILS, "readEventWithoutYield").get("readAll"));
        assertEquals(null, calls(enabled, RUNTIME, "yield").get("readAll"));
        assertEquals(1, calls(enabled, UTILS, "yieldRead").get("writeThenRead"));
        assertEquals(1, calls(enabled, RUNTIME, "yield").get("writeThenRead"));
    }

    @Test
    void withReadValues_bytecodeVerifies() throws IOException {
        byte[] enabled = JmcVisitor.transform(fieldReads(), InstrumentationLevel.FULL, true);
        StringWriter errors = new StringWriter();
        CheckClassAdapter.verify(
                new ClassReader(enabled), getClass().getClassLoader(), false, new PrintWriter(errors));
        assertEquals("", errors.toString());
    }

    @Test
    void syncPointsOnly_ignoresReadValues() throws IOException {
        byte[] input = fieldReads();
        assertArrayEquals(
                JmcVisitor.transform(input, InstrumentationLevel.SYNC_POINTS_ONLY),
                JmcVisitor.transform(input, InstrumentationLevel.SYNC_POINTS_ONLY, true));
        assertArrayEquals(
                JmcVisitor.transform(input, InstrumentationLevel.SYNC_POINTS_ONLY, false, true),
                JmcVisitor.transform(input, InstrumentationLevel.SYNC_POINTS_ONLY, true, true));
    }

    /** Its constructor gives the object to other code. */
    public static class HandsOut {
        static Object somewhere;

        public HandsOut() {
            somewhere = this;
        }
    }

    /**
     * Two constructors write the final field {@code a}: one after {@code super()}, where the write is an event, the
     * other before it, as Java 25 allows and other languages do, where it is none. Only the second is told.
     */
    @Test
    void aWriteBeforeSuperIsNoEvent_soTheConstructorIsTold() throws IOException {
        String parent = HandsOut.class.getName().replace('.', '/');
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        writer.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "test/TwoConstructors", null, parent, null);
        writer.visitField(Opcodes.ACC_FINAL, "a", "I", null, null).visitEnd();
        for (boolean before : new boolean[] {false, true}) {
            MethodVisitor init =
                    writer.visitMethod(Opcodes.ACC_PUBLIC, "<init>", before ? "(I)V" : "()V", null, null);
            init.visitCode();
            for (boolean write : new boolean[] {before, !before}) {
                init.visitVarInsn(Opcodes.ALOAD, 0);
                if (write) {
                    init.visitInsn(Opcodes.ICONST_1);
                    init.visitFieldInsn(Opcodes.PUTFIELD, "test/TwoConstructors", "a", "I");
                } else {
                    init.visitMethodInsn(Opcodes.INVOKESPECIAL, parent, "<init>", "()V", false);
                }
            }
            init.visitInsn(Opcodes.RETURN);
            init.visitMaxs(0, 0);
            init.visitEnd();
        }
        writer.visitEnd();
        byte[] enabled = JmcVisitor.transform(writer.toByteArray(), InstrumentationLevel.FULL, true);
        assertEquals(1, calls(enabled, UTILS, "handsOutBeforeItsEnd").get("<init>"));
        byte[] disabled = JmcVisitor.transform(writer.toByteArray(), InstrumentationLevel.FULL, false);
        assertTrue(calls(disabled, UTILS, "handsOutBeforeItsEnd").isEmpty());
    }
}
