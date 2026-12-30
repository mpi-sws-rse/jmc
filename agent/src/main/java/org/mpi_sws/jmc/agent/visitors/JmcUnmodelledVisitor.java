package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.invoke.LambdaMetafactory;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Puts a refusal before every call that JMC does not model, so that a check ends with "not
 * supported" and the name when the program reaches the call.
 *
 * <p>It comes after the visitors that replace classes and sees what they have left:
 *
 * <ul>
 *   <li>a call to a class of {@code java.util.concurrent}, or to a method that a replacement does
 *       not have (see {@link ModelledClasses});
 *   <li>a call to an interface of {@code java.util.concurrent}. It is refused if it runs code of the
 *       JDK; the program can implement the interface itself;
 *   <li>{@code remove} and {@code poll} of a {@code java.lang.ref.ReferenceQueue}, and {@code register} of
 *       a {@code java.lang.ref.Cleaner};
 *   <li>{@code clear} and {@code enqueue} of a {@code java.lang.ref.Reference}, or of one of Scala's
 *       library;
 *   <li>{@code schedule} and {@code scheduleAtFixedRate} of a {@code java.util.Timer};
 *   <li>{@code parallel} of a stream, {@code parallelStream} of a collection, a {@code StreamSupport} method
 *       asked for a parallel stream, and the parallel methods of {@code java.util.Arrays} that call functions
 *       of the program;
 *   <li>{@code wait} with a time limit, and {@code tryLock} with a time limit;
 *   <li>{@code wait} and {@code notify} that have not been replaced;
 *   <li>a read or a write of a field or an array element by {@code VarHandle}, {@code Unsafe}, {@code
 *       java.lang.reflect.Array} or {@code MethodHandle} (see {@link FieldAccessCalls}). For a {@code
 *       MethodHandle} the runtime asks whether it is a direct one to a method, which is not refused;
 *   <li>a call that gives random numbers of Java without a seed (see {@link RandomNumberCalls}), under a
 *       strategy that repeats executions; {@code UUID.randomUUID()} is only noted there;
 *   <li>{@code interrupt()} on a thread or a group of threads. Whether the object is one is
 *       asked when the program runs, right before the call in the calling method, since a class or
 *       an interface of the program can have a method of that name; the runtime then also says
 *       whether the call is made at all;
 *   <li>a class of a library that extends {@code Thread} or a class of {@code java.util.concurrent}
 *       with shared state: its creation, and every method of it except {@code getClass}. So does a
 *       class of the program that the agent leaves as it is, because of an annotation or a finalizer;
 *   <li>the methods that a class of the program inherits from a class of {@code java.util.concurrent}
 *       that JMC does not replace;
 *   <li>an access of a class that extends {@code Vector} or {@code Stack} to the protected fields that
 *       it inherits, such as {@code elementCount};
 *   <li>{@code Collections.synchronizedList} and its likes for a collection that JMC replaces, also
 *       if only one thread uses the result. Such a call, for any collection, also goes through an
 *       added method, and a serializable reference to it cannot be read back.
 * </ul>
 *
 * <p>A read or a write by {@code java.lang.reflect.Field} is not refused: it goes through an added method that
 * makes the call and reports the event of a field instruction.
 *
 * <p>An interface call, a call to a list, map, read-write lock or thread pool that a library may have
 * made, and a method reference to one of these calls, goes through a method that this visitor adds
 * to the class: it refuses, or makes the call. So a method reference is refused when it is used, not
 * when it is created. A serializable one has to keep the method that it names, so it is refused when
 * it is created; one to a method of an interface, or of a list, map, read-write lock or thread pool that a
 * library may have made, is treated as the others, and cannot be read back. A serializable one to
 * {@code interrupt()} is left as it is, also one to a method of an interface of the program. A class
 * that extends a replacement, except those of the thread pools, also gets a refusing method for each
 * method of the JDK's class that the replacement does not model. So does a class that extends a
 * reference, a {@code ReferenceQueue} or a {@code Timer}, for the methods named above.
 *
 * <p>Not seen:
 *
 * <ul>
 *   <li>the other calls by reflection or method handles, and a handle that a library invokes;
 *   <li>a serializable method reference that is refused when it is created, if that is outside a
 *       check and it is used in one; and a serializable method reference to {@code interrupt()};
 *   <li>an object of {@code java.util.concurrent} that a library creates and the program uses through
 *       another interface, such as {@code java.util.Map}; also one of a library's class that extends
 *       {@code Thread} or such a class, used through an interface such as {@code Runnable};
 *   <li>a class of a library that implements an interface of {@code java.util.concurrent} without
 *       extending a class that JMC replaces, for the methods that it declares itself and that the
 *       program calls through that interface;
 *   <li>a call through an interface of the program or of a library that extends one of {@code
 *       java.util.concurrent};
 *   <li>a call of the program, or of a replacement, that the JDK makes while it holds a monitor, such
 *       as a function given to {@code Hashtable.computeIfAbsent}: if another thread needs the
 *       monitor, the check can hang. This includes a synchronized wrapper that was made outside the
 *       check, and one around a collection of the JDK that holds or calls a replacement;
 *   <li>the methods named above of a reference or a {@code ReferenceQueue} whose class extends one of
 *       a library that is not instrumented; that the garbage collector clears a reference; a task
 *       that a {@code Timer} got before the check;
 *   <li>a method reference to a method of {@code StreamSupport}; a parallel stream that a library
 *       makes;
 *   <li>classes that the agent leaves as they are, such as enums.
 * </ul>
 */
public class JmcUnmodelledVisitor extends ClassVisitor {

    private static final String REFUSAL = "org/mpi_sws/jmc/runtime/JmcRefusal";

    private static final String RUNTIME = "org/mpi_sws/jmc/runtime/JmcRuntime";

    private static final String RANDOM_NUMBERS = "org/mpi_sws/jmc/runtime/JmcRandomNumbers";

    /** The start of the names of added methods; a program must not use it. */
    private static final String ADDED = "jmc$call$";

    static final String FIELD_ACCESS = "org/mpi_sws/jmc/runtime/JmcFieldAccess";

    private static final String LAMBDAS = "java/lang/invoke/LambdaMetafactory";

    /** A call that goes through an added method; {@code first} is the type of its first parameter. */
    private record Call(
            int opcode, String owner, String name, String descriptor, boolean itf, String first) {}

    /** The added methods by the call they make. */
    private final Map<Call, String> added = new LinkedHashMap<>();

    private final Set<String> declared = new HashSet<>();
    private final ClassHierarchy hierarchy;
    private String className;
    private String superName;
    private boolean isInterface;

    /** Whether reads and writes of fields are events. */
    private final boolean fields;

    /**
     * Creates the visitor.
     *
     * @param cv the next visitor
     * @param hierarchy the superclasses of the classes that the transformed class refers to
     * @param fields whether reads and writes of fields are events
     */
    JmcUnmodelledVisitor(ClassVisitor cv, ClassHierarchy hierarchy, boolean fields) {
        super(Opcodes.ASM9, cv);
        this.hierarchy = hierarchy;
        this.fields = fields;
    }

    @Override
    public void visit(
            int version,
            int access,
            String name,
            String signature,
            String superName,
            String[] interfaces) {
        this.className = name;
        this.superName = superName;
        this.isInterface = (access & Opcodes.ACC_INTERFACE) != 0;
        super.visit(version, access, name, signature, superName, interfaces);
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        declared.add(name + descriptor);
        MethodVisitor next = super.visitMethod(access, name, descriptor, signature, exceptions);
        // Added to classes by JmcNativeMethodVisitor; the checker calls them, not the program.
        boolean ofTheChecker =
                !isInterface
                        && (name.equals("jmcHashCode") && descriptor.equals("()I")
                                || name.equals("jmcEquals")
                                        && descriptor.equals("(Ljava/lang/Object;)Z"));
        return ofTheChecker ? next : new UnmodelledMethodVisitor(next);
    }

    @Override
    public void visitEnd() {
        added.forEach(this::addMethod);
        for (ModelledClasses.Method method : ModelledClasses.unmodelledMethods(superName)) {
            if (!declared.contains(method.name() + method.descriptor())) {
                overrideRefusing(method);
            }
        }
        super.visitEnd();
    }

    /** The name of the added method that makes a call. */
    private String methodFor(Call call) {
        return added.computeIfAbsent(call, c -> ADDED + added.size());
    }

    /** The added method has the parameters that the call has on the stack. */
    private static String descriptorOf(Call call) {
        if (call.opcode == Opcodes.INVOKESTATIC) {
            return call.descriptor;
        }
        if (call.opcode == Opcodes.NEW) {
            return call.descriptor.replace(")V", ")L" + call.owner + ";");
        }
        return "(" + call.first + call.descriptor.substring(1);
    }

    private void addMethod(Call call, String name) {
        String descriptor = descriptorOf(call);
        MethodVisitor mv =
                super.visitMethod(
                        Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                        name,
                        descriptor,
                        null,
                        null);
        mv.visitCode();
        if (dependsOnObject(call.opcode, call.owner, call.name, call.descriptor)) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            if (call.opcode == Opcodes.INVOKESTATIC) {
                mv.visitLdcInsn(display(call.owner, call.name, call.descriptor));
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        REFUSAL,
                        "refuseReplacement",
                        "(Ljava/lang/Object;Ljava/lang/String;)V",
                        false);
            } else {
                mv.visitInsn(
                        ModelledClasses.isModelled(call.owner, call.name, call.descriptor, false)
                                ? Opcodes.ICONST_1
                                : Opcodes.ICONST_0);
                mv.visitLdcInsn(call.name);
                mv.visitLdcInsn(call.descriptor);
                mv.visitLdcInsn(display(call.owner, call.name, call.descriptor));
                mv.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        REFUSAL,
                        "refuseUnlessOfProgram",
                        "(Ljava/lang/Object;ZLjava/lang/String;Ljava/lang/String;Ljava/lang/String;)V",
                        false);
            }
        } else if (FieldAccessCalls.invokesHandle(call.owner, call.name)) {
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitLdcInsn(display(call.owner, call.name, call.descriptor));
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    FIELD_ACCESS,
                    "beforeInvoke",
                    "(Ljava/lang/invoke/MethodHandle;Ljava/lang/String;)V",
                    false);
        } else if (reportsField(call.owner, call.name)) {
            addFieldAccess(mv, call, descriptor);
            return;
        } else if (isInterrupt(call.opcode, call.owner, call.name, call.descriptor)) {
            Label make = new Label();
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            interruptByProgram(mv);
            mv.visitJumpInsn(Opcodes.IFNE, make);
            mv.visitInsn(Opcodes.RETURN);
            mv.visitLabel(make);
        } else {
            before(mv, call.owner, call.name, call.descriptor);
        }
        if (call.opcode == Opcodes.NEW) {
            mv.visitTypeInsn(Opcodes.NEW, call.owner);
            mv.visitInsn(Opcodes.DUP);
        }
        loadArguments(mv, descriptor, 0);
        mv.visitMethodInsn(
                call.opcode == Opcodes.NEW ? Opcodes.INVOKESPECIAL : call.opcode,
                call.owner,
                call.name,
                call.descriptor,
                call.itf);
        end(mv, descriptor);
    }

    private boolean reportsField(String owner, String name) {
        return fields
                && (FieldAccessCalls.readsField(owner, name) || FieldAccessCalls.writesField(owner, name));
    }

    /** Whether a call goes through an added method because of what it does with a field. */
    private boolean goesThroughMethod(String owner, String name) {
        return FieldAccessCalls.invokesHandle(owner, name) || reportsField(owner, name);
    }

    /**
     * Makes the call first: if it throws, no field was read or written, and there is no event. A write to a
     * field of an object is then taken back, reported and made again. No other task runs in between; a thread that JMC does not
     * schedule can see it.
     */
    private void addFieldAccess(MethodVisitor mv, Call call, String descriptor) {
        if (FieldAccessCalls.readsField(call.owner, call.name)) {
            Type value = Type.getReturnType(call.descriptor);
            makeCall(mv, call, descriptor);
            VisitorHelper.addObjectConverter(mv, value);
            mv.visitVarInsn(Opcodes.ALOAD, 0);
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            report(mv, "afterRead", "(Ljava/lang/Object;Ljava/lang/reflect/Field;Ljava/lang/Object;)Ljava/lang/Object;");
            VisitorHelper.addObjectUnconverter(mv, value);
            end(mv, descriptor);
            return;
        }
        Type value = Type.getArgumentTypes(call.descriptor)[1];
        int old = 2 + value.getSize();
        Label after = new Label();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        report(mv, "reportsBefore", "(Ljava/lang/reflect/Field;)Z");
        mv.visitJumpInsn(Opcodes.IFEQ, after);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        ofField(mv, "get", "(Ljava/lang/Object;)Ljava/lang/Object;");
        mv.visitVarInsn(Opcodes.ASTORE, old);
        makeCall(mv, call, descriptor);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(Opcodes.ALOAD, old);
        ofField(mv, "set", "(Ljava/lang/Object;Ljava/lang/Object;)V");
        reportWrite(mv, "beforeWrite", value);
        makeCall(mv, call, descriptor);
        VisitorHelper.insertYield(mv);
        mv.visitInsn(Opcodes.RETURN);
        mv.visitLabel(after);
        makeCall(mv, call, descriptor);
        reportWrite(mv, "afterWrite", value);
        end(mv, descriptor);
    }

    private static void makeCall(MethodVisitor mv, Call call, String descriptor) {
        loadArguments(mv, descriptor, 0);
        mv.visitMethodInsn(call.opcode, call.owner, call.name, call.descriptor, call.itf);
    }

    private static void ofField(MethodVisitor mv, String name, String descriptor) {
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, FieldAccessCalls.FIELD, name, descriptor, false);
    }

    private static void reportWrite(MethodVisitor mv, String name, Type value) {
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitVarInsn(value.getOpcode(Opcodes.ILOAD), 2);
        VisitorHelper.addObjectConverter(mv, value);
        report(mv, name, "(Ljava/lang/reflect/Field;Ljava/lang/Object;Ljava/lang/Object;)V");
    }

    private static void report(MethodVisitor mv, String name, String descriptor) {
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, FIELD_ACCESS, name, descriptor, false);
    }

    /** Overrides an inherited method; without a check it does what it did before. */
    private void overrideRefusing(ModelledClasses.Method method) {
        MethodVisitor mv =
                super.visitMethod(
                        Opcodes.ACC_PUBLIC | Opcodes.ACC_SYNTHETIC,
                        method.name(),
                        method.descriptor(),
                        null,
                        null);
        mv.visitCode();
        refuse(mv, display(superName, method.name(), method.descriptor()));
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        loadArguments(mv, method.descriptor(), 1);
        mv.visitMethodInsn(
                Opcodes.INVOKESPECIAL, superName, method.name(), method.descriptor(), false);
        end(mv, method.descriptor());
    }

    /** Loads the arguments of a method, of which the first is in the local variable {@code first}. */
    static void loadArguments(MethodVisitor mv, String descriptor, int first) {
        int local = first;
        for (Type type : Type.getArgumentTypes(descriptor)) {
            mv.visitVarInsn(type.getOpcode(Opcodes.ILOAD), local);
            local += type.getSize();
        }
    }

    /** Returns the result on the stack and ends the method. */
    static void end(MethodVisitor mv, String descriptor) {
        mv.visitInsn(Type.getReturnType(descriptor).getOpcode(Opcodes.IRETURN));
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /** Refuses the call, or lets the runtime decide or note it. */
    private static void before(MethodVisitor mv, String owner, String name, String descriptor) {
        if (isMonitorMethod(name, descriptor)) {
            refuse(mv, display(owner, name, descriptor));
        } else if (RandomNumberCalls.isRandomId(owner, name)) {
            mv.visitMethodInsn(Opcodes.INVOKESTATIC, RANDOM_NUMBERS, "beforeRandomId", "()V", false);
        } else if (RandomNumberCalls.isUnseeded(owner, name, descriptor)) {
            mv.visitLdcInsn(display(owner, name, descriptor));
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC, RANDOM_NUMBERS, "beforeUnseeded", "(Ljava/lang/String;)V", false);
        } else {
            refuse(mv, display(owner, name, descriptor));
        }
    }

    /** Adds the call that refuses {@code name} if a check is running. */
    static void refuse(MethodVisitor mv, String name) {
        mv.visitLdcInsn(name);
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC, REFUSAL, "refuse", "(Ljava/lang/String;)V", false);
    }

    /**
     * Passes the object on the stack to the runtime, which refuses if it is a thread in a check,
     * and leaves on the stack whether the call is to be made.
     */
    private static void interruptByProgram(MethodVisitor mv) {
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                RUNTIME,
                "interruptByProgram",
                "(Ljava/lang/Object;)Z",
                false);
    }

    /**
     * A call of a method {@code interrupt()} on an object, which {@code Thread} has; a class
     * can inherit it, and get it through an interface of the program that declares it.
     */
    private static boolean isInterrupt(int opcode, String owner, String name, String descriptor) {
        return (opcode == Opcodes.INVOKEVIRTUAL
                        || opcode == Opcodes.INVOKESPECIAL
                        || opcode == Opcodes.INVOKEINTERFACE
                                && !ModelledClasses.dependsOnObject(owner))
                && name.equals("interrupt")
                && descriptor.equals("()V");
    }

    /** For example {@code java.util.concurrent.Semaphore.acquire(int)}. */
    private static String display(String owner, String name, String descriptor) {
        if (FieldAccessCalls.takesAnything(owner, name)) {
            return owner.replace('/', '.') + "." + name;
        }
        String parameters =
                Arrays.stream(Type.getArgumentTypes(descriptor))
                        .map(Type::getClassName)
                        .map(type -> type.substring(type.lastIndexOf('.') + 1))
                        .collect(Collectors.joining(", ", "(", ")"));
        boolean object = isMonitorMethod(name, descriptor);
        String type = object ? "java.lang.Object" : ModelledClasses.jdkName(owner);
        return name.equals("<init>") ? "new " + type + parameters : type + "." + name + parameters;
    }

    /** These methods of Object are final, so whatever class the call names, it is these. */
    private static boolean isMonitorMethod(String name, String descriptor) {
        return switch (name + descriptor) {
            case "wait()V", "wait(J)V", "wait(JI)V", "notify()V", "notifyAll()V" -> true;
            default -> false;
        };
    }

    /** Whether the object of a call, or its argument, decides if the call is refused. */
    private static boolean dependsOnObject(
            int opcode, String owner, String name, String descriptor) {
        return opcode == Opcodes.INVOKEINTERFACE && ModelledClasses.dependsOnObject(owner)
                || opcode == Opcodes.INVOKEVIRTUAL
                        && ModelledClasses.canBeOfTheJdk(owner)
                        // always refused: they work on the monitor of the JVM
                        && !isMonitorMethod(name, descriptor)
                || opcode == Opcodes.INVOKESTATIC
                        && owner.equals("java/util/Collections")
                        && name.startsWith("synchronized");
    }

    private boolean isRefused(
            int opcode, String owner, String name, String descriptor, boolean special) {
        return opcode != Opcodes.INVOKESTATIC && isMonitorMethod(name, descriptor)
                || FieldAccessCalls.isRefused(owner, name)
                || RandomNumberCalls.isUnseeded(owner, name, descriptor)
                || RandomNumberCalls.isRandomId(owner, name)
                || !ModelledClasses.isModelled(owner, name, descriptor, special)
                || opcode != Opcodes.INVOKESTATIC
                        && !(name.equals("getClass") && descriptor.equals("()Ljava/lang/Class;"))
                        && !isInterrupt(opcode, owner, name, descriptor)
                        && hierarchy.isUncontrolled(owner, name, descriptor);
    }

    private final class UnmodelledMethodVisitor extends MethodVisitor {

        UnmodelledMethodVisitor(MethodVisitor mv) {
            super(Opcodes.ASM9, mv);
        }

        @Override
        public void visitMethodInsn(
                int opcode, String owner, String name, String descriptor, boolean itf) {
            if (owner.equals(FieldAccessCalls.METHOD_HANDLE) && name.equals("invokeWithArguments")) {
                // in place, so that the visitor of arrays sees an array that is made for the call
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        FIELD_ACCESS,
                        name,
                        "(L" + owner + ";" + descriptor.substring(1),
                        false);
                return;
            }
            if (dependsOnObject(opcode, owner, name, descriptor) || goesThroughMethod(owner, name)) {
                Call call = new Call(opcode, owner, name, descriptor, itf, "L" + owner + ";");
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        className,
                        methodFor(call),
                        descriptorOf(call),
                        isInterface);
                return;
            }
            if (owner.equals("org/mpi_sws/jmc/api/JmcObject")
                    && name.equals("objectWait")
                    && descriptor.equals("(Ljava/lang/Object;J)V")) {
                super.visitInsn(Opcodes.DUP2);
                super.visitLdcInsn("java.lang.Object.wait(long)");
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        REFUSAL,
                        "refuseIfTimed",
                        "(JLjava/lang/String;)V",
                        false);
            } else if (owner.equals("java/util/stream/StreamSupport") && descriptor.contains("Z)")) {
                // the last argument is whether the stream is parallel
                super.visitInsn(Opcodes.DUP);
                super.visitLdcInsn(display(owner, name, descriptor) + " for a parallel stream");
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC, REFUSAL, "refuseIf", "(ZLjava/lang/String;)V", false);
            } else if (isRefused(
                    opcode, owner, name, descriptor, opcode == Opcodes.INVOKESPECIAL)) {
                before(mv, owner, name, descriptor);
            } else if (isInterrupt(opcode, owner, name, descriptor)) {
                Label make = new Label();
                Label done = new Label();
                super.visitInsn(Opcodes.DUP);
                interruptByProgram(mv);
                super.visitJumpInsn(Opcodes.IFNE, make);
                super.visitInsn(Opcodes.POP);
                super.visitJumpInsn(Opcodes.GOTO, done);
                super.visitLabel(make);
                super.visitMethodInsn(opcode, owner, name, descriptor, itf);
                super.visitLabel(done);
                return;
            }
            super.visitMethodInsn(opcode, owner, name, descriptor, itf);
        }

        /**
         * A replaced vector does not use its protected fields, so an access fails outside a check too. The
         * JDK's own, which a library extends, uses them, but no event shows it.
         */
        @Override
        public void visitFieldInsn(int opcode, String owner, String name, String descriptor) {
            String vector =
                    opcode == Opcodes.GETFIELD || opcode == Opcodes.PUTFIELD
                            ? hierarchy.vectorOfField(owner, name)
                            : null;
            if (vector != null) {
                super.visitLdcInsn("java.util.Vector." + name);
                super.visitMethodInsn(
                        Opcodes.INVOKESTATIC,
                        REFUSAL,
                        vector.startsWith("java/") ? "refuse" : "refuseAlways",
                        "(Ljava/lang/String;)V",
                        false);
            }
            super.visitFieldInsn(opcode, owner, name, descriptor);
        }

        @Override
        public void visitInvokeDynamicInsn(
                String name, String descriptor, Handle bootstrap, Object... arguments) {
            Object[] checked = arguments.clone();
            // the second argument is the method that the object calls
            if (bootstrap.getOwner().equals(LAMBDAS) && checked[1] instanceof Handle handle) {
                boolean serializable =
                        bootstrap.getName().equals("altMetafactory")
                                && ((Integer) checked[3] & LambdaMetafactory.FLAG_SERIALIZABLE) != 0;
                checked[1] = checked(handle, descriptor, serializable);
            }
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, checked);
        }

        /** The handle itself, or one of an added method if the call has to be checked. */
        private Handle checked(Handle handle, String factory, boolean serializable) {
            int opcode =
                    switch (handle.getTag()) {
                        case Opcodes.H_INVOKEVIRTUAL -> Opcodes.INVOKEVIRTUAL;
                        case Opcodes.H_INVOKESTATIC -> Opcodes.INVOKESTATIC;
                        case Opcodes.H_INVOKEINTERFACE -> Opcodes.INVOKEINTERFACE;
                        case Opcodes.H_NEWINVOKESPECIAL -> Opcodes.NEW;
                        // a field, or a private method of the program
                        default -> Opcodes.NOP;
                    };
            String owner = handle.getOwner();
            boolean interrupt = isInterrupt(opcode, owner, handle.getName(), handle.getDesc());
            if (opcode == Opcodes.NOP
                    || !interrupt
                            && !dependsOnObject(opcode, owner, handle.getName(), handle.getDesc())
                            && !goesThroughMethod(owner, handle.getName())
                            && (opcode == Opcodes.INVOKEINTERFACE
                                    ? ModelledClasses.isModelled(
                                            owner, handle.getName(), handle.getDesc(), false)
                                    : !isRefused(
                                            opcode,
                                            owner,
                                            handle.getName(),
                                            handle.getDesc(),
                                            opcode == Opcodes.NEW))) {
                return handle;
            }
            // If it depends on the object, the call goes through an added method.
            if (serializable
                    && (interrupt
                            || opcode != Opcodes.INVOKEINTERFACE
                                    && !dependsOnObject(
                                            opcode, owner, handle.getName(), handle.getDesc()))) {
                if (goesThroughMethod(owner, handle.getName())
                        || isRefused(
                                opcode,
                                owner,
                                handle.getName(),
                                handle.getDesc(),
                                opcode == Opcodes.NEW)) {
                    before(mv, owner, handle.getName(), handle.getDesc());
                }
                return handle;
            }
            // For a static method, the type of a captured object has to be the one of the parameter.
            Type[] captured = Type.getArgumentTypes(factory);
            boolean onObject = opcode == Opcodes.INVOKEVIRTUAL || opcode == Opcodes.INVOKEINTERFACE;
            String first =
                    onObject && captured.length > 0
                            ? captured[0].getDescriptor()
                            : Type.getObjectType(owner).getDescriptor();
            Call call =
                    new Call(
                            opcode,
                            owner,
                            handle.getName(),
                            handle.getDesc(),
                            handle.isInterface(),
                            first);
            return new Handle(
                    Opcodes.H_INVOKESTATIC,
                    className,
                    methodFor(call),
                    descriptorOf(call),
                    isInterface);
        }
    }
}
