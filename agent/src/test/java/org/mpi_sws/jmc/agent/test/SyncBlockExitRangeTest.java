package org.mpi_sws.jmc.agent.test;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.agent.visitors.JmcSyncMethodVisitor;
import org.mpi_sws.jmc.agent.visitors.JmcSyncScanData;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * The exception table of rewritten synchronized blocks. javac lets the release handler of a block
 * cover the block's exits, its own exit included; once the exit is a call that can throw, a throw
 * from it re-entered the handler for ever. After the rewrite no exit may be covered by the release
 * handler of its own monitor, every other instruction of the block must still be covered by it,
 * and an exit of an inner block must still be covered by the handler of the enclosing block. A
 * block shape javac does not emit is left as it is. Nothing is loaded or run.
 */
class SyncBlockExitRangeTest {

    private static final String RUNTIME = "org/mpi_sws/jmc/runtime/JmcRuntimeUtils";

    private static byte[] classBytes(String internalName) throws IOException {
        try (InputStream in =
                SyncBlockExitRangeTest.class.getResourceAsStream("/" + internalName + ".class")) {
            Assertions.assertNotNull(in, internalName);
            return in.readAllBytes();
        }
    }

    private static JmcSyncScanData blocksOnly() {
        JmcSyncScanData data = new JmcSyncScanData();
        data.setHasSyncBlocks(true);
        return data;
    }

    private static ClassNode rewrite(byte[] bytes) {
        ClassNode out = new ClassNode();
        new ClassReader(bytes).accept(new JmcSyncMethodVisitor(out, blocksOnly()), 0);
        return out;
    }

    private static MethodNode method(ClassNode cn, String name) {
        for (MethodNode m : cn.methods) {
            if (m.name.equals(name)) {
                return m;
            }
        }
        throw new AssertionError("no method " + name);
    }

    private static AbstractInsnNode real(AbstractInsnNode i) {
        while (i != null && i.getOpcode() < 0) {
            i = i.getNext();
        }
        return i;
    }

    private static boolean isCall(AbstractInsnNode i, String name) {
        return i instanceof MethodInsnNode
                && ((MethodInsnNode) i).owner.equals(RUNTIME)
                && ((MethodInsnNode) i).name.equals(name);
    }

    /** The monitor local of an exit call ({@code ALOAD k; INVOKESTATIC syncBlockUnLock}). */
    private static int exitLocal(AbstractInsnNode exit) {
        AbstractInsnNode p = exit.getPrevious();
        while (p.getOpcode() < 0) {
            p = p.getPrevious();
        }
        Assertions.assertEquals(Opcodes.ALOAD, p.getOpcode());
        return ((VarInsnNode) p).var;
    }

    /** The monitor local a handler releases (rewritten javac shape), or -1. */
    private static int releasedLocal(TryCatchBlockNode e) {
        if (e.type != null) {
            return -1;
        }
        AbstractInsnNode store = real(e.handler);
        AbstractInsnNode load = real(store.getNext());
        AbstractInsnNode exit = real(load.getNext());
        if (store.getOpcode() != Opcodes.ASTORE
                || load.getOpcode() != Opcodes.ALOAD
                || !isCall(exit, "syncBlockUnLock")) {
            return -1;
        }
        return ((VarInsnNode) load).var;
    }

    private static boolean covers(MethodNode m, TryCatchBlockNode e, AbstractInsnNode insn) {
        int at = m.instructions.indexOf(insn);
        return m.instructions.indexOf(e.start) < at && at < m.instructions.indexOf(e.end);
    }

    private static List<AbstractInsnNode> calls(MethodNode m, String name) {
        List<AbstractInsnNode> out = new ArrayList<>();
        for (AbstractInsnNode i : m.instructions) {
            if (isCall(i, name)) {
                out.add(i);
            }
        }
        return out;
    }

    /** No exit is covered by the release handler of its own monitor. */
    private static void assertNoExitInItsOwnHandler(MethodNode m) {
        List<AbstractInsnNode> exits = calls(m, "syncBlockUnLock");
        Assertions.assertFalse(exits.isEmpty(), m.name);
        for (AbstractInsnNode exit : exits) {
            int k = exitLocal(exit);
            for (TryCatchBlockNode e : m.tryCatchBlocks) {
                Assertions.assertFalse(
                        releasedLocal(e) == k && covers(m, e, exit),
                        m.name + ": the exit of local " + k + " at "
                                + m.instructions.indexOf(exit)
                                + " is covered by its own release handler");
            }
        }
    }

    /** Whether some release handler of local {@code k} covers {@code insn}. */
    private static boolean coveredByRelease(MethodNode m, int k, AbstractInsnNode insn) {
        for (TryCatchBlockNode e : m.tryCatchBlocks) {
            if (releasedLocal(e) == k && covers(m, e, insn)) {
                return true;
            }
        }
        return false;
    }

    /** The field writes of the method, in order. */
    private static List<AbstractInsnNode> fieldWrites(MethodNode m) {
        List<AbstractInsnNode> out = new ArrayList<>();
        for (AbstractInsnNode i : m.instructions) {
            if (i.getOpcode() == Opcodes.PUTFIELD) {
                out.add(i);
            }
        }
        return out;
    }

    private static final String SHAPES = "org/mpi_sws/jmc/agent/test/test_programs/SyncBlockShapes";

    @Test
    void singleBlockExitsAreOutsideTheirHandlerAndTheBodyIsInside() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "single");
        assertNoExitInItsOwnHandler(m);
        Assertions.assertEquals(2, calls(m, "syncBlockUnLock").size());
        int k = exitLocal(calls(m, "syncBlockUnLock").get(0));
        Assertions.assertTrue(coveredByRelease(m, k, fieldWrites(m).get(0)), "body not covered");
    }

    @Test
    void nestedBlocksInnerExitsStayInsideTheOuterHandler() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "nested");
        assertNoExitInItsOwnHandler(m);
        List<AbstractInsnNode> exits = calls(m, "syncBlockUnLock");
        // inner normal exit, inner handler exit, outer normal exit, outer handler exit
        Assertions.assertEquals(4, exits.size());
        int outer = exitLocal(exits.get(2));
        int inner = exitLocal(exits.get(0));
        Assertions.assertNotEquals(outer, inner);
        Assertions.assertEquals(inner, exitLocal(exits.get(1)));
        Assertions.assertTrue(coveredByRelease(m, outer, exits.get(0)), "inner normal exit");
        Assertions.assertTrue(coveredByRelease(m, outer, exits.get(1)), "inner handler exit");
        List<AbstractInsnNode> writes = fieldWrites(m);
        Assertions.assertTrue(coveredByRelease(m, outer, writes.get(0)), "x = 1");
        Assertions.assertTrue(coveredByRelease(m, inner, writes.get(1)), "x = 2 (inner)");
        Assertions.assertTrue(coveredByRelease(m, outer, writes.get(1)), "x = 2 (outer)");
        Assertions.assertTrue(coveredByRelease(m, outer, writes.get(2)), "x = 3");
    }

    @Test
    void everyExitOfABlockLeftSeveralWaysIsOutsideItsHandler() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "severalExits");
        assertNoExitInItsOwnHandler(m);
        Assertions.assertTrue(calls(m, "syncBlockUnLock").size() >= 3);
        int k = exitLocal(calls(m, "syncBlockUnLock").get(0));
        Assertions.assertTrue(coveredByRelease(m, k, fieldWrites(m).get(0)), "body not covered");
    }

    @Test
    void catchAllOfTheProgramStillCoversTheBlockAndItsExits() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "catchAllAround");
        assertNoExitInItsOwnHandler(m);
        for (AbstractInsnNode exit : calls(m, "syncBlockUnLock")) {
            boolean byProgram = false;
            for (TryCatchBlockNode e : m.tryCatchBlocks) {
                if ("java/lang/Throwable".equals(e.type) && covers(m, e, exit)) {
                    byProgram = true;
                }
            }
            Assertions.assertTrue(
                    byProgram, "the program's catch must still cover the exit at "
                            + m.instructions.indexOf(exit));
        }
    }

    @Test
    void blockInsideAnotherBlocksFinallyPathIsOutsideOnlyItsOwnHandler() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "blockInsideFinally");
        assertNoExitInItsOwnHandler(m);
    }

    @Test
    void returnFromANestedBlockLeavesTheInnerExitInTheOuterHandler() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "returnFromNested");
        assertNoExitInItsOwnHandler(m);
        // the return path: inner exit then outer exit, in a row
        List<AbstractInsnNode> exits = calls(m, "syncBlockUnLock");
        int outer = exitLocal(exits.get(1));
        int inner = exitLocal(exits.get(0));
        Assertions.assertNotEquals(outer, inner, "the first two exits are the return path");
        for (AbstractInsnNode exit : exits) {
            if (exitLocal(exit) == inner) {
                Assertions.assertTrue(
                        coveredByRelease(m, outer, exit),
                        "inner exit at " + m.instructions.indexOf(exit) + " not in the outer handler");
            }
        }
        List<AbstractInsnNode> writes = fieldWrites(m);
        Assertions.assertTrue(coveredByRelease(m, inner, writes.get(1)), "x = 2 (inner)");
        Assertions.assertTrue(coveredByRelease(m, outer, writes.get(2)), "x = 3");
    }

    @Test
    void returnThroughAFinallyInsideABlockIsOutsideItsHandler() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "returnThroughFinallyInsideBlock");
        assertNoExitInItsOwnHandler(m);
        int k = exitLocal(calls(m, "syncBlockUnLock").get(0));
        for (AbstractInsnNode w : fieldWrites(m)) {
            Assertions.assertTrue(
                    coveredByRelease(m, k, w), "write at " + m.instructions.indexOf(w) + " not covered");
        }
    }

    @Test
    void blockLeftByContinueIsOutsideItsHandler() throws IOException {
        MethodNode m = method(rewrite(classBytes(SHAPES)), "continueInLoop");
        assertNoExitInItsOwnHandler(m);
        Assertions.assertTrue(calls(m, "syncBlockUnLock").size() >= 3);
        int k = exitLocal(calls(m, "syncBlockUnLock").get(0));
        Assertions.assertTrue(coveredByRelease(m, k, fieldWrites(m).get(0)), "body not covered");
    }

    /**
     * A block inside a synchronized method: the body goes to the renamed copy, which must have its
     * exits out of their own handler, and the generated wrapper must still carry the method's
     * annotation (recorded while the body is replayed).
     */
    @Test
    void blockInsideASynchronizedMethodIsOutsideItsHandler() throws IOException {
        ClassNode cn = rewrite(classBytes(SHAPES));
        MethodNode body = method(cn, "blockInsideSynchronizedMethod$unsynchronized");
        assertNoExitInItsOwnHandler(body);
        Assertions.assertEquals(2, calls(body, "syncBlockUnLock").size());
        int k = exitLocal(calls(body, "syncBlockUnLock").get(0));
        Assertions.assertTrue(coveredByRelease(body, k, fieldWrites(body).get(0)), "body not covered");
        MethodNode wrapper = method(cn, "blockInsideSynchronizedMethod");
        Assertions.assertEquals(0, wrapper.access & Opcodes.ACC_SYNCHRONIZED, "wrapper flag");
        Assertions.assertTrue(
                wrapper.visibleAnnotations != null
                        && wrapper.visibleAnnotations.stream()
                                .anyMatch(a -> a.desc.equals("Ljava/lang/Deprecated;")),
                "the wrapper lost the method's annotation");
    }

    /**
     * A block shape javac does not emit (the handler exits without keeping the exception in a
     * local, and covers itself; another compiler may emit it) is left as it is: the class is byte
     * for byte what replacing the two monitor instructions alone makes of it. This pins the known
     * limit of the rewrite: for such a shape an exit that keeps throwing still repeats.
     */
    @Test
    void shapeJavacDoesNotEmitIsLeftByteForByte() {
        byte[] input = handBuiltClass();
        ClassWriter rewritten = new ClassWriter(0);
        new ClassReader(input).accept(new JmcSyncMethodVisitor(rewritten, blocksOnly()), 0);
        ClassWriter reference = new ClassWriter(0);
        new ClassReader(input).accept(new MonitorCallsOnly(reference), 0);
        Assertions.assertArrayEquals(reference.toByteArray(), rewritten.toByteArray());
        // and the self-covering entry is still there
        ClassNode cn = new ClassNode();
        new ClassReader(rewritten.toByteArray()).accept(cn, 0);
        MethodNode m = method(cn, "m");
        Assertions.assertEquals(2, m.tryCatchBlocks.size());
        TryCatchBlockNode self = m.tryCatchBlocks.get(1);
        Assertions.assertSame(self.start, self.handler);
    }

    /**
     * {@code static void m(Object o)}: {@code ALOAD 0; MONITORENTER; ALOAD 0; INVOKEVIRTUAL
     * hashCode; POP; ALOAD 0; MONITOREXIT; RETURN; H: ALOAD 0; MONITOREXIT; ATHROW}, with entries
     * [body, H) any and [H, end) any. Class version 1.6: no stack map frames.
     */
    private static byte[] handBuiltClass() {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V1_6, Opcodes.ACC_PUBLIC, "p/HandBuilt", null, "java/lang/Object", null);
        MethodVisitor mv =
                cw.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "m", "(Ljava/lang/Object;)V", null,
                        null);
        Label body = new Label();
        Label bodyEnd = new Label();
        Label handler = new Label();
        Label handlerEnd = new Label();
        mv.visitCode();
        mv.visitTryCatchBlock(body, bodyEnd, handler, null);
        mv.visitTryCatchBlock(handler, handlerEnd, handler, null);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.MONITORENTER);
        mv.visitLabel(body);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "hashCode", "()I", false);
        mv.visitInsn(Opcodes.POP);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.MONITOREXIT);
        mv.visitLabel(bodyEnd);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitLabel(handler);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitInsn(Opcodes.MONITOREXIT);
        mv.visitLabel(handlerEnd);
        mv.visitInsn(Opcodes.ATHROW);
        mv.visitMaxs(2, 1);
        mv.visitEnd();
        cw.visitEnd();
        return cw.toByteArray();
    }

    /** The reference: replaces the two monitor instructions by the runtime calls, nothing else. */
    private static final class MonitorCallsOnly extends ClassVisitor {
        MonitorCallsOnly(ClassVisitor cv) {
            super(Opcodes.ASM9, cv);
        }

        @Override
        public MethodVisitor visitMethod(
                int access, String name, String desc, String signature, String[] exceptions) {
            return new MethodVisitor(
                    Opcodes.ASM9, super.visitMethod(access, name, desc, signature, exceptions)) {
                @Override
                public void visitInsn(int opcode) {
                    if (opcode == Opcodes.MONITORENTER || opcode == Opcodes.MONITOREXIT) {
                        super.visitMethodInsn(
                                Opcodes.INVOKESTATIC,
                                RUNTIME,
                                opcode == Opcodes.MONITORENTER ? "syncBlockLock" : "syncBlockUnLock",
                                "(Ljava/lang/Object;)V",
                                false);
                    } else {
                        super.visitInsn(opcode);
                    }
                }
            };
        }
    }
}
