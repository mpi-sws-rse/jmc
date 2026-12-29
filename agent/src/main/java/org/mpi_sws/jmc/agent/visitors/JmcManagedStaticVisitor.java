package org.mpi_sws.jmc.agent.visitors;

import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a class's static initialization so that JMC, not the JVM, decides when it happens.
 *
 * <p>Used only when the agent runs with managed static initialization; the legacy chain uses
 * {@link JmcStaticMethodVisitor} instead and the two are never combined. For a class (not an
 * interface) this visitor produces:
 *
 * <ul>
 *   <li>a <b>physical {@code <clinit>}</b> that has no observable effect. It contains javac's
 *       assertion-status sequence when the class has one, and nothing else; without that sequence
 *       the class has no {@code <clinit>} at all. The JVM may run it at any time, on any thread:
 *       it calls nothing of JMC and cannot yield.
 *   <li><b>{@code $jmc$staticInitBody()}</b>, {@code public static synthetic}: the body of the
 *       original {@code <clinit>} as the visitors upstream instrumented it, without the
 *       assertion-status sequence. Omitted when nothing but a {@code return} remains.
 *   <li><b>{@code $jmc$staticReset()}</b>, {@code public static synthetic}: stores into every
 *       resettable static field the value the JVM gives it at preparation — its {@code
 *       ConstantValue} if it has one, otherwise the default of its type. The stores are plain
 *       {@code putstatic} instructions and report no event. Omitted when the class has no
 *       resettable static field. When the class has more resettable fields than fit in one
 *       method, the stores are in {@code private static synthetic} methods named {@code
 *       $jmc$staticReset$0}, {@code $jmc$staticReset$1}, … and the reset method calls them in
 *       order.
 * </ul>
 *
 * <p>A static field is resettable unless {@link JmcStaticInitScan} decided it stays {@code final}
 * (a static final the class never legally writes, or the assertion-status field). Every other
 * static final loses the modifier, because it is assigned outside {@code <clinit>}; nothing is
 * added to the class to mark it. A static final whose type a visitor upstream changed is always
 * resettable, see {@link #visitField}.
 *
 * <p><b>Position in the chain.</b> This visitor must be the last transforming one before the class
 * writer (only {@link JmcMemberCountGuard}, which changes nothing, stands between them).
 * The visitors above it then instrument the original {@code <clinit>} like any other method, and
 * what they emit ends up in {@code $jmc$staticInitBody}; the physical {@code <clinit>}, the
 * reset method and its parts are written directly to the class writer and are seen by no other
 * visitor.
 *
 * <p><b>Limit.</b> Every store of the reset needs a field reference in the constant pool. A class
 * with so many resettable static fields that the pool of the emitted class exceeds the class-file
 * limit cannot be emitted; the agent rejects it. The same holds for a class that, with the
 * generated methods, would declare more methods than a class file allows ({@link
 * JmcMemberCountGuard}).
 *
 * <p>For an interface the class is passed through unchanged.
 */
public class JmcManagedStaticVisitor extends ClassVisitor {

    /** Internal name of the runtime class that registers static executor fields. */
    private static final String RUNTIME_UTILS = "org/mpi_sws/jmc/runtime/JmcRuntimeUtils";

    /** The decisions of the pre-pass over the received class file. */
    private final JmcStaticInitScan scan;

    /** Internal name of the class being visited. */
    private String className;

    /**
     * Largest number of stores written into one generated method. A store is a constant load of at
     * most three bytes and a three-byte {@code putstatic}, and a method's code must stay below
     * 65536 bytes.
     */
    static final int RESET_STORES_PER_METHOD = 8000;

    /** Access flags of {@code $jmc$staticReset()}. */
    private static final int RESET_ACCESS =
            Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC;

    /** Whether the class being visited is an interface. */
    private boolean isInterface;

    /** The static fields the reset method assigns, in declaration order. */
    private final List<ResetField> resetFields = new ArrayList<>();

    /** Names of static {@code ExecutorService} fields, registered at the end of the body. */
    private final List<String> staticExecutorFields = new ArrayList<>();

    /**
     * The instrumented {@code <clinit>}, buffered until the end of the class; {@code null} if none.
     */
    private MethodNode clinit;

    /**
     * @param classVisitor the class writer (see the class comment on the position in the chain)
     * @param scan the result of the pre-pass over the class file the agent received
     */
    public JmcManagedStaticVisitor(ClassVisitor classVisitor, JmcStaticInitScan scan) {
        super(Opcodes.ASM9, classVisitor);
        this.scan = scan;
    }

    /**
     * Records the name of the class and whether it is an interface, then forwards the header.
     *
     * @param version the class-file version
     * @param access the access flags of the class
     * @param name the internal name of the class
     * @param signature the generic signature, or {@code null}
     * @param superName the internal name of the superclass
     * @param interfaces the internal names of the implemented interfaces
     */
    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
        this.className = name;
        this.isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
        super.visit(version, access, name, signature, superName, interfaces);
    }

    /**
     * Forwards a field; a static field that does not stay {@code final} is recorded for the reset
     * method and loses the modifier.
     *
     * <p>The descriptor seen here can differ from the one in the received class file, because a
     * visitor upstream may have retyped the field. The scan knows the original descriptor, so it
     * does not find a retyped field, and the field is treated as resettable: it loses {@code
     * final} and is reset to {@code null}. This is right for a retyped static final the class
     * writes, and changes nothing observable for one it never writes, whose value is {@code null}
     * either way. Constants have a primitive or {@code String} type and are never retyped.
     */
    @Override
    public FieldVisitor visitField(
            int access, String name, String desc, String signature, Object value) {
        if (isInterface || (access & Opcodes.ACC_STATIC) == 0) {
            return super.visitField(access, name, desc, signature, value);
        }
        if (scan.isEmittedFinalStatic(name, desc)) {
            return super.visitField(access, name, desc, signature, value);
        }
        resetFields.add(new ResetField(name, desc, value));
        if (desc.equals("Ljava/util/concurrent/ExecutorService;")
                || desc.equals("Ljava/util/concurrent/ScheduledExecutorService;")) {
            staticExecutorFields.add(name);
        }
        return super.visitField(access & ~Opcodes.ACC_FINAL, name, desc, signature, value);
    }

    /**
     * Buffers the static initializer of a class instead of forwarding it; every other method is
     * forwarded unchanged.
     */
    @Override
    public MethodVisitor visitMethod(
            int access, String name, String desc, String signature, String[] exceptions) {
        if (!isInterface && "<clinit>".equals(name) && "()V".equals(desc)) {
            clinit = new MethodNode(Opcodes.ASM9, access, name, desc, signature, exceptions);
            return clinit;
        }
        return super.visitMethod(access, name, desc, signature, exceptions);
    }

    /** Emits the physical {@code <clinit>}, the reset method and the initializer body. */
    @Override
    public void visitEnd() {
        if (!isInterface) {
            Type assertionStatusClass = scan.getAssertionStatusClass();
            if (assertionStatusClass != null) {
                removeAssertionStatusSequence();
                emitPhysicalClinit(assertionStatusClass);
            }
            if (!resetFields.isEmpty()) {
                emitStaticReset();
            }
            if (clinit != null && hasEffect(clinit.instructions)) {
                emitStaticInitBody();
            }
        }
        super.visitEnd();
    }

    /**
     * Removes javac's assertion-status sequence from the buffered initializer.
     *
     * <p>The pre-pass found the sequence in the received class file. If the buffered method does
     * not start with it any more, a visitor upstream changed it, and the class cannot be split
     * correctly: this fails the instrumentation of the class. One call may stand before it and stays:
     * the note that the method is too large for the events of array elements.
     */
    private void removeAssertionStatusSequence() {
        List<AbstractInsnNode> real = new ArrayList<>(7);
        if (clinit != null) {
            for (AbstractInsnNode insn : clinit.instructions) {
                if (insn.getOpcode() >= 0 && !(real.isEmpty() && isArrayNote(insn))) {
                    real.add(insn);
                    if (real.size() == 7) {
                        break;
                    }
                }
            }
        }
        if (!JmcStaticInitScan.isAssertionStatusSequence(real, className)) {
            throw new IllegalStateException("assertion-status sequence changed by instrumentation");
        }
        for (AbstractInsnNode insn : real) {
            clinit.instructions.remove(insn);
        }
    }

    /** Whether it is the call that {@link JmcReadWriteVisitor} puts at the beginning of a method. */
    private static boolean isArrayNote(AbstractInsnNode insn) {
        return insn instanceof MethodInsnNode call
                && call.owner.equals("org/mpi_sws/jmc/runtime/JmcArrays")
                && call.name.equals("notTracked");
    }

    /**
     * Writes the physical {@code <clinit>}: the assertion-status sequence and a return.
     *
     * @param assertionStatusClass the class constant the original sequence loads
     */
    private void emitPhysicalClinit(Type assertionStatusClass) {
        MethodVisitor mv = cv.visitMethod(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
        mv.visitCode();
        Label disabled = new Label();
        Label store = new Label();
        mv.visitLdcInsn(assertionStatusClass);
        mv.visitMethodInsn(
                Opcodes.INVOKEVIRTUAL, "java/lang/Class", "desiredAssertionStatus", "()Z", false);
        mv.visitJumpInsn(Opcodes.IFNE, disabled);
        mv.visitInsn(Opcodes.ICONST_1);
        mv.visitJumpInsn(Opcodes.GOTO, store);
        mv.visitLabel(disabled);
        mv.visitInsn(Opcodes.ICONST_0);
        mv.visitLabel(store);
        mv.visitFieldInsn(Opcodes.PUTSTATIC, className, JmcStaticInitScan.ASSERTIONS_DISABLED, "Z");
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(-1, -1);
        mv.visitEnd();
    }

    /**
     * Writes {@code $jmc$staticReset()}: one plain store per resettable static field. A store
     * takes at most six bytes of code, so up to {@link #RESET_STORES_PER_METHOD} stores fit in one
     * method. A class with more resettable fields gets its stores in private helper methods named
     * {@link JmcClassMetadata#STATIC_RESET_PART_PREFIX} plus an index, and the reset method calls
     * them in order.
     */
    private void emitStaticReset() {
        if (resetFields.size() <= RESET_STORES_PER_METHOD) {
            MethodVisitor mv = visitResetMethod(RESET_ACCESS, JmcClassMetadata.STATIC_RESET_NAME);
            emitResetStores(mv, resetFields);
            return;
        }
        List<String> parts = new ArrayList<>();
        for (int from = 0; from < resetFields.size(); from += RESET_STORES_PER_METHOD) {
            String part = JmcClassMetadata.STATIC_RESET_PART_PREFIX + parts.size();
            parts.add(part);
            int to = Math.min(resetFields.size(), from + RESET_STORES_PER_METHOD);
            emitResetStores(
                    visitResetMethod(
                            Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC, part),
                    resetFields.subList(from, to));
        }
        MethodVisitor mv = visitResetMethod(RESET_ACCESS, JmcClassMetadata.STATIC_RESET_NAME);
        for (String part : parts) {
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    className,
                    part,
                    JmcClassMetadata.STATIC_HELPER_DESCRIPTOR,
                    false);
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(-1, -1);
        mv.visitEnd();
    }

    /**
     * Starts a generated static method without parameters and result.
     *
     * @param access the access flags of the method
     * @param name the name of the method
     * @return the visitor of the method, with its code started
     */
    private MethodVisitor visitResetMethod(int access, String name) {
        MethodVisitor mv =
                cv.visitMethod(access, name, JmcClassMetadata.STATIC_HELPER_DESCRIPTOR, null, null);
        mv.visitCode();
        return mv;
    }

    /**
     * Writes the stores of the given fields, then the return, and ends the method.
     *
     * @param mv the visitor of a method whose code is started
     * @param fields the fields to store the preparation values into
     */
    private void emitResetStores(MethodVisitor mv, List<ResetField> fields) {
        for (ResetField field : fields) {
            if (field.constantValue() != null) {
                mv.visitLdcInsn(field.constantValue());
            } else {
                switch (Type.getType(field.desc()).getSort()) {
                    case Type.BOOLEAN:
                    case Type.BYTE:
                    case Type.CHAR:
                    case Type.SHORT:
                    case Type.INT:
                        mv.visitInsn(Opcodes.ICONST_0);
                        break;
                    case Type.LONG:
                        mv.visitInsn(Opcodes.LCONST_0);
                        break;
                    case Type.FLOAT:
                        mv.visitInsn(Opcodes.FCONST_0);
                        break;
                    case Type.DOUBLE:
                        mv.visitInsn(Opcodes.DCONST_0);
                        break;
                    default:
                        mv.visitInsn(Opcodes.ACONST_NULL);
                        break;
                }
            }
            mv.visitFieldInsn(Opcodes.PUTSTATIC, className, field.name(), field.desc());
        }
        mv.visitInsn(Opcodes.RETURN);
        mv.visitMaxs(-1, -1);
        mv.visitEnd();
    }

    /**
     * Writes {@code $jmc$staticInitBody()} from the buffered initializer. Before each {@code
     * return} it registers the class's static executor fields with the runtime, as the legacy
     * {@code <clinit>} does after the initializer has run.
     */
    private void emitStaticInitBody() {
        if (!staticExecutorFields.isEmpty()) {
            for (AbstractInsnNode insn : clinit.instructions.toArray()) {
                if (insn.getOpcode() == Opcodes.RETURN) {
                    InsnList registration = new InsnList();
                    for (String field : staticExecutorFields) {
                        registration.add(new LdcInsnNode(className.replace('/', '.')));
                        registration.add(new LdcInsnNode(field));
                        registration.add(
                                new MethodInsnNode(
                                        Opcodes.INVOKESTATIC,
                                        RUNTIME_UTILS,
                                        "registerStaticExecutorField",
                                        "(Ljava/lang/String;Ljava/lang/String;)V",
                                        false));
                    }
                    clinit.instructions.insertBefore(insn, registration);
                }
            }
        }
        MethodVisitor mv =
                cv.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                        JmcClassMetadata.STATIC_INIT_BODY_NAME,
                        JmcClassMetadata.STATIC_HELPER_DESCRIPTOR,
                        null,
                        clinit.exceptions.toArray(new String[0]));
        clinit.accept(mv);
    }

    /**
     * Tells whether a method body does anything besides returning.
     *
     * @param instructions the body
     * @return {@code false} if its only instruction is a single {@code return}
     */
    private static boolean hasEffect(InsnList instructions) {
        int real = 0;
        for (AbstractInsnNode insn : instructions) {
            if (insn.getOpcode() >= 0) {
                real++;
                if (insn.getOpcode() != Opcodes.RETURN || real > 1) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * A static field the reset method assigns.
     *
     * @param name the field's name
     * @param desc the field's descriptor as emitted
     * @param constantValue the field's {@code ConstantValue}, or {@code null}
     */
    private record ResetField(String name, String desc, Object constantValue) {}
}
