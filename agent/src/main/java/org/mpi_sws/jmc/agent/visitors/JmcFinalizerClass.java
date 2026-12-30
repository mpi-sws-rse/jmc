package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Lets the methods of a class with a finalizer tell the runtime that they run: the agent makes no
 * events in such a class, so that JMC sees no field that they use and no lock that they take. The finalizer itself
 * tells nothing, since the garbage collector decides whether it runs, and neither do the static
 * initializer and a constructor that only calls that of the superclass.
 */
final class JmcFinalizerClass {

    private JmcFinalizerClass() {}

    /**
     * Adds the notes.
     *
     * @param classFile a class with a finalizer
     * @return the class with the notes, or {@code classFile} itself if it needs none
     */
    static byte[] note(byte[] classFile) {
        ClassNode node = new ClassNode();
        new ClassReader(classFile).accept(node, 0);
        boolean noted = false;
        for (MethodNode method : node.methods) {
            if (method.instructions.size() == 0
                    || method.name.equals("<clinit>")
                    || method.name.equals("finalize") && method.desc.equals("()V")
                    || isEmptyConstructor(method)) {
                continue;
            }
            InsnList note = new InsnList();
            note.add(new LdcInsnNode(node.name.replace('/', '.')));
            note.add(
                    new MethodInsnNode(
                            Opcodes.INVOKESTATIC,
                            "org/mpi_sws/jmc/runtime/JmcRuntime",
                            "noteClassWithFinalizer",
                            "(Ljava/lang/String;)V",
                            false));
            method.instructions.insert(note);
            noted = true;
        }
        if (!noted) {
            return classFile;
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }

    private static boolean isEmptyConstructor(MethodNode method) {
        if (!method.name.equals("<init>")) {
            return false;
        }
        int calls = 0;
        for (AbstractInsnNode instruction : method.instructions) {
            int opcode = instruction.getOpcode();
            if (opcode == Opcodes.INVOKESPECIAL) {
                calls++;
            } else if (opcode >= 0 && opcode != Opcodes.ALOAD && opcode != Opcodes.RETURN) {
                return false;
            }
        }
        return calls == 1;
    }
}
