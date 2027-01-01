package org.mpi_sws.jmc.agent.test;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.instrument.IllegalClassFormatException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.mpi_sws.jmc.agent.AgentArgs;
import org.mpi_sws.jmc.agent.PremainInstrumentor;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

/**
 * Small classes with the names and the signatures of classes of the Scala library, and a loader that
 * defines them as the agent transforms them. There is no Scala library on the class path of these
 * tests.
 *
 * <p>Each method calls {@link #reached}, and most do nothing else, so a test sees whether the method's
 * own code has run. The classes have no fields: an access to a field is an event, and needs a running
 * program. Some of them extend a class of the JDK in the library and extend Object here, because the
 * agent replaces that class by one that needs a running program too.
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

    /** The Java future made from a Scala future. */
    static final String JAVA_FUTURE = "scala/concurrent/impl/FutureConvertersImpl$CF";

    /** The start of the parameters of a method that takes another future. */
    private static final String OTHER = "(Ljava/util/concurrent/CompletionStage;";

    /** The methods that the class of the Java future overrides, by name, with their parameters. */
    static final Map<String, String> JAVA_FUTURE_METHODS =
            Map.ofEntries(
                    Map.entry("thenApply", "(Ljava/util/function/Function;)"),
                    Map.entry("thenAccept", "(Ljava/util/function/Consumer;)"),
                    Map.entry("thenRun", "(Ljava/lang/Runnable;)"),
                    Map.entry("thenCombine", OTHER + "Ljava/util/function/BiFunction;)"),
                    Map.entry("thenAcceptBoth", OTHER + "Ljava/util/function/BiConsumer;)"),
                    Map.entry("runAfterBoth", OTHER + "Ljava/lang/Runnable;)"),
                    Map.entry("applyToEither", OTHER + "Ljava/util/function/Function;)"),
                    Map.entry("acceptEither", OTHER + "Ljava/util/function/Consumer;)"),
                    Map.entry("runAfterEither", OTHER + "Ljava/lang/Runnable;)"),
                    Map.entry("thenCompose", "(Ljava/util/function/Function;)"),
                    Map.entry("whenComplete", "(Ljava/util/function/BiConsumer;)"),
                    Map.entry("handle", "(Ljava/util/function/BiFunction;)"),
                    Map.entry("exceptionally", "(Ljava/util/function/Function;)"));

    static final String FORK_JOIN_TASKS_OBJECT = "scala/collection/parallel/ForkJoinTasks$";
    static final String FORK_JOIN_TASK_SUPPORT = "scala/collection/parallel/ForkJoinTaskSupport";
    static final String SYNC_VAR = "scala/concurrent/SyncVar";
    static final String CHANNEL = "scala/concurrent/Channel";
    static final String SYNC_CHANNEL = "scala/concurrent/SyncChannel";
    static final String SPAWNED_THREAD = "scala/sys/process/ProcessImpl$Spawn$$anon$1";
    static final String PIPE_THREAD = "scala/sys/process/ProcessImpl$PipeThread";

    static final String THREAD_POOL_TASKS_OBJECT =
            "scala/collection/parallel/FutureThreadPoolTasks$";
    static final String FUTURE_TASKS = "scala/collection/parallel/FutureTasks";

    /** The future of every promise. */
    static final String PROMISE = "scala/concurrent/impl/Promise$DefaultPromise";

    /** The future that never ends; it parks the thread itself. */
    static final String NEVER = "scala/concurrent/Future$never$";

    /** On its object an unfinished future waits; to make one is to begin the wait. */
    static final String LATCH = "scala/concurrent/impl/CompletionLatch";

    static final String REFERENCE_QUEUE = "scala/ref/ReferenceQueue";

    /** The object that makes the global pool. */
    static final String POOLS_OBJECT = "scala/concurrent/impl/ExecutionContextImpl$";

    /** The thread that the factory of the global pool makes. */
    static final String POOL_THREAD = FACTORY + "$$anon$2";

    /** The class that starts a process of the operating system. */
    static final String STARTING_PROCESS = "scala/sys/process/ProcessBuilderImpl$Simple";

    /** The class that waits for a process of the operating system, and for the threads that read from it. */
    static final String SIMPLE_PROCESS = "scala/sys/process/ProcessImpl$SimpleProcess";

    /** The classes of processes that take from a queue which a thread fills. */
    static final List<String> TAKING_PROCESSES =
            List.of(
                    "scala/sys/process/ProcessImpl$ThreadProcess",
                    "scala/sys/process/ProcessImpl$Future$",
                    "scala/sys/process/BasicIO$LazilyListed$",
                    "scala/sys/process/BasicIO$Streamed$");

    static final String TRIE_MAP = "scala/collection/concurrent/TrieMap";
    static final String TRIE_MAP_OBJECT = "scala/collection/concurrent/TrieMap$";
    static final String TRIE_MAP_ITERATOR = "scala/collection/concurrent/TrieMapIterator";

    /** The length of a wait; the promise of these files is completed if a wait gets one. */
    static final String DURATION = "scala/concurrent/duration/Duration";

    /** The map of all symbols is one. */
    static final String UNIQUENESS_CACHE = "scala/UniquenessCache";

    /** The object that makes the promises. */
    static final String PROMISE_OBJECT = "scala/concurrent/Promise$";

    /** The thread of a shutdown hook. */
    static final String HOOK = "scala/sys/ShutdownHookThread";

    /** A class of the program whose method {@code remove} calls that of a shutdown hook. */
    static final String HOOK_CALLER = "com/example/HookCaller";

    /** A class of the program that calls the methods of Await. */
    static final String CALLER = "com/example/Caller";

    /** The end of a refusal if the library as a whole is not instrumented. */
    static final String LIBRARY_LEFT_OUT =
            "the Scala library is not instrumented"
                    + " (see the agent options scalaLibrary and excludedPackages)";

    private static final String OBJECT = "java/lang/Object";
    private static final String FORK_JOIN_TASKS = "scala/collection/parallel/ForkJoinTasks";
    private static final String TASK = "scala/collection/parallel/Task";
    private static final String FUTURE = "scala/concurrent/Future";
    private static final String FUNCTION = "scala/Function0";
    private static final String FORK_JOIN_POOL = "java/util/concurrent/ForkJoinPool";
    private static final String POOL_THREAD_SUPER = "java/util/concurrent/ForkJoinWorkerThread";
    private static final String CONTEXT_TRAIT = "scala/concurrent/ExecutionContext";
    private static final String CONTEXT_EXECUTOR = "scala/concurrent/ExecutionContextExecutor";
    private static final String AWAITABLE = "scala/concurrent/Awaitable";
    private static final String LOCK_SUPPORT = "java/util/concurrent/locks/LockSupport";
    private static final String OPTION = "scala/Option";
    private static final String FUNCTION_WITH_PARAMETER = "scala/Function1";
    private static final String UPDATER =
            "java/util/concurrent/atomic/AtomicReferenceFieldUpdater";
    private static final String NODE = "scala/collection/concurrent/INode";
    private static final String TUPLE = "scala/Tuple2";
    private static final String HASHING = "scala/util/hashing/Hashing";
    private static final String EQUIV = "scala/math/Equiv";
    private static final String ANY_MAP = "scala/collection/Map";
    private static final String ITERABLE_ONCE = "scala/collection/IterableOnce";
    private static final String SEQ = "scala/collection/immutable/Seq";
    private static final String BUILDER = "scala/collection/mutable/GrowableBuilder";
    private static final String QUEUED = "java/util/concurrent/locks/AbstractQueuedSynchronizer";
    private static final String TRY = "scala/util/Try";
    private static final String CAN_AWAIT = "scala/concurrent/CanAwait";
    private static final String NOTHING = "scala/runtime/Nothing$";
    private static final String TASK_SUPPORT = "scala/collection/parallel/TaskSupport";

    private static final String RESULT = "(L" + AWAITABLE + ";L" + DURATION + ";)L" + OBJECT + ";";
    private static final String READY =
            "(L" + AWAITABLE + ";L" + DURATION + ";)L" + AWAITABLE + ";";

    /** Makes the object of a lambda or of a method reference. */
    private static final Handle LAMBDAS =
            new Handle(
                    Opcodes.H_INVOKESTATIC,
                    "java/lang/invoke/LambdaMetafactory",
                    "metafactory",
                    "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;"
                            + "Ljava/lang/invoke/MethodType;Ljava/lang/invoke/MethodType;"
                            + "Ljava/lang/invoke/MethodHandle;Ljava/lang/invoke/MethodType;)"
                            + "Ljava/lang/invoke/CallSite;",
                    false);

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

    /** Takes another file for a class that is not loaded yet. */
    void put(String internalName, byte[] file) {
        files.put(internalName, file);
    }

    /** The end of a refusal, for the library as a whole or for the name of one class. */
    static String notInstrumented(String missing) {
        return missing.equals("the Scala library")
                ? LIBRARY_LEFT_OUT
                : missing + " is not instrumented";
    }

    /** Called by the methods of the classes. */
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

    /** The public methods with the name that take the object and any arguments. */
    static List<Callable<?>> calls(Object object, String name) {
        return Arrays.stream(object.getClass().getMethods())
                .filter(method -> method.getName().equals(name) && !method.isBridge())
                .<Callable<?>>map(method -> () -> method.invoke(object, arguments(method)))
                .toList();
    }

    /** Creates an object with the only constructor and any arguments. */
    Object makeWithArguments(String internalName) throws Exception {
        Constructor<?> constructor = type(internalName).getConstructors()[0];
        return constructor.newInstance(arguments(constructor));
    }

    private static Object[] arguments(Executable method) {
        return Arrays.stream(method.getParameterTypes())
                .map(type -> type == long.class ? (Object) 1L : type == boolean.class ? true : null)
                .toArray();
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

    /** The class files by their internal names. */
    static Map<String, byte[]> classFiles() {
        Map<String, byte[]> files = new HashMap<>();
        contexts(files);
        pools(files);
        parallelCollections(files);
        await(files);
        futures(files);
        javaFutures(files);
        waits(files);
        processes(files);
        callsOfProcesses(files);
        trieMap(files);
        files.put(UNIQUENESS_CACHE, uniquenessCache());
        files.put(CALLER, caller());
        hooks(files);
        files.put(TRY, end(trait(TRY)));
        files.put(PROMISE_OBJECT, promises());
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
        ClassWriter thread = type(POOL_THREAD, POOL_THREAD_SUPER);
        MethodVisitor init =
                thread.visitMethod(
                        Opcodes.ACC_PUBLIC, "<init>", "(L" + FORK_JOIN_POOL + ";)V", null, null);
        init.visitCode();
        init.visitVarInsn(Opcodes.ALOAD, 0);
        init.visitVarInsn(Opcodes.ALOAD, 1);
        call(
                init,
                Opcodes.INVOKESPECIAL,
                POOL_THREAD_SUPER,
                "<init>",
                "(L" + FORK_JOIN_POOL + ";)V");
        finish(init, Opcodes.RETURN);
        files.put(POOL_THREAD, end(thread));

        ClassWriter factory =
                type(FACTORY, OBJECT, FORK_JOIN_POOL + "$ForkJoinWorkerThreadFactory");
        wiring(factory);
        constructor(
                factory,
                "(ZILjava/lang/String;Ljava/lang/Thread$UncaughtExceptionHandler;)V",
                OBJECT,
                "()V");
        files.put(FACTORY, end(factory));
        files.put(POOLS_OBJECT, handlers());

        ClassWriter pool = type(POOL, FORK_JOIN_POOL, CONTEXT_EXECUTOR);
        constructor(pool, "()V", FORK_JOIN_POOL, "(I)V");
        files.put(POOL, end(pool));

        ClassWriter own = type(POOL_WITH_EXECUTE, FORK_JOIN_POOL, CONTEXT_EXECUTOR);
        constructor(own, "()V", FORK_JOIN_POOL, "(I)V");
        method(own, Opcodes.ACC_PUBLIC, "execute", "(Ljava/lang/Runnable;)V");
        files.put(POOL_WITH_EXECUTE, end(own));
    }

    /**
     * The method {@code handler} makes the handler for a task of the pool that throws: a lambda with a
     * Thread as parameter, which gives the exception to a reporter.
     */
    private static byte[] handlers() {
        String parameters = "Ljava/lang/Thread;Ljava/lang/Throwable;)V";
        String reporter = "java/util/function/Consumer";
        String handler = "Ljava/lang/Thread$UncaughtExceptionHandler;";
        ClassWriter w = type(POOLS_OBJECT, OBJECT);
        constructor(w, "()V", OBJECT, "()V");
        MethodVisitor make = begin(w, "handler", "(L" + reporter + ";)" + handler);
        make.visitVarInsn(Opcodes.ALOAD, 1);
        Type type = Type.getMethodType("(" + parameters);
        make.visitInvokeDynamicInsn(
                "uncaughtException",
                "(L" + reporter + ";)" + handler,
                LAMBDAS,
                type,
                new Handle(
                        Opcodes.H_INVOKESTATIC,
                        POOLS_OBJECT,
                        "report",
                        "(L" + reporter + ";" + parameters,
                        false),
                type);
        finish(make, Opcodes.ARETURN);

        MethodVisitor report =
                w.visitMethod(STATIC, "report", "(L" + reporter + ";" + parameters, null, null);
        report.visitCode();
        report.visitVarInsn(Opcodes.ALOAD, 0);
        report.visitVarInsn(Opcodes.ALOAD, 2);
        report.visitMethodInsn(
                Opcodes.INVOKEINTERFACE, reporter, "accept", "(L" + OBJECT + ";)V", true);
        finish(report, Opcodes.RETURN);
        return end(w);
    }

    /** The factory passes a new thread to a method that takes and returns a Thread. */
    private static void wiring(ClassWriter factory) {
        String wired = "(Ljava/lang/Thread;)Ljava/lang/Thread;";
        MethodVisitor make =
                begin(
                        factory,
                        "newThread",
                        "(L" + FORK_JOIN_POOL + ";)L" + POOL_THREAD_SUPER + ";");
        make.visitVarInsn(Opcodes.ALOAD, 0);
        make.visitTypeInsn(Opcodes.NEW, POOL_THREAD);
        make.visitInsn(Opcodes.DUP);
        make.visitVarInsn(Opcodes.ALOAD, 1);
        call(
                make,
                Opcodes.INVOKESPECIAL,
                POOL_THREAD,
                "<init>",
                "(L" + FORK_JOIN_POOL + ";)V");
        call(make, Opcodes.INVOKEVIRTUAL, FACTORY, "wire", wired);
        make.visitTypeInsn(Opcodes.CHECKCAST, POOL_THREAD_SUPER);
        finish(make, Opcodes.ARETURN);

        MethodVisitor wire = begin(factory, "wire", wired);
        wire.visitVarInsn(Opcodes.ALOAD, 1);
        wire.visitLdcInsn("wired");
        call(wire, Opcodes.INVOKEVIRTUAL, "java/lang/Thread", "setName", "(Ljava/lang/String;)V");
        wire.visitVarInsn(Opcodes.ALOAD, 1);
        finish(wire, Opcodes.ARETURN);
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

        ClassWriter forkJoin = trait(FORK_JOIN_TASKS, TASKS);
        files.put(TASK, end(trait(TASK)));
        files.put(FUNCTION, end(trait(FUNCTION)));
        method(forkJoin, Opcodes.ACC_PUBLIC, "execute", "(L" + TASK + ";)L" + FUNCTION + ";");
        method(
                forkJoin,
                Opcodes.ACC_PUBLIC,
                "executeAndWaitResult",
                "(L" + TASK + ";)L" + OBJECT + ";");
        files.put(FORK_JOIN_TASKS, end(forkJoin));
        ClassWriter support = type(FORK_JOIN_TASK_SUPPORT, OBJECT, FORK_JOIN_TASKS, TASK_SUPPORT);
        constructor(support, "()V", OBJECT, "()V");
        files.put(FORK_JOIN_TASK_SUPPORT, end(support));
        ClassWriter pools = type(FORK_JOIN_TASKS_OBJECT, OBJECT);
        constructor(pools, "()V", OBJECT, "()V");
        method(pools, Opcodes.ACC_PUBLIC, "defaultForkJoinPool", "()L" + FORK_JOIN_POOL + ";");
        files.put(FORK_JOIN_TASKS_OBJECT, end(pools));

        ClassWriter futureTasks = type(FUTURE_TASKS, OBJECT, TASKS);
        constructor(futureTasks, "(L" + CONTEXT_TRAIT + ";)V", OBJECT, "()V");
        method(futureTasks, Opcodes.ACC_PUBLIC, "execute", "(L" + TASK + ";)L" + FUNCTION + ";");
        method(
                futureTasks,
                Opcodes.ACC_PUBLIC,
                "executeAndWaitResult",
                "(L" + TASK + ";)L" + OBJECT + ";");
        files.put(FUTURE_TASKS, end(futureTasks));
        ClassWriter threadPool = type(THREAD_POOL_TASKS_OBJECT, OBJECT);
        constructor(threadPool, "()V", OBJECT, "()V");
        method(
                threadPool,
                Opcodes.ACC_PUBLIC,
                "defaultThreadPool",
                "()Ljava/util/concurrent/ExecutorService;");
        files.put(THREAD_POOL_TASKS_OBJECT, end(threadPool));

        ClassWriter combiner = trait(COMBINER);
        method(combiner, STATIC, "$init$", "(L" + COMBINER + ";)V");
        method(combiner, Opcodes.ACC_PUBLIC, "combinerTaskSupport", "()L" + TASK_SUPPORT + ";");
        files.put(COMBINER, end(combiner));
        ClassWriter vectorCombiner = type(VECTOR_COMBINER, OBJECT, COMBINER);
        constructor(vectorCombiner, "()V", OBJECT, "()V");
        files.put(VECTOR_COMBINER, end(vectorCombiner));
    }

    private static void javaFutures(Map<String, byte[]> files) {
        files.put(FUTURE, end(trait(FUTURE)));
        ClassWriter future = type(JAVA_FUTURE, OBJECT);
        constructor(future, "(L" + FUTURE + ";)V", OBJECT, "()V");
        JAVA_FUTURE_METHODS.forEach(
                (name, parameters) ->
                        method(
                                future,
                                Opcodes.ACC_PUBLIC,
                                name,
                                parameters + "Ljava/util/concurrent/CompletableFuture;"));
        method(future, Opcodes.ACC_PUBLIC, "get", "()L" + OBJECT + ";");
        method(
                future,
                Opcodes.ACC_PUBLIC,
                "get",
                "(JLjava/util/concurrent/TimeUnit;)L" + OBJECT + ";");
        files.put(JAVA_FUTURE, end(future));
    }

    private static void waits(Map<String, byte[]> files) {
        ClassWriter variable = type(SYNC_VAR, OBJECT);
        constructor(variable, "()V", OBJECT, "()V");
        method(variable, Opcodes.ACC_PUBLIC, "get", "()L" + OBJECT + ";");
        method(variable, Opcodes.ACC_PUBLIC, "get", "(J)L" + OBJECT + ";");
        method(variable, Opcodes.ACC_PUBLIC, "take", "()L" + OBJECT + ";");
        method(variable, Opcodes.ACC_PUBLIC, "take", "(J)L" + OBJECT + ";");
        method(variable, Opcodes.ACC_PUBLIC, "put", "(L" + OBJECT + ";)V");
        method(variable, Opcodes.ACC_PUBLIC, "unset", "()V");
        files.put(SYNC_VAR, end(variable));

        files.put(OPTION, end(type(OPTION, OBJECT)));
        ClassWriter queue = type(REFERENCE_QUEUE, OBJECT);
        constructor(queue, "()V", OBJECT, "()V");
        method(queue, Opcodes.ACC_PUBLIC, "poll", "()L" + OPTION + ";");
        method(queue, Opcodes.ACC_PUBLIC, "remove", "()L" + OPTION + ";");
        method(queue, Opcodes.ACC_PUBLIC, "remove", "(J)L" + OPTION + ";");
        files.put(REFERENCE_QUEUE, end(queue));

        for (String name : new String[] {CHANNEL, SYNC_CHANNEL}) {
            ClassWriter channel = type(name, OBJECT);
            constructor(channel, "()V", OBJECT, "()V");
            method(channel, Opcodes.ACC_PUBLIC, "read", "()L" + OBJECT + ";");
            method(channel, Opcodes.ACC_PUBLIC, "write", "(L" + OBJECT + ";)V");
            files.put(name, end(channel));
        }
    }

    private static void processes(Map<String, byte[]> files) {
        files.put(FUNCTION, end(trait(FUNCTION)));
        ClassWriter spawned = type(SPAWNED_THREAD, OBJECT);
        constructor(spawned, "(L" + FUNCTION + ";)V", OBJECT, "()V");
        files.put(SPAWNED_THREAD, end(spawned));
        ClassWriter pipe = type(PIPE_THREAD, OBJECT);
        constructor(pipe, "(ZL" + FUNCTION + ";)V", OBJECT, "()V");
        files.put(PIPE_THREAD, end(pipe));
    }

    private static void await(Map<String, byte[]> files) {
        files.put(AWAITABLE, end(trait(AWAITABLE)));
        ClassWriter duration = type(DURATION, OBJECT);
        constructor(duration, "()V", OBJECT, "()V");
        files.put(DURATION, end(duration));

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
     * The futures with the methods that {@code Await} calls, and a program can call itself. The promise
     * makes a latch if the duration is null; with one it is completed already, and does not wait. Of
     * the other future, {@code ready} parks without a limit and {@code result} with one.
     */
    private static void futures(Map<String, byte[]> files) {
        files.put(CAN_AWAIT, end(trait(CAN_AWAIT)));
        files.put(NOTHING, end(type(NOTHING, OBJECT)));
        String parameters = "(L" + DURATION + ";L" + CAN_AWAIT + ";)L";

        ClassWriter latch = type(LATCH, OBJECT);
        constructor(latch, "()V", OBJECT, "()V");
        files.put(LATCH, end(latch));

        ClassWriter promise = type(PROMISE, OBJECT);
        constructor(promise, "()V", OBJECT, "()V");
        for (String descriptor :
                new String[] {"ready" + parameters + PROMISE, "result" + parameters + OBJECT}) {
            int start = descriptor.indexOf('(');
            MethodVisitor mv =
                    begin(promise, descriptor.substring(0, start), descriptor.substring(start) + ";");
            Label completed = new Label();
            mv.visitVarInsn(Opcodes.ALOAD, 1);
            mv.visitJumpInsn(Opcodes.IFNONNULL, completed);
            make(mv, LATCH);
            mv.visitInsn(Opcodes.POP);
            mv.visitLabel(completed);
            mv.visitFrame(Opcodes.F_SAME, 0, null, 0, null);
            endWithNull(mv);
        }
        files.put(FUNCTION_WITH_PARAMETER, end(trait(FUNCTION_WITH_PARAMETER)));
        method(promise, Opcodes.ACC_PUBLIC, "value", "()L" + OPTION + ";");
        method(
                promise,
                Opcodes.ACC_PUBLIC,
                "onComplete",
                "(L" + FUNCTION_WITH_PARAMETER + ";L" + CONTEXT_TRAIT + ";)V");
        MethodVisitor isCompleted = begin(promise, "isCompleted", "()Z");
        callReached(isCompleted);
        isCompleted.visitInsn(Opcodes.ICONST_1);
        finish(isCompleted, Opcodes.IRETURN);
        files.put(PROMISE, end(promise));

        ClassWriter never = type(NEVER, OBJECT);
        constructor(never, "()V", OBJECT, "()V");
        MethodVisitor ready = begin(never, "ready", parameters + NEVER + ";");
        ready.visitVarInsn(Opcodes.ALOAD, 0);
        call(ready, Opcodes.INVOKESTATIC, LOCK_SUPPORT, "park", "(L" + OBJECT + ";)V");
        endWithNull(ready);
        MethodVisitor result = begin(never, "result", parameters + NOTHING + ";");
        result.visitVarInsn(Opcodes.ALOAD, 0);
        result.visitInsn(Opcodes.LCONST_1);
        call(result, Opcodes.INVOKESTATIC, LOCK_SUPPORT, "parkNanos", "(L" + OBJECT + ";J)V");
        endWithNull(result);
        files.put(NEVER, end(never));
    }

    /**
     * The map and its companion object. As in Scala 2.13.16, all public constructors end in the
     * private one, and each operation gets to the field {@code root} by the same methods as there;
     * the method that reads the field calls {@link #reached} instead. The object is as a map that is
     * not read-only. Its field is there for the updater only.
     */
    private static void trieMap(Map<String, byte[]> files) {
        String iterator = "scala/collection/Iterator";
        String iterable = "scala/collection/Iterable";
        String set = "scala/collection/Set";
        String view = "scala/collection/MapView";
        for (String name :
                new String[] {
                    NODE, TUPLE, HASHING, EQUIV, ANY_MAP, ITERABLE_ONCE, SEQ, BUILDER, iterator,
                    iterable, set, view
                }) {
            files.put(name, end(trait(name)));
        }

        String object = "L" + OBJECT + ";";
        String option = "L" + OPTION + ";";
        String map = "L" + TRIE_MAP + ";";
        String one = "(" + object + ")";
        String two = "(" + object + object + ")";
        String three = "(" + object + object + object + ")";
        ClassWriter w = type(TRIE_MAP, OBJECT);
        w.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_VOLATILE, "root", object, null, null)
                .visitEnd();
        constructorsOfTrieMap(w);

        MethodVisitor root =
                w.visitMethod(Opcodes.ACC_PRIVATE, "root", "()" + object, null, null);
        root.visitCode();
        endWithNull(root);
        String node = "(Z)L" + NODE + ";";
        by(w, true, "RDCSS_READ_ROOT", node, "root", "()" + object);
        by(w, true, "readRoot", node, "RDCSS_READ_ROOT", node);

        String lookup = "(" + object + "I)" + object;
        String insert = "(" + object + "I" + object + ")V";
        String insertIf = "(" + object + "I" + object + object + "Z)" + option;
        String delete = "(" + object + object + "II)" + option;
        by(w, false, "lookuphc", lookup, "RDCSS_READ_ROOT", node);
        by(w, false, "inserthc", insert, "RDCSS_READ_ROOT", node);
        by(w, false, "insertifhc", insertIf, "RDCSS_READ_ROOT", node);
        by(w, false, "removehc", delete, "RDCSS_READ_ROOT", node);

        String orElse = "(" + object + "L" + FUNCTION + ";)" + object;
        by(w, true, "lookup", one + object, "lookuphc", lookup);
        by(w, true, "apply", one + object, "lookuphc", lookup);
        by(w, true, "get", one + option, "lookuphc", lookup);
        by(w, true, "getOrElseUpdate", orElse, "lookuphc", lookup);
        by(w, true, "update", two + "V", "inserthc", insert);
        by(w, true, "addOne", "(L" + TUPLE + ";)" + map, "update", two + "V");
        by(w, true, "put", two + option, "insertifhc", insertIf);
        by(w, true, "putIfAbsent", two + option, "insertifhc", insertIf);
        by(w, true, "replace", two + option, "insertifhc", insertIf);
        by(w, true, "replace", three + "Z", "insertifhc", insertIf);
        by(w, true, "remove", one + option, "removehc", delete);
        by(w, true, "remove", two + "Z", "removehc", delete);
        by(w, true, "subtractOne", one + map, "remove", one + option);
        by(w, true, "clear", "()V", "RDCSS_READ_ROOT", node);
        by(w, true, "snapshot", "()" + map, "RDCSS_READ_ROOT", node);
        String snapshot = "()L" + ANY_MAP + ";";
        by(w, true, "readOnlySnapshot", snapshot, "RDCSS_READ_ROOT", node);
        by(w, true, "size", "()I", "readOnlySnapshot", snapshot);
        by(w, true, "isEmpty", "()Z", "readOnlySnapshot", snapshot);
        by(w, true, "iterator", "()L" + iterator + ";", "readOnlySnapshot", snapshot);
        by(w, true, "values", "()L" + iterable + ";", "readOnlySnapshot", snapshot);
        by(w, true, "keySet", "()L" + set + ";", "readOnlySnapshot", snapshot);
        by(w, true, "view", "()L" + view + ";", "readOnlySnapshot", snapshot);
        files.put(TRIE_MAP, end(w));

        ClassWriter companion = type(TRIE_MAP_OBJECT, OBJECT);
        constructor(companion, "()V", OBJECT, "()V");
        String from = "(L" + ITERABLE_ONCE + ";)" + map;
        for (String method :
                new String[] {
                    "empty()" + map, "from" + from, "newBuilder()L" + BUILDER + ";"
                }) {
            int start = method.indexOf('(');
            MethodVisitor mv =
                    begin(companion, method.substring(0, start), method.substring(start));
            make(mv, TRIE_MAP);
            mv.visitInsn(Opcodes.POP);
            endWithNull(mv);
        }
        MethodVisitor apply = begin(companion, "apply", "(L" + SEQ + ";)" + object);
        apply.visitVarInsn(Opcodes.ALOAD, 0);
        apply.visitInsn(Opcodes.ACONST_NULL);
        call(apply, Opcodes.INVOKEVIRTUAL, TRIE_MAP_OBJECT, "from", from);
        finish(apply, Opcodes.ARETURN);
        files.put(TRIE_MAP_OBJECT, end(companion));

        String parts = "scala/collection/Seq";
        files.put(parts, end(trait(parts)));
        ClassWriter walk = type(TRIE_MAP_ITERATOR, OBJECT);
        constructor(walk, "()V", OBJECT, "()V");
        MethodVisitor hasNext = begin(walk, "hasNext", "()Z");
        callReached(hasNext);
        hasNext.visitInsn(Opcodes.ICONST_1);
        finish(hasNext, Opcodes.IRETURN);
        method(walk, Opcodes.ACC_PUBLIC, "next", "()L" + TUPLE + ";");
        MethodVisitor advance = begin(walk, "advance", "()V");
        callReached(advance);
        finish(advance, Opcodes.RETURN);
        method(walk, Opcodes.ACC_PUBLIC, "subdivide", "()L" + parts + ";");
        files.put(TRIE_MAP_ITERATOR, end(walk));
    }

    private static void constructorsOfTrieMap(ClassWriter w) {
        String two = "(L" + HASHING + ";L" + EQUIV + ";)V";
        String all = "(L" + OBJECT + ";L" + UPDATER + ";L" + HASHING + ";L" + EQUIV + ";)V";
        MethodVisitor first = begin(w, "<init>", "()V");
        first.visitVarInsn(Opcodes.ALOAD, 0);
        first.visitInsn(Opcodes.ACONST_NULL);
        first.visitInsn(Opcodes.ACONST_NULL);
        call(first, Opcodes.INVOKESPECIAL, TRIE_MAP, "<init>", two);
        finish(first, Opcodes.RETURN);

        MethodVisitor second = begin(w, "<init>", two);
        second.visitVarInsn(Opcodes.ALOAD, 0);
        second.visitInsn(Opcodes.ACONST_NULL);
        second.visitLdcInsn(Type.getObjectType(TRIE_MAP));
        second.visitLdcInsn(Type.getObjectType(OBJECT));
        second.visitLdcInsn("root");
        call(
                second,
                Opcodes.INVOKESTATIC,
                UPDATER,
                "newUpdater",
                "(Ljava/lang/Class;Ljava/lang/Class;Ljava/lang/String;)L" + UPDATER + ";");
        second.visitVarInsn(Opcodes.ALOAD, 1);
        second.visitVarInsn(Opcodes.ALOAD, 2);
        call(second, Opcodes.INVOKESPECIAL, TRIE_MAP, "<init>", all);
        finish(second, Opcodes.RETURN);

        MethodVisitor last = w.visitMethod(Opcodes.ACC_PRIVATE, "<init>", all, null, null);
        last.visitCode();
        last.visitVarInsn(Opcodes.ALOAD, 0);
        call(last, Opcodes.INVOKESPECIAL, OBJECT, "<init>", "()V");
        callReached(last);
        finish(last, Opcodes.RETURN);
    }

    /**
     * A method of the map that calls another one of the map, with null, 0 and false, and returns
     * nothing or one of these.
     */
    private static void by(
            ClassWriter w,
            boolean isPublic,
            String name,
            String descriptor,
            String called,
            String calledDescriptor) {
        MethodVisitor mv =
                w.visitMethod(
                        isPublic ? Opcodes.ACC_PUBLIC : Opcodes.ACC_PRIVATE,
                        name,
                        descriptor,
                        null,
                        null);
        mv.visitCode();
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        for (Type parameter : Type.getArgumentTypes(calledDescriptor)) {
            pushDefault(mv, parameter);
        }
        boolean toPrivate = called.equals("root") || called.endsWith("hc");
        call(
                mv,
                toPrivate ? Opcodes.INVOKESPECIAL : Opcodes.INVOKEVIRTUAL,
                TRIE_MAP,
                called,
                calledDescriptor);
        if (Type.getReturnType(calledDescriptor).getSize() == 1) {
            mv.visitInsn(Opcodes.POP);
        }
        Type returned = Type.getReturnType(descriptor);
        pushDefault(mv, returned);
        finish(mv, returned.getOpcode(Opcodes.IRETURN));
    }

    private static void pushDefault(MethodVisitor mv, Type type) {
        if (type.getSort() == Type.OBJECT) {
            mv.visitInsn(Opcodes.ACONST_NULL);
        } else if (type.getSort() != Type.VOID) {
            mv.visitInsn(Opcodes.ICONST_0);
        }
    }

    /** The cache makes its lock in the constructor; the method {@code lock} locks its argument. */
    private static byte[] uniquenessCache() {
        String lock = "java/util/concurrent/locks/ReentrantReadWriteLock";
        ClassWriter w = type(UNIQUENESS_CACHE, OBJECT);
        MethodVisitor init = begin(w, "<init>", "()V");
        init.visitVarInsn(Opcodes.ALOAD, 0);
        call(init, Opcodes.INVOKESPECIAL, OBJECT, "<init>", "()V");
        make(init, lock);
        init.visitInsn(Opcodes.POP);
        callReached(init);
        finish(init, Opcodes.RETURN);
        calling(w, lock + "$ReadLock", "lock", "()V");
        return end(w);
    }

    /** The latch with its superclass of the JDK, which the other file for it leaves out. */
    static byte[] latchWithItsSuperclass() {
        ClassWriter w = type(LATCH, QUEUED);
        constructor(w, "()V", QUEUED, "()V");
        return end(w);
    }

    /** The promise with its superclass of the JDK, which the other file for it leaves out. */
    static byte[] promiseWithItsSuperclass() {
        String superclass = "java/util/concurrent/atomic/AtomicReference";
        ClassWriter w = type(PROMISE, superclass);
        constructor(w, "()V", superclass, "()V");
        constructor(w, "(L" + TRY + ";)V", superclass, "()V");
        return end(w);
    }

    /** {@code apply} makes an unfinished promise, {@code successful} a completed one. */
    private static byte[] promises() {
        ClassWriter w = type(PROMISE_OBJECT, OBJECT);
        constructor(w, "()V", OBJECT, "()V");
        MethodVisitor apply = begin(w, "apply", "()L" + OBJECT + ";");
        make(apply, PROMISE);
        apply.visitInsn(Opcodes.POP);
        endWithNull(apply);
        MethodVisitor successful = begin(w, "successful", "(L" + OBJECT + ";)L" + OBJECT + ";");
        successful.visitTypeInsn(Opcodes.NEW, PROMISE);
        successful.visitInsn(Opcodes.DUP);
        successful.visitInsn(Opcodes.ACONST_NULL);
        call(successful, Opcodes.INVOKESPECIAL, PROMISE, "<init>", "(L" + TRY + ";)V");
        successful.visitInsn(Opcodes.POP);
        endWithNull(successful);
        return end(w);
    }

    private static void hooks(Map<String, byte[]> files) {
        ClassWriter hook = type(HOOK, "java/lang/Thread");
        constructor(hook, "()V", "java/lang/Thread", "()V");
        MethodVisitor remove = begin(hook, "remove", "()Z");
        callReached(remove);
        remove.visitInsn(Opcodes.ICONST_1);
        finish(remove, Opcodes.IRETURN);
        files.put(HOOK, end(hook));

        ClassWriter caller = type(HOOK_CALLER, OBJECT);
        constructor(caller, "()V", OBJECT, "()V");
        calling(caller, HOOK, "remove", "()Z");
        files.put(HOOK_CALLER, end(caller));
    }

    /** The variable with the wait of its timed {@code get}, as Scala compiles it. */
    static byte[] variableThatWaits() {
        ClassWriter w = type(SYNC_VAR, OBJECT);
        constructor(w, "()V", OBJECT, "()V");
        MethodVisitor waiting =
                w.visitMethod(Opcodes.ACC_PRIVATE, "waitMeasuringElapsed", "(J)J", null, null);
        waiting.visitCode();
        waiting.visitVarInsn(Opcodes.ALOAD, 0);
        waiting.visitVarInsn(Opcodes.LLOAD, 1);
        call(waiting, Opcodes.INVOKEVIRTUAL, SYNC_VAR, "wait", "(J)V");
        waiting.visitInsn(Opcodes.LCONST_0);
        finish(waiting, Opcodes.LRETURN);
        MethodVisitor get = begin(w, "get", "(J)L" + OPTION + ";");
        get.visitVarInsn(Opcodes.ALOAD, 0);
        get.visitVarInsn(Opcodes.LLOAD, 1);
        call(get, Opcodes.INVOKESPECIAL, SYNC_VAR, "waitMeasuringElapsed", "(J)J");
        get.visitInsn(Opcodes.POP2);
        endWithNull(get);
        return end(w);
    }

    /** Each class has a method with the name of each call that is refused; it makes the call on its argument. */
    private static void callsOfProcesses(Map<String, byte[]> files) {
        ClassWriter starting = type(STARTING_PROCESS, OBJECT);
        constructor(starting, "()V", OBJECT, "()V");
        calling(starting, "java/lang/ProcessBuilder", "start", "()Ljava/lang/Process;");
        files.put(STARTING_PROCESS, end(starting));

        ClassWriter simple = type(SIMPLE_PROCESS, OBJECT);
        constructor(simple, "()V", OBJECT, "()V");
        calling(simple, "java/lang/Process", "waitFor", "()I");
        calling(simple, "java/lang/Thread", "join", "()V");
        files.put(SIMPLE_PROCESS, end(simple));

        for (String name : TAKING_PROCESSES) {
            ClassWriter w = type(name, OBJECT);
            constructor(w, "()V", OBJECT, "()V");
            calling(
                    w,
                    "java/util/concurrent/LinkedBlockingQueue",
                    "take",
                    "()L" + OBJECT + ";");
            files.put(name, end(w));
        }
    }

    private static void calling(ClassWriter w, String owner, String name, String descriptor) {
        MethodVisitor mv = begin(w, name, "(L" + OBJECT + ";)L" + OBJECT + ";");
        mv.visitVarInsn(Opcodes.ALOAD, 1);
        mv.visitTypeInsn(Opcodes.CHECKCAST, owner);
        call(mv, Opcodes.INVOKEVIRTUAL, owner, name, descriptor);
        if (!descriptor.endsWith(")V")) {
            mv.visitInsn(Opcodes.POP);
        }
        endWithNull(mv);
    }

    private static MethodVisitor begin(ClassWriter w, String name, String descriptor) {
        MethodVisitor mv = w.visitMethod(Opcodes.ACC_PUBLIC, name, descriptor, null, null);
        mv.visitCode();
        return mv;
    }

    private static void call(
            MethodVisitor mv, int opcode, String owner, String name, String descriptor) {
        mv.visitMethodInsn(opcode, owner, name, descriptor, false);
    }

    /** Leaves a new object on the stack. */
    private static void make(MethodVisitor mv, String type) {
        mv.visitTypeInsn(Opcodes.NEW, type);
        mv.visitInsn(Opcodes.DUP);
        call(mv, Opcodes.INVOKESPECIAL, type, "<init>", "()V");
    }

    /** Calls {@link #reached}, after what the method has done, and returns null. */
    private static void endWithNull(MethodVisitor mv) {
        callReached(mv);
        mv.visitInsn(Opcodes.ACONST_NULL);
        finish(mv, Opcodes.ARETURN);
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
                    LAMBDAS,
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
