package org.mpi_sws.jmc.agent.visitors;

import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.util.HashSet;
import java.util.Set;

/**
 * Adds a call to the runtime before each use that makes the JVM initialize a class.
 *
 * <p>Used only when the agent manages static initialization: the static initializer that the JVM
 * runs for a class then does nothing, and the runtime initializes the class at its first use in
 * each execution ({@code StaticInit.ensure}). The uses, and where the call goes:
 *
 * <ul>
 *   <li>making an object: before the {@code new} instruction, so before the arguments of the
 *       constructor are evaluated, and as the first instruction of every constructor, for an
 *       object made by code that this visitor does not see;
 *   <li>calling a static method: as the first instruction of the method;
 *   <li>reading or writing a static field: before the instruction. The runtime finds the class
 *       that declares the field;
 *   <li>{@code Class.forName}: after the call, for the class it returned; with a loader
 *       argument the call goes through the runtime, which knows whether to initialize;
 *   <li>reading or writing a field through {@code java.lang.reflect.Field}: before the call,
 *       for the class that declares the field, if the field is static.
 * </ul>
 *
 * <p>A static initializer that stays with the JVM (of an interface, or of a class that gets
 * only these calls) runs once and not in every execution. It tells the runtime when it begins
 * and ends, also when it ends with an exception.
 *
 * <p>No call is added for a use of a class of the Java platform or of JMC itself, at the
 * beginning of the static initializer or of a generated method, or for a static field that the
 * class itself declares inside its static initializer, static methods and constructors. A
 * field that the class inherits keeps the call: another class or an interface declares it. An
 * interface gets no call at the beginning of its methods; one with a static initializer gets a
 * constant that marks it ({@link JmcClassMetadata#INTERFACE_MARK}).
 */
public class JmcStaticUseVisitor extends ClassVisitor {

    private static final String RUNTIME = "org/mpi_sws/jmc/runtime/StaticInit";

    private static final String FOR_NAME_WITH_LOADER =
            "(Ljava/lang/String;ZLjava/lang/ClassLoader;)Ljava/lang/Class;";

    /** Suffix of the copy that holds the body of a synchronized method. */
    private static final String UNSYNCHRONIZED_SUFFIX = "$unsynchronized";

    /** Prefix of the methods that the agent generates for static initialization. */
    private static final String GENERATED_PREFIX = "$jmc$";

    /** The first class-file version in which a class can be loaded as a constant. */
    private static final int FIRST_VERSION_WITH_CLASS_CONSTANTS = Opcodes.V1_5;

    private String className;
    private boolean isInterface;
    private boolean hasClassConstants;

    /** Whether this visitor must write the stack map frames of the code it adds. */
    private boolean writesFrames;
    private boolean hasInitializer;

    /** The static fields that the class itself declares; a class file lists them first. */
    private final Set<String> ownStaticFields = new HashSet<>();
    private final boolean marksInterfaces;

    /**
     * Adds the calls to a class that gets no other instrumentation, such as an enum. Its own
     * static fields stay as the JVM initialized them, and an interface is not marked.
     *
     * @param classFile the class file
     * @return the class file with the calls
     */
    public static byte[] addCalls(byte[] classFile) {
        ClassReader reader = new ClassReader(classFile);
        // The calls leave the operand stack as it was, so the frames of the class stay valid.
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new JmcStaticUseVisitor(writer, false), 0);
        return writer.toByteArray();
    }

    /**
     * Creates the visitor.
     *
     * @param cv the visitor that receives the class with the calls
     */
    public JmcStaticUseVisitor(ClassVisitor cv) {
        this(cv, true);
    }

    private JmcStaticUseVisitor(ClassVisitor cv, boolean marksInterfaces) {
        super(Opcodes.ASM9, cv);
        this.marksInterfaces = marksInterfaces;
    }

    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
        className = name;
        isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
        hasClassConstants = (version & 0xFFFF) >= FIRST_VERSION_WITH_CLASS_CONSTANTS;
        writesFrames = !marksInterfaces && (version & 0xFFFF) >= Opcodes.V1_6;
        super.visit(version, access, name, signature, superName, interfaces);
    }

    /**
     * Whether a use of a class gets a call: not a class of the Java platform, not an array, and
     * not a class of JMC other than the programs of its tests.
     */
    static boolean isHooked(String owner) {
        if (owner.startsWith("[")
                || owner.startsWith("java/")
                || owner.startsWith("javax/")
                || owner.startsWith("jdk/")
                || owner.startsWith("sun/")
                || owner.startsWith("com/sun/")) {
            return false;
        }
        if (owner.startsWith("org/mpi_sws/jmc/")) {
            return owner.startsWith("org/mpi_sws/jmc/test/")
                    || owner.startsWith("org/mpi_sws/jmc/programs/");
        }
        return true;
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
        if (mv == null) {
            return mv;
        }
        boolean isStatic = (access & Opcodes.ACC_STATIC) != 0;
        boolean isConstructor = name.equals("<init>");
        boolean isInitializer = name.equals("<clinit>");
        hasInitializer |= isInitializer;
        // A class that gets only the calls has no generated method.
        boolean generated =
                marksInterfaces
                        && (name.startsWith(GENERATED_PREFIX)
                                || name.endsWith(UNSYNCHRONIZED_SUFFIX));
        boolean atEntry =
                !isInterface && !isInitializer && !generated && (isStatic || isConstructor);
        // The class is initialized, or being initialized by this task, wherever these run. The
        // methods of an interface have no call at entry, so its fields keep theirs, except in
        // the initializer that assigns them.
        boolean ownFieldsCovered = isInitializer || (!isInterface && (isStatic || isConstructor));
        // An initializer that stays with the JVM runs once, not in every execution; the runtime
        // is told while it runs.
        boolean runsOnce = isInitializer && (isInterface || !marksInterfaces);
        return new MethodVisitor(Opcodes.ASM9, mv) {
            private final Label start = new Label();

            @Override
            public void visitCode() {
                super.visitCode();
                if (atEntry) {
                    ensure(this.mv, className);
                }
                if (runsOnce) {
                    pushClass(this.mv, className);
                    runOnce(this.mv, "enterRunOnce", "(Ljava/lang/Class;)V");
                    this.mv.visitLabel(start);
                }
            }

            @Override
            public void visitInsn(int opcode) {
                if (runsOnce && opcode == Opcodes.RETURN) {
                    runOnce(this.mv, "exitRunOnce", "()V");
                }
                super.visitInsn(opcode);
            }

            @Override
            public void visitMaxs(int maxStack, int maxLocals) {
                if (runsOnce) {
                    Label handler = new Label();
                    this.mv.visitLabel(handler);
                    // After the handlers of the method, which keep their precedence.
                    this.mv.visitTryCatchBlock(start, handler, handler, null);
                    if (writesFrames) {
                        this.mv.visitFrame(
                                Opcodes.F_FULL,
                                0,
                                new Object[0],
                                1,
                                new Object[] {"java/lang/Throwable"});
                    }
                    runOnce(this.mv, "exitRunOnce", "()V");
                    this.mv.visitInsn(Opcodes.ATHROW);
                }
                super.visitMaxs(maxStack, maxLocals);
            }

            @Override
            public void visitTypeInsn(int opcode, String type) {
                if (opcode == Opcodes.NEW && isHooked(type)) {
                    ensure(this.mv, type);
                }
                super.visitTypeInsn(opcode, type);
            }

            @Override
            public void visitMethodInsn(
                    int opcode, String owner, String method, String desc, boolean isInterface) {
                if (owner.equals("java/lang/Class") && method.equals("forName")) {
                    if (desc.equals("(Ljava/lang/String;)Ljava/lang/Class;")) {
                        // The lookup depends on the class that calls it, so the call stays.
                        super.visitMethodInsn(opcode, owner, method, desc, isInterface);
                        this.mv.visitInsn(Opcodes.DUP);
                        this.mv.visitMethodInsn(
                                Opcodes.INVOKESTATIC,
                                RUNTIME,
                                "ensure",
                                "(Ljava/lang/Class;)V",
                                false);
                        return;
                    }
                    if (desc.equals(FOR_NAME_WITH_LOADER)) {
                        super.visitMethodInsn(
                                Opcodes.INVOKESTATIC, RUNTIME, "forName", desc, false);
                        return;
                    }
                }
                if (owner.equals("java/lang/reflect/Field")
                        && desc.startsWith("(Ljava/lang/Object;")) {
                    Type[] arguments = Type.getArgumentTypes(desc);
                    if (method.startsWith("get") && arguments.length == 1) {
                        // field, object -> field, object, field
                        this.mv.visitInsn(Opcodes.DUP2);
                        this.mv.visitInsn(Opcodes.POP);
                        ensureOfField(this.mv);
                        super.visitMethodInsn(opcode, owner, method, desc, isInterface);
                        return;
                    }
                    if (method.startsWith("set") && arguments.length == 2) {
                        // field, object, value -> field, object, value, field
                        boolean wide = arguments[1].getSize() == 2;
                        this.mv.visitInsn(wide ? Opcodes.DUP2_X2 : Opcodes.DUP_X2);
                        this.mv.visitInsn(wide ? Opcodes.POP2 : Opcodes.POP);
                        this.mv.visitInsn(wide ? Opcodes.DUP2_X2 : Opcodes.DUP2_X1);
                        this.mv.visitInsn(Opcodes.POP);
                        this.mv.visitMethodInsn(
                                Opcodes.INVOKESTATIC,
                                RUNTIME,
                                "ensureDeclaringForWrite",
                                "(Ljava/lang/reflect/Field;)V",
                                false);
                    }
                }
                super.visitMethodInsn(opcode, owner, method, desc, isInterface);
            }

            @Override
            public void visitFieldInsn(int opcode, String owner, String field, String desc) {
                boolean isStaticAccess =
                        opcode == Opcodes.GETSTATIC || opcode == Opcodes.PUTSTATIC;
                if (isStaticAccess
                        && isHooked(owner)
                        && !(ownFieldsCovered
                                && owner.equals(className)
                                && ownStaticFields.contains(field))) {
                    pushClass(this.mv, owner);
                    this.mv.visitLdcInsn(field);
                    this.mv.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            RUNTIME,
                            "ensureField",
                            "(Ljava/lang/Class;Ljava/lang/String;)V",
                            false);
                }
                super.visitFieldInsn(opcode, owner, field, desc);
                // The class gets no events, which tell the runtime of the access in other classes.
                if (isStaticAccess
                        && !marksInterfaces
                        && isHooked(owner)
                        && !(owner.equals(className) && ownStaticFields.contains(field))) {
                    boolean object = opcode == Opcodes.GETSTATIC && desc.length() > 1;
                    if (object) {
                        this.mv.visitInsn(Opcodes.DUP);
                    }
                    this.mv.visitLdcInsn(owner);
                    this.mv.visitLdcInsn(field);
                    this.mv.visitMethodInsn(
                            Opcodes.INVOKESTATIC,
                            "org/mpi_sws/jmc/runtime/OutsideStatics",
                            opcode == Opcodes.PUTSTATIC
                                    ? "written"
                                    : object ? "read" : "readPrimitive",
                            object
                                    ? "(Ljava/lang/Object;Ljava/lang/String;Ljava/lang/String;)V"
                                    : "(Ljava/lang/String;Ljava/lang/String;)V",
                            false);
                }
            }
        };
    }

    @Override
    public FieldVisitor visitField(
            int access, String name, String descriptor, String signature, Object value) {
        if ((access & Opcodes.ACC_STATIC) != 0) {
            ownStaticFields.add(name);
        }
        return super.visitField(access, name, descriptor, signature, value);
    }

    @Override
    public void visitEnd() {
        if (marksInterfaces && isInterface && hasInitializer) {
            int access =
                    Opcodes.ACC_PUBLIC
                            | Opcodes.ACC_STATIC
                            | Opcodes.ACC_FINAL
                            | Opcodes.ACC_SYNTHETIC;
            FieldVisitor mark =
                    super.visitField(access, JmcClassMetadata.INTERFACE_MARK, "Z", null, 1);
            if (mark != null) {
                mark.visitEnd();
            }
        }
        super.visitEnd();
    }

    /**
     * Loads a class on the operand stack. A class file older than Java 5 cannot load a class as
     * a constant; there the class is looked up by its name, with the loader of the class that
     * contains the call, as the constant would be.
     */
    private void pushClass(MethodVisitor mv, String type) {
        if (hasClassConstants) {
            mv.visitLdcInsn(Type.getObjectType(type));
        } else {
            mv.visitLdcInsn(type.replace('/', '.'));
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    "java/lang/Class",
                    "forName",
                    "(Ljava/lang/String;)Ljava/lang/Class;",
                    false);
        }
    }

    private static void runOnce(MethodVisitor mv, String name, String descriptor) {
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, RUNTIME, name, descriptor, false);
    }

    private static void ensureOfField(MethodVisitor mv) {
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                RUNTIME,
                "ensureDeclaring",
                "(Ljava/lang/reflect/Field;)V",
                false);
    }

    private void ensure(MethodVisitor mv, String type) {
        pushClass(mv, type);
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC, RUNTIME, "ensure", "(Ljava/lang/Class;)V", false);
    }
}
