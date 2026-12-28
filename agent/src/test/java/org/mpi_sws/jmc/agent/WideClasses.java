package org.mpi_sws.jmc.agent;

import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Valid classes near the class-file member limits, built with ASM.
 *
 * <p>Methods are named {@code m0 … m255}, each name with up to 256 descriptors of eight {@code int}
 * or {@code boolean} parameters, so a class can have 65,536 methods with a small constant pool.
 * The first method, {@code m0(IIIIIIII)V}, is an instance method with access flags 0; every other
 * method is {@code public static}; each body is {@code return}.
 */
final class WideClasses {

    /** Internal-name prefix of the classes. */
    static final String PKG = "org/mpi_sws/jmcagentfixtures/hand/";

    /** Not instantiable. */
    private WideClasses() {}

    /**
     * The descriptor of method number {@code j} of a name.
     *
     * @param j 0 to 255
     * @return eight parameters, bit {@code b} of {@code j} choosing {@code Z} over {@code I}
     */
    static String descriptor(int j) {
        StringBuilder sb = new StringBuilder("(");
        for (int b = 0; b < 8; b++) {
            sb.append(((j >> b) & 1) == 1 ? 'Z' : 'I');
        }
        return sb.append(")V").toString();
    }

    /**
     * A class with the given number of methods and resettable statics, and no initializer.
     *
     * @param simpleName the simple name
     * @param methods the number of methods, at most 65,536
     * @param statics the number of non-final {@code static int} fields: one is named {@code c} and
     *     carries the constant 7; more are named {@code f0, f1, …} without a constant
     * @return the class file
     */
    static byte[] wide(String simpleName, int methods, int statics) {
        ClassWriter cw = new ClassWriter(0);
        cw.visit(Opcodes.V17, Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER, PKG + simpleName, null, "java/lang/Object", null);
        if (statics == 1) {
            cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "c", "I", null, 7).visitEnd();
        } else {
            for (int i = 0; i < statics; i++) {
                cw.visitField(Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC, "f" + i, "I", null, null).visitEnd();
            }
        }
        for (int k = 0; k < methods; k++) {
            boolean first = k == 0;
            MethodVisitor mv = cw.visitMethod(first ? 0 : Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC,
                    "m" + (k / 256), descriptor(k % 256), null, null);
            mv.visitCode();
            mv.visitInsn(Opcodes.RETURN);
            mv.visitMaxs(0, first ? 9 : 8);
            mv.visitEnd();
        }
        cw.visitEnd();
        return cw.toByteArray();
    }

    /**
     * The number of methods a class file declares, read from its {@code methods_count} item.
     *
     * @param b the class file
     * @return the count as written (truncated if the writer truncated it)
     */
    static int declaredMethodCount(byte[] b) {
        org.objectweb.asm.tree.ClassNode cn = new org.objectweb.asm.tree.ClassNode();
        new org.objectweb.asm.ClassReader(b).accept(cn, org.objectweb.asm.ClassReader.SKIP_CODE);
        return cn.methods.size();
    }
}
