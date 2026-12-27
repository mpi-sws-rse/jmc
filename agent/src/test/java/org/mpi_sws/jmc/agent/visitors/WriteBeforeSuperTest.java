package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * A constructor may write fields of its own object before it calls {@code super(...)}. The verifier
 * allows no other use of the object there, so the agent must not pass it to the runtime.
 */
class WriteBeforeSuperTest {

    /**
     * A class whose constructor {@code (int, Early)} writes the field of its own object and then that of
     * its argument, both before the call of {@code super()}.
     *
     * @param source the source file that the class file names, or {@code null}
     * @param fieldAccess further flags of the field
     */
    private static byte[] early(int version, String source, int fieldAccess) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(version, Opcodes.ACC_PUBLIC, "Early", null, "java/lang/Object", null);
        if (source != null) {
            cw.visitSource(source, null);
        }
        cw.visitField(Opcodes.ACC_PUBLIC | fieldAccess, "n", "I", null, null).visitEnd();
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(ILEarly;)V", null, null);
        mv.visitCode();
        for (int object : new int[] {0, 2}) {
            mv.visitVarInsn(Opcodes.ALOAD, object);
            mv.visitVarInsn(Opcodes.ILOAD, 1);
            mv.visitFieldInsn(Opcodes.PUTFIELD, "Early", "n", "I");
        }
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    private static int reportedWrites(byte[] classFile) {
        int[] calls = new int[1];
        new ClassReader(classFile)
                .accept(
                        new ClassVisitor(Opcodes.ASM9) {
                            @Override
                            public MethodVisitor visitMethod(
                                    int access, String n, String d, String s, String[] e) {
                                return new MethodVisitor(Opcodes.ASM9) {
                                    @Override
                                    public void visitMethodInsn(
                                            int op, String o, String m, String desc, boolean itf) {
                                        if (m.startsWith("writeEvent")) {
                                            calls[0]++;
                                        }
                                    }
                                };
                            }
                        },
                        0);
        return calls[0];
    }

    /** Loads the class and has it verified. */
    private static void verify(byte[] classFile) throws Exception {
        ClassLoader loader =
                new ClassLoader(WriteBeforeSuperTest.class.getClassLoader()) {
                    @Override
                    protected Class<?> findClass(String name) {
                        return defineClass(name, classFile, 0, classFile.length);
                    }
                };
        Class.forName("Early", true, loader).getDeclaredConstructors();
    }

    /** Kotlin and Scala write their fields before the call. */
    @Test
    void ofAnotherLanguage() throws Exception {
        for (String source : new String[] {null, "Early.kt"}) {
            byte[] result = JmcVisitor.transform(early(Opcodes.V17, source, 0));
            assertEquals(0, reportedWrites(result), source);
            verify(result);
        }
    }

    /** Not loaded: this JVM can be older. */
    @Test
    void sinceJava22() {
        assertEquals(0, reportedWrites(JmcVisitor.transform(early(Opcodes.V22, "Early.java", 0))));
        assertEquals(0, reportedWrites(JmcVisitor.transform(early(Opcodes.V25, "Early.java", 0))));
    }

    /** The fields for the outer object and captured variables. */
    @Test
    void ofFieldsThatTheCompilerAdds() throws Exception {
        byte[] result = JmcVisitor.transform(early(Opcodes.V17, "Early.java", Opcodes.ACC_SYNTHETIC));
        assertEquals(0, reportedWrites(result));
        verify(result);
    }

    /** No Java compiler writes such a class; it shows that the rule depends on the field. */
    @Test
    void ofOtherFieldsInAnOlderJavaClassIsReported() {
        assertEquals(2, reportedWrites(JmcVisitor.transform(early(Opcodes.V21, "Early.java", 0))));
    }

    /**
     * As scalac compiles {@code super(if (bad) new Dead(throw ...) else ...)}: the object is made and its
     * constructor never called. The write after {@code super()} is reported all the same.
     */
    @Test
    void afterAnObjectWhoseConstructorIsNotCalled() throws Exception {
        for (String dead : new String[] {"java/lang/Object", "java/lang/Integer"}) {
            Label good = new Label();
            byte[] result =
                    constructor(
                            mv -> {
                                mv.visitVarInsn(Opcodes.ILOAD, 1);
                                mv.visitJumpInsn(Opcodes.IFEQ, good);
                                mv.visitTypeInsn(Opcodes.NEW, dead);
                                mv.visitInsn(Opcodes.POP);
                                throwNull(mv);
                                mv.visitLabel(good);
                                callSuper(mv);
                                write(mv);
                                mv.visitInsn(Opcodes.RETURN);
                            });
            assertEquals(1, reportedWrites(result), dead);
            verify(result);
        }
    }

    /** The throw of an argument stands behind the call, and the handler of the body behind the throw. */
    @Test
    void inAHandlerBehindTheThrowOfAnArgument() throws Exception {
        Label bad = new Label();
        Label start = new Label();
        Label end = new Label();
        Label handler = new Label();
        byte[] result =
                constructor(
                        mv -> {
                            mv.visitTryCatchBlock(start, end, handler, "java/lang/Throwable");
                            mv.visitVarInsn(Opcodes.ILOAD, 1);
                            mv.visitJumpInsn(Opcodes.IFNE, bad);
                            callSuper(mv);
                            mv.visitLabel(start);
                            write(mv);
                            mv.visitLabel(end);
                            mv.visitInsn(Opcodes.RETURN);
                            mv.visitLabel(bad);
                            throwNull(mv);
                            mv.visitLabel(handler);
                            mv.visitInsn(Opcodes.POP);
                            write(mv);
                            mv.visitInsn(Opcodes.RETURN);
                        });
        assertEquals(2, reportedWrites(result));
        verify(result);
    }

    private static void throwNull(MethodVisitor mv) {
        mv.visitInsn(Opcodes.ACONST_NULL);
        mv.visitTypeInsn(Opcodes.CHECKCAST, "java/lang/Error");
        mv.visitInsn(Opcodes.ATHROW);
    }

    private static void callSuper(MethodVisitor mv) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
    }

    private static void write(MethodVisitor mv) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitFieldInsn(Opcodes.PUTFIELD, "Early", "n", "I");
    }

    /** The class Early with a field n and this constructor, whose parameter is an int, instrumented. */
    private static byte[] constructor(Consumer<MethodVisitor> code) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, "Early", null, "java/lang/Object", null);
        cw.visitSource("Early.scala", null);
        cw.visitField(Opcodes.ACC_PUBLIC, "n", "I", null, null).visitEnd();
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_PUBLIC, "<init>", "(I)V", null, null);
        mv.visitCode();
        code.accept(mv);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return JmcVisitor.transform(cw.toByteArray());
    }
}
