package org.mpi_sws.jmc.agent.visitors;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/** A class that would get a method above the limit of the JVM keeps the other instrumentation. */
class LargeMethodTest {

    /** A method that stores its argument in all elements of an array, and in a field at the end. */
    private static byte[] withStores(int stores) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "Large", null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_STATIC, "field", "Ljava/lang/Object;", null, null).visitEnd();
        MethodVisitor mv =
                cw.visitMethod(
                        Opcodes.ACC_STATIC,
                        "fill",
                        "([Ljava/lang/Object;Ljava/lang/Object;)V",
                        null,
                        null);
        mv.visitCode();
        for (int i = 0; i < stores; i++) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitIntInsn(Opcodes.SIPUSH, i);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitInsn(Opcodes.AASTORE);
        }
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, "Large", "field", "Ljava/lang/Object;");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** How often the methods of the class call the method of the runtime. */
    private static int calls(byte[] classFile, String owner, String method) {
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
                                        if (o.endsWith(owner) && m.startsWith(method)) {
                                            calls[0]++;
                                        }
                                    }
                                };
                            }
                        },
                        0);
        return calls[0];
    }

    @Test
    void storesAreChecked() {
        byte[] result = JmcVisitor.transform(withStores(10));
        assertEquals(10, calls(result, "JmcRefusal", "refuseStore"));
        assertEquals(1, calls(result, "JmcRuntimeUtils", "writeEvent"));
    }

    @Test
    void aMethodThatWouldBecomeTooLargeIsStillInstrumented() {
        byte[] result = JmcVisitor.transform(withStores(5000));
        assertEquals(0, calls(result, "JmcRefusal", "refuseStore"));
        assertEquals(1, calls(result, "JmcRuntimeUtils", "writeEvent"));
    }

    /** The runtime is told when such a method runs, because it does not see the elements. */
    @Test
    void theEventsOfArrayElementsAreLeftOutLast() {
        byte[] small = JmcVisitor.transform(withStores(10));
        assertEquals(10, calls(small, "JmcArrays", "storeRef"));
        assertEquals(0, calls(small, "JmcArrays", "notTracked"));
        byte[] large = JmcVisitor.transform(withStores(9000));
        assertEquals(0, calls(large, "JmcArrays", "storeRef"));
        assertEquals(1, calls(large, "JmcArrays", "notTracked"));
        assertEquals(1, calls(large, "JmcRuntimeUtils", "writeEvent"));
    }

    /** A class with an assertion, whose static initializer fills an array of the given size. */
    private static byte[] withTable(int size) {
        ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC, "Large", null, "java/lang/Object", null);
        cw.visitField(Opcodes.ACC_STATIC | Opcodes.ACC_FINAL, "T", "[I", null, null).visitEnd();
        cw.visitField(
                        Opcodes.ACC_STATIC | Opcodes.ACC_FINAL | Opcodes.ACC_SYNTHETIC,
                        "$assertionsDisabled",
                        "Z",
                        null,
                        null)
                .visitEnd();
        MethodVisitor mv = cw.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        Label disabled = new Label();
        Label store = new Label();
        mv.visitLdcInsn(Type.getObjectType("Large"));
        mv.visitMethodInsn(
                Opcodes.INVOKEVIRTUAL, "java/lang/Class", "desiredAssertionStatus", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFNE, disabled);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitJumpInsn(Opcodes.GOTO, store);
        mv.visitLabel(disabled);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitLabel(store);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, "Large", "$assertionsDisabled", "Z");
        mv.visitIntInsn(Opcodes.SIPUSH, size);
        mv.visitIntInsn(Opcodes.NEWARRAY, Opcodes.T_INT);
        for (int i = 0; i < size; i++) {
            mv.visitInsn(Opcodes.DUP);
            mv.visitIntInsn(Opcodes.SIPUSH, i);
            mv.visitIntInsn(Opcodes.SIPUSH, 1000 + i);
            mv.visitInsn(Opcodes.IASTORE);
        }
        mv.visitFieldInsn(Opcodes.PUTSTATIC, "Large", "T", "[I");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** With managed static initialization the initializer moves to another method. */
    @Test
    void aStaticInitializerThatWouldBecomeTooLarge() {
        for (boolean managed : new boolean[] {false, true}) {
            byte[] small = JmcVisitor.transform(withTable(10), managed);
            assertEquals(10, calls(small, "JmcArrays", "storeInt"), "managed " + managed);
            assertEquals(0, calls(small, "JmcArrays", "notTracked"), "managed " + managed);
            byte[] large = JmcVisitor.transform(withTable(7500), managed);
            assertEquals(0, calls(large, "JmcArrays", "storeInt"), "managed " + managed);
            assertEquals(1, calls(large, "JmcArrays", "notTracked"), "managed " + managed);
            assertEquals(1, calls(large, "Class", "desiredAssertionStatus"), "managed " + managed);
        }
    }
}
