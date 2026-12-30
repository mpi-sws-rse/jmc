package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

/**
 * Lets the methods of a class with a finalizer tell the runtime that they run: the agent leaves such a
 * class as it is, so that JMC sees no field that they use and no lock that they take. The finalizer itself
 * tells nothing, since the garbage collector decides whether it runs, and neither does the static
 * initializer.
 */
final class JmcFinalizerClass {

    private JmcFinalizerClass() {}

    /**
     * Adds the notes.
     *
     * @param classFile a class with a finalizer
     * @return the class with the notes
     */
    static byte[] note(byte[] classFile) {
        ClassNode node = new ClassNode();
        new ClassReader(classFile).accept(node, 0);
        for (MethodNode method : node.methods) {
            if (method.instructions.size() == 0
                    || method.name.equals("<clinit>")
                    || method.name.equals("finalize") && method.desc.equals("()V")) {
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
        }
        ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        node.accept(writer);
        return writer.toByteArray();
    }
}
