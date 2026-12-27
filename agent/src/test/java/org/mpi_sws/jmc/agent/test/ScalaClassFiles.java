package org.mpi_sws.jmc.agent.test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.instrument.IllegalClassFormatException;
import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Small classes with the names and the signatures of classes of the Scala library, and a loader that
 * defines them as the agent transforms them. There is no Scala library on the class path of these
 * tests.
 *
 * <p>Each method calls {@link #reached} and does nothing else, so a test sees whether the method's own
 * code has run. The classes have no fields: an access to a field is an event, and needs a running
 * program.
 */
public final class ScalaClassFiles extends ClassLoader {

    static final String CONTEXT = "scala/concurrent/ExecutionContext$";
    static final String IMPLICITS = "scala/concurrent/ExecutionContext$Implicits$";
    static final String FACTORY = "scala/concurrent/impl/ExecutionContextImpl$DefaultThreadFactory";

    /** The pool inherits {@code execute}. */
    static final String POOL = "scala/concurrent/impl/ExecutionContextImpl$$anon$3";

    /** The pool has its own {@code execute}. */
    static final String POOL_WITH_EXECUTE = "scala/concurrent/impl/ExecutionContextImpl$$anon$4";

    static final String PARALLEL = "scala/collection/parallel/ParIterableLike";
    static final String PARALLEL_VECTOR = "scala/collection/parallel/immutable/ParVector";
    static final String COMBINER = "scala/collection/parallel/Combiner";
    static final String VECTOR_COMBINER =
            "scala/collection/parallel/immutable/LazyParVectorCombiner";
    static final String TASKS = "scala/collection/parallel/Tasks";
    static final String AWAIT = "scala/concurrent/Await";
    static final String AWAIT_OBJECT = "scala/concurrent/Await$";

    /** A class of the program that calls the methods of Await. */
    static final String CALLER = "com/example/Caller";

    private static final String OBJECT = "java/lang/Object";
    private static final String FORK_JOIN_POOL = "java/util/concurrent/ForkJoinPool";
    private static final String CONTEXT_TRAIT = "scala/concurrent/ExecutionContext";
    private static final String CONTEXT_EXECUTOR = "scala/concurrent/ExecutionContextExecutor";
    private static final String AWAITABLE = "scala/concurrent/Awaitable";
    private static final String DURATION = "scala/concurrent/duration/Duration";
    private static final String TASK_SUPPORT = "scala/collection/parallel/TaskSupport";

    private static final String RESULT = "(L" + AWAITABLE + ";L" + DURATION + ";)L" + OBJECT + ";";
    private static final String READY =
            "(L" + AWAITABLE + ";L" + DURATION + ";)L" + AWAITABLE + ";";

    private static final int STATIC = Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC;

    private static int count;

    private final Map<String, byte[]> files = classFiles();
    private final PremainInstrumentor agent;

    /**
     * Creates the loader.
     *
     * @param options the options of the agent
     */
    ScalaClassFiles(String options) {
        super(ScalaClassFiles.class.getClassLoader());
        agent = new PremainInstrumentor(new AgentArgs(options));
    }

    /** Called by every method of the classes. */
    public static void reached() {
        count++;
    }

    /** How often {@link #reached} was called. */
    static int count() {
        return count;
    }

    /** Loads a class by its internal name. */
    Class<?> type(String internalName) throws ClassNotFoundException {
        return loadClass(internalName.replace('/', '.'));
    }

    /** Creates an object with the constructor without parameters. */
    Object make(String internalName) throws Exception {
        return type(internalName).getConstructor().newInstance();
    }

    /** What the call throws while a check is running, or null. */
    static Throwable thrownInACheck(Callable<?> call) {
        JmcRefusal.begin();
        try {
            call.call();
            return null;
        } catch (InvocationTargetException e) {
            return e.getCause();
        } catch (Exception e) {
            return e;
        } finally {
            JmcRefusal.end();
        }
    }

    @Override
    protected Class<?> findClass(String name) throws ClassNotFoundException {
        String internalName = name.replace('.', '/');
        byte[] file = files.get(internalName);
        if (file == null) {
            throw new ClassNotFoundException(name);
        }
        try {
            byte[] transformed = agent.transform(this, internalName, null, null, file);
            return defineClass(name, transformed, 0, transformed.length);
        } catch (IllegalClassFormatException e) {
            throw new ClassNotFoundException(name, e);
        }
    }

    @Override
    public InputStream getResourceAsStream(String name) {
        byte[] file =
                name.endsWith(".class")
                        ? files.get(name.substring(0, name.length() - ".class".length()))
                        : null;
        return file == null ? super.getResourceAsStream(name) : new ByteArrayInputStream(file);
    }

    /** A class with a constructor and one method. */
    static byte[] plainClass(String name) {
        ClassWriter w = type(name, OBJECT);
        constructor(w, "()V", OBJECT, "()V");
        method(w, Opcodes.ACC_PUBLIC, "size", "()L" + OBJECT + ";");
        return end(w);
    }

    private static Map<String, byte[]> classFiles() {
        Map<String, byte[]> files = new HashMap<>();
        contexts(files);
        pools(files);
        parallelCollections(files);
        await(files);
        files.put(CALLER, caller());
        return files;
    }

    private static void contexts(Map<String, byte[]> files) {
        files.put(CONTEXT_TRAIT, end(trait(CONTEXT_TRAIT)));
        files.put(
                CONTEXT_EXECUTOR,
                end(trait(CONTEXT_EXECUTOR, CONTEXT_TRAIT, "java/util/concurrent/Executor")));

        ClassWriter context = type(CONTEXT, OBJECT);
        constructor(context, "()V", OBJECT, "()V");
        method(context, Opcodes.ACC_PUBLIC, "global", "()L" + CONTEXT_EXECUTOR + ";");
        method(context, Opcodes.ACC_PUBLIC, "parasitic", "()L" + CONTEXT_EXECUTOR + ";");
        files.put(CONTEXT, end(context));

        ClassWriter implicits = type(IMPLICITS, OBJECT);
        constructor(implicits, "()V", OBJECT, "()V");
        method(implicits, Opcodes.ACC_PUBLIC, "global", "()L" + CONTEXT_TRAIT + ";");
        files.put(IMPLICITS, end(implicits));
    }

    private static void pools(Map<String, byte[]> files) {
        ClassWriter factory = type(FACTORY, OBJECT);
        constructor(
                factory,
                "(ZILjava/lang/String;Ljava/lang/Thread$UncaughtExceptionHandler;)V",
                OBJECT,
                "()V");
        files.put(FACTORY, end(factory));

        ClassWriter pool = type(POOL, FORK_JOIN_POOL, CONTEXT_EXECUTOR);
        constructor(pool, "()V", FORK_JOIN_POOL, "(I)V");
        files.put(POOL, end(pool));

        ClassWriter own = type(POOL_WITH_EXECUTE, FORK_JOIN_POOL, CONTEXT_EXECUTOR);
        constructor(own, "()V", FORK_JOIN_POOL, "(I)V");
        method(own, Opcodes.ACC_PUBLIC, "execute", "(Ljava/lang/Runnable;)V");
        files.put(POOL_WITH_EXECUTE, end(own));
    }

    private static void parallelCollections(Map<String, byte[]> files) {
        files.put(TASK_SUPPORT, end(trait(TASK_SUPPORT, TASKS)));

        ClassWriter tasks = trait(TASKS);
        method(tasks, STATIC, "$init$", "(L" + TASKS + ";)V");
        files.put(TASKS, end(tasks));

        ClassWriter parallel = trait(PARALLEL);
        method(parallel, STATIC, "$init$", "(L" + PARALLEL + ";)V");
        method(parallel, Opcodes.ACC_PUBLIC, "tasksupport", "()L" + TASK_SUPPORT + ";");
        files.put(PARALLEL, end(parallel));
        ClassWriter vector = type(PARALLEL_VECTOR, OBJECT, PARALLEL);
        constructor(vector, "()V", OBJECT, "()V");
        files.put(PARALLEL_VECTOR, end(vector));

        ClassWriter combiner = trait(COMBINER);
        method(combiner, STATIC, "$init$", "(L" + COMBINER + ";)V");
        method(combiner, Opcodes.ACC_PUBLIC, "combinerTaskSupport", "()L" + TASK_SUPPORT + ";");
        files.put(COMBINER, end(combiner));
        ClassWriter vectorCombiner = type(VECTOR_COMBINER, OBJECT, COMBINER);
        constructor(vectorCombiner, "()V", OBJECT, "()V");
        files.put(VECTOR_COMBINER, end(vectorCombiner));
    }

    private static void await(Map<String, byte[]> files) {
        files.put(AWAITABLE, end(trait(AWAITABLE)));
        files.put(DURATION, end(type(DURATION, OBJECT)));

        ClassWriter object = type(AWAIT_OBJECT, OBJECT);
        constructor(object, "()V", OBJECT, "()V");
        method(object, Opcodes.ACC_PUBLIC, "result", RESULT);
        method(object, Opcodes.ACC_PUBLIC, "ready", READY);
        files.put(AWAIT_OBJECT, end(object));

        ClassWriter forwarders = type(AWAIT, OBJECT);
        method(forwarders, STATIC, "result", RESULT);
        method(forwarders, STATIC, "ready", READY);
        files.put(AWAIT, end(forwarders));
    }

    /**
     * The calls as the Scala compiler makes them, on the object, and as the Java compiler makes them, of
     * the static method and by a method reference. The object is a parameter here, not read from its
     * field.
     */
    private static byte[] caller() {
        ClassWriter w = type(CALLER, OBJECT);
        for (String name : new String[] {"result", "ready"}) {
            String descriptor = name.equals("result") ? RESULT : READY;
            MethodVisitor onObject =
                    w.visitMethod(
                            STATIC,
                            name + "OnObject",
                            "(L" + AWAIT_OBJECT + ";)L" + OBJECT + ";",
                            null,
                            null);
            onObject.visitCode();
            onObject.visitVarInsn(Opcodes.ALOAD, 0);
            onObject.visitInsn(Opcodes.ACONST_NULL);
            onObject.visitInsn(Opcodes.ACONST_NULL);
            onObject.visitMethodInsn(
                    Opcodes.INVOKEVIRTUAL, AWAIT_OBJECT, name, descriptor, false);
            finish(onObject, Opcodes.ARETURN);

            MethodVisitor ofClass =
                    w.visitMethod(STATIC, name + "Static", "()L" + OBJECT + ";", null, null);
            ofClass.visitCode();
            ofClass.visitInsn(Opcodes.ACONST_NULL);
            ofClass.visitInsn(Opcodes.ACONST_NULL);
            ofClass.visitMethodInsn(Opcodes.INVOKESTATIC, AWAIT, name, descriptor, false);
            finish(ofClass, Opcodes.ARETURN);

            MethodVisitor reference =
                    w.visitMethod(
                            STATIC,
                            name + "Reference",
                            "()Ljava/util/function/BiFunction;",
                            null,
                            null);
            reference.visitCode();
            reference.visitInvokeDynamicInsn(
                    "apply",
                    "()Ljava/util/function/BiFunction;",
                    new Handle(
                            Opcodes.H_INVOKESTATIC,
                            "java/lang/invoke/LambdaMetafactory",
                            "metafactory",
                            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
                                    + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;"
                                    + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
                                    + "Ljava/lang/invoke/CallSite;",
                            false),
                    Type.getType("(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"),
                    new Handle(Opcodes.H_INVOKESTATIC, AWAIT, name, descriptor, false),
                    Type.getType(descriptor));
            finish(reference, Opcodes.ARETURN);
        }
        return end(w);
    }

    private static ClassWriter type(String name, String superName, String... interfaces) {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(
                Opcodes.V1_8,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_SUPER,
                name,
                null,
                superName,
                interfaces);
        return w;
    }

    private static ClassWriter trait(String name, String... interfaces) {
        ClassWriter w = new ClassWriter(ClassWriter.COMPUTE_MAXS);
        w.visit(
                Opcodes.V1_8,
                Opcodes.ACC_PUBLIC | Opcodes.ACC_INTERFACE | Opcodes.ACC_ABSTRACT,
                name,
                null,
                OBJECT,
                interfaces);
        return w;
    }

    private static byte[] end(ClassWriter w) {
        w.visitEnd();
        return w.toByteArray();
    }

    /** The constructor of the superclass takes nothing, or one int, which is 1 then. */
    private static void constructor(
            ClassWriter w, String descriptor, String superName, String superDescriptor) {
        MethodVisitor mv =
                w.visitMethod(Opcodes.ACC_PUBLIC, "<init>", descriptor, null, null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        if (superDescriptor.equals("(I)V")) {
            mv.visitInsn(Opcodes.ICONST_1);
        }
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, superName, "<init>", superDescriptor, false);
        callReached(mv);
        finish(mv, Opcodes.RETURN);
    }

    /** The method returns nothing or null. */
    private static void method(ClassWriter w, int access, String name, String descriptor) {
        MethodVisitor mv = w.visitMethod(access, name, descriptor, null, null);
        mv.visitCode();
        callReached(mv);
        if (descriptor.endsWith(")V")) {
            finish(mv, Opcodes.RETURN);
        } else {
            mv.visitInsn(Opcodes.ACONST_NULL);
            finish(mv, Opcodes.ARETURN);
        }
    }

    private static void callReached(MethodVisitor mv) {
        mv.visitMethodInsn(
                Opcodes.INVOKESTATIC,
                "org/mpi_sws/jmc/agent/test/ScalaClassFiles",
                "reached",
                "()V",
                false);
    }

    private static void finish(MethodVisitor mv, int returning) {
        mv.visitInsn(returning);
        mv.visitMaxs(0, 0);
        mv.visitEnd();
    }
}
