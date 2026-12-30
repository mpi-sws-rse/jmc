package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IincInsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TryCatchBlockNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Connects the methods of an instrumented class with those of the JDK and of libraries outside the
 * agent's scope, which keep their types.
 *
 * <p>The visitors that replace classes of the JDK replace them in the descriptor of every call and of
 * every method. If a library declares the method, for example {@code Thread
 * ThreadFactory.newThread(Runnable)}, two things are needed:
 *
 * <ul>
 *   <li>A call, or a reference to the method, has to name the types of the library. A result is cast to
 *       JMC's class behind the call.
 *   <li>A method of the program that implements the library's one is no longer its implementation.
 *       The class gets a second method with the library's types that calls the first.
 * </ul>
 *
 * <p>An object of a replaced class that JMC did not make, such as a thread that the library started,
 * cannot be used in the program. The check ends with a refusal where the program receives it: as the
 * result of such a call, as an argument of such a method or of a lambda, and at a cast or an {@code
 * instanceof}. A {@code ClassCastException} would only end the thread, and the check could pass. For a
 * lambda this needs a method in between, so a serialized lambda of this kind cannot be read again.
 *
 * <p>The same holds for an array of a replaced class that a library made, and for a store of such an
 * object in an array that the program made: the JVM's {@code ArrayStoreException} becomes a refusal at a
 * store of the program and at a call of a library's method that takes an array, or a function that
 * makes one. Not covered are an array that the library keeps and fills later, a method reference such as
 * {@code list::toArray}, and a class with a method that becomes too large by it; {@link JmcVisitor}
 * leaves these stores as they are then.
 *
 * <p>A {@code ForkJoinWorkerThread} is a {@code Thread} that is never a {@code JmcThread}. The JVM would
 * reject a class that uses one as a thread, also if the use is never reached, with a {@code
 * VerifyError}. A method that names such a class therefore gets the same check at every use of a
 * thread. The constructor of a worker thread of the program is refused before that (see {@link
 * JmcUnmodelledVisitor}). Not covered are other classes of libraries that extend {@code Thread}, and
 * arrays of worker threads that are used as arrays of threads.
 *
 * <p>The checks name classes as constants, which class files before Java 5 cannot do: such a class with a
 * cast of this kind does not load.
 *
 * <p>The first two are done only if JMC's class extends the one that it replaces, as {@code JmcThread} does. No
 * object fits both types otherwise, as with {@code AtomicInteger} and {@code ReentrantLock}: such a call
 * ends with a {@code NoSuchMethodError}, and such a method, if a library calls it, with an {@code
 * AbstractMethodError}. The same holds for a result that is an array. Fields of a library with a
 * replaced type, and a class that inherits the implementation from a class that does not implement
 * the library's interface, are not handled; the use ends with a linkage error.
 *
 * <p>As in {@link JmcLambdaVisitor}, {@link #before} notes what the visitors in between receive and
 * {@link #after} compares it with what they pass on.
 */
final class JmcLibraryMethodVisitor {

    private static final String STORE_EXCEPTION = "java/lang/ArrayStoreException";

    /** Whether the method can store objects in an array of its caller. */
    private static boolean canStore(Method method) {
        if (method.owner().equals("java/lang/System") && method.name().equals("arraycopy")) {
            return true;
        }
        for (Type type : Type.getArgumentTypes(method.descriptor())) {
            if (type.getDescriptor().equals("Ljava/util/function/IntFunction;")
                    || type.getSort() == Type.ARRAY
                            && type.getElementType().getSort() == Type.OBJECT) {
                return true;
            }
        }
        return false;
    }

    private static final String LAMBDAS = "java/lang/invoke/LambdaMetafactory";

    private static final String UNSUPPORTED =
            "org/mpi_sws/jmc/checker/exceptions/JmcUnsupportedFeatureException";

    private static final Type THREAD = Type.getObjectType("java/lang/Thread");

    private static final Type JMC_THREAD =
            Type.getObjectType("org/mpi_sws/jmc/api/util/concurrent/JmcThread");

    /** A method as an instruction or a class names it. */
    private record Method(String owner, String name, String descriptor) {}

    private final ClassHierarchy hierarchy;
    private final boolean refusesStores;

    private String className;
    private boolean isInterface;

    /** The method, call or arguments that the visitors in between are passing on, or null. */
    private String declared;

    private Method called;
    private Object[] arguments;
    private String named;

    /** A parameter that has to be of the class {@code replacement}, not of {@code replaced}. */
    private record Cast(Type replaced, Type replacement) {}

    /**
     * A method that checks the arguments of a lambda and calls the lambda's own method; {@code casts}
     * has null for a parameter that is passed on as it is.
     */
    private record Checked(Handle handle, String descriptor, List<Cast> casts, String source) {}

    private final Map<Checked, String> added = new LinkedHashMap<>();

    /**
     * Creates the pair for one transformation.
     *
     * @param hierarchy knows which classes the agent rewrites
     * @param refusesStores whether to add the code that refuses stores in arrays
     */
    JmcLibraryMethodVisitor(ClassHierarchy hierarchy, boolean refusesStores) {
        this.hierarchy = hierarchy;
        this.refusesStores = refusesStores;
    }

    /**
     * The visitor in front of those that replace.
     *
     * @param next the first of them
     * @return the visitor
     */
    ClassVisitor before(ClassVisitor next) {
        return new ClassVisitor(Opcodes.ASM9, next) {
            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                declared = descriptor;
                MethodVisitor mv =
                        super.visitMethod(access, name, descriptor, signature, exceptions);
                declared = null;
                return new MethodVisitor(Opcodes.ASM9, mv) {
                    @Override
                    public void visitMethodInsn(
                            int opcode, String owner, String method, String desc, boolean itf) {
                        called = new Method(owner, method, desc);
                        super.visitMethodInsn(opcode, owner, method, desc, itf);
                        called = null;
                    }

                    @Override
                    public void visitTypeInsn(int opcode, String type) {
                        named = type;
                        super.visitTypeInsn(opcode, type);
                        named = null;
                    }

                    @Override
                    public void visitInvokeDynamicInsn(
                            String method, String desc, Handle bootstrap, Object... args) {
                        arguments = args.clone();
                        super.visitInvokeDynamicInsn(method, desc, bootstrap, args);
                        arguments = null;
                    }
                };
            }
        };
    }

    /**
     * The visitor behind those that replace.
     *
     * @param next the visitor that receives the result
     * @return the visitor
     */
    ClassVisitor after(ClassVisitor next) {
        return new ClassVisitor(Opcodes.ASM9, next) {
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
                super.visit(version, access, name, signature, superName, interfaces);
            }

            @Override
            public MethodVisitor visitMethod(
                    int access, String name, String descriptor, String signature, String[] exceptions) {
                String library = declared;
                if (library != null
                        && !library.equals(descriptor)
                        && (access & (Opcodes.ACC_STATIC | Opcodes.ACC_PRIVATE)) == 0
                        && !name.equals("<init>")
                        && fits(library, descriptor)
                        && hierarchy.implementsLibrary(className, name, library)) {
                    implement(cv, access, name, library, descriptor, exceptions);
                }
                MethodVisitor mv =
                        super.visitMethod(access, name, descriptor, signature, exceptions);
                return new Calls(
                        new MethodNode(
                                Opcodes.ASM9, access, name, descriptor, signature, exceptions),
                        mv,
                        name);
            }

            @Override
            public void visitEnd() {
                added.forEach((checked, name) -> addChecked(cv, checked, name));
                super.visitEnd();
            }
        };
    }

    /** Adds the method with the library's types. */
    private void implement(
            ClassVisitor cv,
            int access,
            String name,
            String library,
            String descriptor,
            String[] exceptions) {
        int visibility = access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED);
        MethodVisitor mv =
                cv.visitMethod(
                        visibility | Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE,
                        name,
                        library,
                        null,
                        exceptions);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        Type[] from = Type.getArgumentTypes(library);
        Type[] to = Type.getArgumentTypes(descriptor);
        int local = 1;
        for (int i = 0; i < from.length; i++) {
            mv.visitVarInsn(from[i].getOpcode(Opcodes.ILOAD), local);
            if (!from[i].equals(to[i])) {
                cast(mv, from[i], to[i], className.replace('/', '.') + "." + name);
            }
            local += from[i].getSize();
        }
        mv.visitMethodInsn(
                isInterface ? Opcodes.INVOKEINTERFACE : Opcodes.INVOKEVIRTUAL,
                className,
                name,
                descriptor,
                isInterface);
        mv.visitInsn(Type.getReturnType(library).getOpcode(Opcodes.IRETURN));
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /** Casts the object on the stack to the replacement, and refuses one of the replaced class. */
    private static void cast(MethodVisitor mv, Type replaced, Type replacement, String source) {
        check(mv, replaced, replacement, source);
        mv.visitTypeInsn(Opcodes.CHECKCAST, replacement.getInternalName());
    }

    /** Leaves the object on the stack, as an Object. */
    private static void check(MethodVisitor mv, Type replaced, Type replacement, String source) {
        mv.visitLdcInsn(replacement);
        mv.visitLdcInsn(replaced);
        mv.visitLdcInsn(source);
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                "org/mpi_sws/jmc/runtime/JmcRefusal",
                "refuseUnlessReplacement",
                "(Ljava/lang/Object;Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/String;)"
                        + "Ljava/lang/Object;",
                false);
    }

    private void addChecked(ClassVisitor cv, Checked checked, String name) {
        MethodVisitor mv =
                cv.visitMethod(
                        Opcodes.ACC_PRIVATE | Opcodes.ACC_STATIC | Opcodes.ACC_SYNTHETIC,
                        name,
                        checked.descriptor(),
                        null,
                        null);
        mv.visitCode();
        Handle h = checked.handle();
        if (h.getTag() == Opcodes.H_NEWINVOKESPECIAL) {
            mv.visitTypeInsn(Opcodes.NEW, h.getOwner());
            mv.visitInsn(Opcodes.DUP);
        }
        Type[] parameters = Type.getArgumentTypes(checked.descriptor());
        int local = 0;
        for (int i = 0; i < parameters.length; i++) {
            mv.visitVarInsn(parameters[i].getOpcode(Opcodes.ILOAD), local);
            Cast cast = checked.casts().get(i);
            if (cast != null) {
                cast(mv, cast.replaced(), cast.replacement(), checked.source());
            }
            local += parameters[i].getSize();
        }
        int opcode =
                switch (h.getTag()) {
                    case Opcodes.H_INVOKESTATIC -> Opcodes.INVOKESTATIC;
                    case Opcodes.H_INVOKEVIRTUAL -> Opcodes.INVOKEVIRTUAL;
                    case Opcodes.H_INVOKEINTERFACE -> Opcodes.INVOKEINTERFACE;
                    default -> Opcodes.INVOKESPECIAL;
                };
        mv.visitMethodInsn(opcode, h.getOwner(), h.getName(), h.getDesc(), h.isInterface());
        mv.visitInsn(Type.getReturnType(checked.descriptor()).getOpcode(Opcodes.IRETURN));
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }

    /**
     * Lets a lambda take objects of a replaced class, if its interface's method does, and check them.
     *
     * @param result the arguments of the bootstrap method, changed here
     * @param factory the descriptor of the instruction; its parameters are what the lambda captures
     * @param source names the place
     */
    private void checkParameters(Object[] result, String factory, String source) {
        Type before = (Type) arguments[2];
        Type now = (Type) result[2];
        Type[] of = Type.getArgumentTypes(((Type) result[0]).getDescriptor());
        Type[] ofBefore = Type.getArgumentTypes(((Type) arguments[0]).getDescriptor());
        Type[] from = before.getArgumentTypes();
        Type[] to = now.getArgumentTypes();
        boolean[] checked = new boolean[to.length];
        boolean any = false;
        for (int i = 0; i < to.length; i++) {
            checked[i] =
                    !from[i].equals(to[i])
                            && of[i].equals(ofBefore[i]);
            any |= checked[i];
        }
        if (!any) {
            return;
        }
        Handle h = (Handle) result[1];
        boolean isNew = h.getTag() == Opcodes.H_NEWINVOKESPECIAL;
        List<Type> parameters = new ArrayList<>();
        if (!isNew && h.getTag() != Opcodes.H_INVOKESTATIC) {
            parameters.add(Type.getObjectType(h.getOwner()));
        }
        parameters.addAll(List.of(Type.getArgumentTypes(h.getDesc())));
        Type[] captured = Type.getArgumentTypes(factory);
        List<Cast> casts = new ArrayList<>();
        for (int i = 0; i < parameters.size(); i++) {
            int own = i - captured.length;
            boolean isChecked = own >= 0 && checked[own];
            casts.add(isChecked ? new Cast(from[own], to[own]) : null);
            if (own < 0) {
                parameters.set(i, captured[i]);
            } else if (isChecked) {
                // The JDK casts to the type given here, before the check: name the interface's own.
                parameters.set(i, of[own]);
            }
        }
        Type returned = isNew ? Type.getObjectType(h.getOwner()) : Type.getReturnType(h.getDesc());
        String descriptor =
                Type.getMethodDescriptor(returned, parameters.toArray(new Type[0]));
        String name =
                added.computeIfAbsent(
                        new Checked(h, descriptor, casts, source),
                        c -> "jmc$lambda$" + added.size());
        for (int i = 0; i < to.length; i++) {
            if (checked[i]) {
                to[i] = of[i];
            }
        }
        result[1] = new Handle(Opcodes.H_INVOKESTATIC, className, name, descriptor, isInterface);
        result[2] = Type.getMethodType(now.getReturnType(), to);
    }

    /** Whether objects of the types of {@code replaced} are also objects of those of the library. */
    private boolean fits(String library, String replaced) {
        Type[] from = Type.getArgumentTypes(library);
        Type[] to = Type.getArgumentTypes(replaced);
        for (int i = 0; i < from.length; i++) {
            if (!fits(from[i], to[i])) {
                return false;
            }
        }
        Type result = Type.getReturnType(library);
        return result.equals(Type.getReturnType(replaced))
                || result.getSort() == Type.OBJECT && fits(result, Type.getReturnType(replaced));
    }

    private boolean fits(Type library, Type replaced) {
        if (library.equals(replaced)) {
            return true;
        }
        if (library.getSort() == Type.ARRAY) {
            return fits(library.getElementType(), replaced.getElementType());
        }
        return hierarchy.extendsReplaced(replaced.getInternalName(), library.getInternalName());
    }

    /** Whether the call has to keep the types that it had before the replacement. */
    private boolean isKept(String owner, String name, String before, String now) {
        return !before.equals(now)
                && !owner.startsWith("[")
                && fits(before, now)
                && hierarchy.isOfLibrary(owner, name, before);
    }

    private final class Calls extends MethodVisitor {
        /** The class and the method that contain the instructions. */
        private final String place;

        private final MethodNode method;
        private final MethodVisitor next;
        private final List<TryCatchBlockNode> stores = new ArrayList<>();

        /**
         * @param method collects the instructions, because the handlers added here have to come before
         *     those of the program
         * @param next receives the method at its end
         */
        private Calls(MethodNode method, MethodVisitor next, String name) {
            super(Opcodes.ASM9, method);
            this.method = method;
            this.next = next;
            this.place = className.replace('/', '.') + "." + name;
        }

        @Override
        public void visitEnd() {
            super.visitEnd();
            method.tryCatchBlocks.removeAll(stores);
            method.tryCatchBlocks.addAll(0, stores);
            checkThreads();
            method.accept(next);
        }

        /** Checks the threads that the method uses, if one can be a worker thread of a pool. */
        private void checkThreads() {
            Map<AbstractInsnNode, List<Type>> uses = new LinkedHashMap<>();
            for (AbstractInsnNode instruction : method.instructions) {
                List<Type> operands = operands(instruction);
                if (operands.contains(JMC_THREAD)) {
                    uses.put(instruction, operands);
                }
            }
            if (uses.isEmpty() || !namesForkJoinThread()) {
                return;
            }
            int free = firstFreeLocal();
            uses.forEach((instruction, operands) -> checkThreads(instruction, operands, free));
        }

        /**
         * Checks the operands of an instruction that have to be threads. Those above the lowest one
         * are put into local variables for it.
         */
        private void checkThreads(AbstractInsnNode instruction, List<Type> operands, int free) {
            MethodNode code = new MethodNode(Opcodes.ASM9);
            int lowest = operands.indexOf(JMC_THREAD);
            int[] locals = new int[operands.size()];
            int local = free;
            for (int i = operands.size() - 1; i >= lowest; i--) {
                Type type = operands.get(i);
                if (type.equals(JMC_THREAD)) {
                    castThread(code);
                }
                if (i > lowest) {
                    locals[i] = local;
                    code.visitVarInsn(type.getOpcode(Opcodes.ISTORE), local);
                    local += type.getSize();
                }
            }
            for (int i = lowest + 1; i < operands.size(); i++) {
                code.visitVarInsn(operands.get(i).getOpcode(Opcodes.ILOAD), locals[i]);
            }
            method.instructions.insertBefore(instruction, code.instructions);
        }

        /**
         * Casts the thread on the stack to JMC's class. A check refuses another thread. Outside a
         * check the program cannot go on with it either, and the exception says why.
         */
        private void castThread(MethodVisitor code) {
            check(code, THREAD, JMC_THREAD, "a use as a thread in " + place);
            Label fits = new Label();
            code.visitInsn(Opcodes.DUP);
            code.visitTypeInsn(Opcodes.INSTANCEOF, JMC_THREAD.getInternalName());
            code.visitJumpInsn(Opcodes.IFNE, fits);
            code.visitInsn(Opcodes.DUP);
            code.visitJumpInsn(Opcodes.IFNULL, fits);
            code.visitTypeInsn(Opcodes.NEW, UNSUPPORTED);
            code.visitInsn(Opcodes.DUP);
            code.visitLdcInsn(
                    "A thread that JMC did not make, such as a ForkJoinWorkerThread, is used as a"
                            + " java.lang.Thread in "
                            + place
                            + ". JMC replaces Thread in the classes that it instruments, so this"
                            + " does not work outside a check either. Leave the class out with"
                            + " excludedPackages.");
            code.visitMethodInsn(
                    Opcodes.INVOKESPECIAL, UNSUPPORTED, "<init>", "(Ljava/lang/String;)V", false);
            code.visitInsn(Opcodes.ATHROW);
            code.visitLabel(fits);
            code.visitTypeInsn(Opcodes.CHECKCAST, JMC_THREAD.getInternalName());
        }

        /**
         * The types that an instruction needs on the stack, the top one last; none for instructions
         * that cannot need a thread.
         */
        private List<Type> operands(AbstractInsnNode instruction) {
            List<Type> operands = new ArrayList<>();
            if (instruction instanceof MethodInsnNode call) {
                if (call.getOpcode() == Opcodes.INVOKEVIRTUAL
                        && call.owner.equals(JMC_THREAD.getInternalName())) {
                    operands.add(JMC_THREAD);
                }
                operands.addAll(List.of(Type.getArgumentTypes(call.desc)));
            } else if (instruction instanceof InvokeDynamicInsnNode call) {
                operands.addAll(List.of(Type.getArgumentTypes(call.desc)));
            } else if (instruction.getOpcode() == Opcodes.PUTFIELD
                    || instruction.getOpcode() == Opcodes.PUTSTATIC) {
                operands.add(Type.getType(((FieldInsnNode) instruction).desc));
            } else if (instruction.getOpcode() == Opcodes.ARETURN) {
                operands.add(Type.getReturnType(method.desc));
            }
            return operands;
        }

        /** Whether a value in the method can have the type of a worker thread. */
        private boolean namesForkJoinThread() {
            List<Type> types = new ArrayList<>(List.of(Type.getArgumentTypes(method.desc)));
            if ((method.access & Opcodes.ACC_STATIC) == 0) {
                types.add(Type.getObjectType(className));
            }
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof TypeInsnNode node) {
                    types.add(Type.getObjectType(node.desc));
                } else if (instruction instanceof FieldInsnNode node) {
                    types.add(Type.getType(node.desc));
                } else if (instruction instanceof MethodInsnNode node) {
                    types.add(Type.getReturnType(node.desc));
                }
            }
            return types.stream()
                    .map(type -> type.getSort() == Type.ARRAY ? type.getElementType() : type)
                    .filter(type -> type.getSort() == Type.OBJECT)
                    .map(Type::getInternalName)
                    .distinct()
                    .anyMatch(hierarchy::isForkJoinThread);
        }

        private int firstFreeLocal() {
            int free = Type.getArgumentsAndReturnSizes(method.desc) >> 2; // with this
            for (AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof VarInsnNode node) {
                    free = Math.max(free, node.var + 2);
                } else if (instruction instanceof IincInsnNode node) {
                    free = Math.max(free, node.var + 1);
                }
            }
            return free;
        }

        /** Emits the instruction and turns a store that fails because of JMC into a refusal. */
        private void refuseStores(Runnable instruction) {
            Label start = new Label();
            Label end = new Label();
            Label handler = new Label();
            Label behind = new Label();
            method.visitTryCatchBlock(start, end, handler, STORE_EXCEPTION);
            stores.add(method.tryCatchBlocks.get(method.tryCatchBlocks.size() - 1));
            mv.visitLabel(start);
            instruction.run();
            mv.visitLabel(end);
            mv.visitJumpInsn(Opcodes.GOTO, behind);
            mv.visitLabel(handler);
            mv.visitLdcInsn(place);
            mv.visitMethodInsn(
                    Opcodes.INVOKESTATIC,
                    "org/mpi_sws/jmc/runtime/JmcRefusal",
                    "refuseStore",
                    "(L" + STORE_EXCEPTION + ";Ljava/lang/String;)L" + STORE_EXCEPTION + ";",
                    false);
            mv.visitInsn(Opcodes.ATHROW);
            mv.visitLabel(behind);
        }

        @Override
        public void visitInsn(int opcode) {
            if (opcode == Opcodes.AASTORE && refusesStores) {
                refuseStores(() -> super.visitInsn(opcode));
            } else {
                super.visitInsn(opcode);
            }
        }

        @Override
        public void visitTypeInsn(int opcode, String type) {
            if (named != null
                    && !named.equals(type)
                    && (opcode == Opcodes.CHECKCAST || opcode == Opcodes.INSTANCEOF)) {
                check(mv, Type.getObjectType(named), Type.getObjectType(type), "a cast in " + place);
            }
            super.visitTypeInsn(opcode, type);
        }

        @Override
        public void visitMethodInsn(
                int opcode, String owner, String name, String descriptor, boolean itf) {
            Method c = called;
            if (refusesStores
                    && c != null
                    && c.name().equals(name)
                    && !name.equals("<init>")
                    && !c.owner().startsWith("[")
                    && canStore(c)
                    && hierarchy.isOfLibrary(c.owner(), name, c.descriptor())) {
                refuseStores(() -> call(c, opcode, owner, name, descriptor, itf));
            } else {
                call(c, opcode, owner, name, descriptor, itf);
            }
        }

        private void call(
                Method c, int opcode, String owner, String name, String descriptor, boolean itf) {
            // The visitors in between also add calls of their own.
            if (c == null
                    || !c.owner().equals(owner)
                    || !c.name().equals(name)
                    || !isKept(owner, name, c.descriptor(), descriptor)) {
                super.visitMethodInsn(opcode, owner, name, descriptor, itf);
                return;
            }
            super.visitMethodInsn(opcode, owner, name, c.descriptor(), itf);
            Type result = Type.getReturnType(descriptor);
            Type kept = Type.getReturnType(c.descriptor());
            if (!result.equals(kept)) {
                cast(mv, kept, result, owner.replace('/', '.') + "." + name);
            }
        }

        @Override
        public void visitInvokeDynamicInsn(
                String name, String descriptor, Handle bootstrap, Object... args) {
            Object[] result = args.clone();
            for (int i = 0; arguments != null && i < result.length; i++) {
                if (arguments[i] instanceof Handle before
                        && result[i] instanceof Handle now
                        && now.getTag() >= Opcodes.H_INVOKEVIRTUAL
                        && before.getOwner().equals(now.getOwner())
                        && isKept(
                                now.getOwner(), now.getName(), before.getDesc(), now.getDesc())) {
                    result[i] = before;
                }
            }
            if (arguments != null && bootstrap.getOwner().equals(LAMBDAS)) {
                checkParameters(result, descriptor, "the caller of a lambda in " + place);
            }
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, result);
        }
    }
}
