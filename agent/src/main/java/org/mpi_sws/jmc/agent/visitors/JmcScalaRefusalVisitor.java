package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Puts a refusal into the methods of the Scala library that would run or stop a thread outside JMC.
 *
 * <p>It is applied to every class of the library, whether or not the agent instruments it, and changes
 * nothing else in the class. A refusal is at the start of a method, or before a call that waits. These
 * are refused always:
 *
 * <ul>
 *   <li>{@code global} of {@code ExecutionContext} and of {@code ExecutionContext.Implicits}, and the
 *       constructor of the pool's thread factory, which every way to make the pool calls first;
 *   <li>every method that hands work to that pool, for a pool that was made before the check; the
 *       pool inherits most of them, and gets a method that overrides each;
 *   <li>the initialisers of the traits that every parallel collection, every builder of one and every
 *       {@code TaskSupport} extends; for objects made before the check, the methods with which a
 *       collection or builder gets its {@code TaskSupport}, and those that run a task;
 *   <li>the methods that give the default pools of the parallel collections;
 *   <li>the constructor of the Java future that {@code scala.jdk.FutureConverters} makes, and, for one
 *       made before the check, the methods that run on the common pool of the JDK or wait;
 *   <li>{@code remove} of {@code scala.ref.ReferenceQueue}, which waits for the garbage collector;
 *   <li>the start of a process by {@code scala.sys.process}, which always makes a thread too, and the
 *       constructors of its threads; for a process made before the check, the calls that wait for it or
 *       for its threads. The process can wait for a thread that JMC does not let run, so the check
 *       could hang. These calls are refused for the process's own threads too; other waits, which only
 *       such a thread makes, are left. If the library is instrumented, some forms (pipes, {@code
 *       lazyLines}) are refused earlier, before there is a process or a thread: at the constructor of
 *       their queue, as a class of {@code java.util.concurrent}.
 * </ul>
 *
 * <p>These are refused only if the agent does not instrument the class, as by default, since JMC then
 * does not see the wait:
 *
 * <ul>
 *   <li>{@code Await.result} and {@code Await.ready}, also if one of the classes in which they wait is
 *       not instrumented;
 *   <li>the waits of a future, for a caller that does not use {@code Await}: {@code ready} and {@code
 *       result} of the library's promise, also if it is completed; the constructor of the latch on
 *       which an unfinished one waits, if only the latch is not instrumented (in Scala 2.13.16 the
 *       promise that makes it is refused just before, by {@link JmcUnmodelledVisitor}, since the
 *       latch extends a class of {@code java.util.concurrent}); and the calls that park in {@code
 *       Future.never};
 *   <li>the methods of {@code SyncVar}, {@code Channel} and {@code SyncChannel} that wait.
 * </ul>
 *
 * <p>{@code TrieMap} is refused only if the agent does not instrument it or one of the classes of its
 * nodes that hold the shared state, since JMC then does not see all operations on it: its
 * constructors, the method with which every operation on its content first reads the root, and, for an
 * iterator made before the check, the methods that read from the map. The text does not name the
 * options: an instrumented {@code TrieMap} is refused too when it is made, changed, iterated or
 * measured ({@code size}, snapshots), since it uses atomic field updaters; a lookup in one made before
 * the check is not, and JMC sees it. Never refused are the methods that do not read the content, such
 * as {@code isReadOnly}, and {@code knownSize} of a map that is not a read-only snapshot.
 *
 * <p>Outside a check nothing is refused.
 *
 * <p>The names are those of Scala 2.13. Scala 2.11 and 2.12 build these classes differently, and there
 * some of the refusals can be missing. Scala 3 has not been looked at.
 */
public final class JmcScalaRefusalVisitor extends ClassVisitor {

    private static final String IMPLEMENTATION = "scala/concurrent/impl/ExecutionContextImpl$";

    private static final String POOL = "java/util/concurrent/ForkJoinPool";

    /** The types in which a pool is given its work. */
    private static final Set<Class<?>> WORK =
            Set.of(Runnable.class, Callable.class, ForkJoinTask.class, Collection.class);

    /** The methods that hand work to a pool, as the JDK that runs the program has them. */
    private static final List<Method> SUBMITTING =
            Arrays.stream(ForkJoinPool.class.getMethods())
                    .filter(JmcScalaRefusalVisitor::takesWork)
                    .toList();

    private static final String THREADS =
            "the thread pool of scala.concurrent.ExecutionContext.global";

    private static final String PARALLEL = "parallel collections (.par, scala.collection.parallel)";

    private static final String FUTURE =
            "a Java future made from a Scala future (asJava, scala.jdk.FutureConverters)";

    private static final String PROCESS = "scala/sys/process/ProcessImpl$";

    private static final String PROCESSES = "the threads of scala.sys.process";

    private static final String PROCESS_WAIT = "a wait in scala.sys.process";

    /** The prefix of all names in the library, with dots. */
    private static final String LIBRARY = "scala.";

    private static final String WHOLE_LIBRARY = "the Scala library";

    /** Names both options, since either can leave the library out. */
    private static final String OPTIONS =
            " (see the agent options scalaLibrary and excludedPackages)";

    private static final String AWAIT = "scala/concurrent/Await";

    private static final String PROMISE = "scala/concurrent/impl/Promise$DefaultPromise";

    private static final String LATCH = "scala/concurrent/impl/CompletionLatch";

    private static final String NEVER = "scala/concurrent/Future$never$";

    private static final String TRIE_MAP = "scala/collection/concurrent/TrieMap";

    /** The map, and its nodes with a field that threads share. */
    private static final List<String> TRIE_MAP_STATE =
            List.of(
                    TRIE_MAP,
                    "scala/collection/concurrent/INodeBase",
                    "scala/collection/concurrent/INode",
                    "scala/collection/concurrent/MainNode");

    private static final String TAKE = "java/util/concurrent/LinkedBlockingQueue.take";

    private static final String WAIT_FOR = "java/lang/Process.waitFor";

    private static final String JOIN = "java/lang/Thread.join";

    private static final String PARK = "java/util/concurrent/locks/LockSupport.park";

    /**
     * What is always refused, by the internal name of the class and the name of the method. Of an
     * object, such as {@code ExecutionContext$}, the static methods for Java code call these. A name
     * with a class in front is that of a method that the class calls.
     */
    private static final Map<String, Map<String, String>> REFUSED =
            Map.ofEntries(
                    entry(
                            "scala/concurrent/ExecutionContext$",
                            "scala.concurrent.ExecutionContext.global",
                            "global"),
                    entry(
                            "scala/concurrent/ExecutionContext$Implicits$",
                            "scala.concurrent.ExecutionContext.Implicits.global",
                            "global"),
                    entry(IMPLEMENTATION + "DefaultThreadFactory", THREADS, "<init>"),
                    entry(
                            "scala/collection/parallel/ParIterableLike",
                            PARALLEL,
                            "$init$",
                            "tasksupport"),
                    entry(
                            "scala/collection/parallel/Combiner",
                            PARALLEL,
                            "$init$",
                            "combinerTaskSupport"),
                    entry("scala/collection/parallel/Tasks", PARALLEL, "$init$"),
                    entry(
                            "scala/collection/parallel/ForkJoinTasks",
                            PARALLEL,
                            "execute",
                            "executeAndWaitResult"),
                    entry(
                            "scala/collection/parallel/FutureTasks",
                            PARALLEL,
                            "execute",
                            "executeAndWaitResult"),
                    entry(
                            "scala/collection/parallel/ForkJoinTasks$",
                            "scala.collection.parallel.ForkJoinTasks.defaultForkJoinPool",
                            "defaultForkJoinPool"),
                    entry(
                            "scala/collection/parallel/FutureThreadPoolTasks$",
                            "scala.collection.parallel.FutureThreadPoolTasks.defaultThreadPool",
                            "defaultThreadPool"),
                    entry(
                            "scala/concurrent/impl/FutureConvertersImpl$CF",
                            FUTURE,
                            "<init>",
                            "thenApply",
                            "thenAccept",
                            "thenRun",
                            "thenCombine",
                            "thenAcceptBoth",
                            "runAfterBoth",
                            "applyToEither",
                            "acceptEither",
                            "runAfterEither",
                            "thenCompose",
                            "whenComplete",
                            "handle",
                            "exceptionally",
                            "get"),
                    waits("scala/ref/ReferenceQueue", "remove"),
                    entry(
                            "scala/sys/process/ProcessBuilderImpl$Simple",
                            PROCESSES,
                            "java/lang/ProcessBuilder.start"),
                    entry(PROCESS + "Spawn$$anon$1", PROCESSES, "<init>"),
                    entry(PROCESS + "PipeThread", PROCESSES, "<init>"),
                    entry(PROCESS + "SimpleProcess", PROCESS_WAIT, WAIT_FOR, JOIN),
                    entry(PROCESS + "ThreadProcess", PROCESS_WAIT, TAKE),
                    entry(PROCESS + "Future$", PROCESS_WAIT, TAKE),
                    entry("scala/sys/process/BasicIO$LazilyListed$", PROCESS_WAIT, TAKE),
                    entry("scala/sys/process/BasicIO$Streamed$", PROCESS_WAIT, TAKE));

    /**
     * What is refused if the class is not instrumented, named as above; else JMC sees the wait or the
     * operation.
     */
    private static final Map<String, Map<String, String>> REFUSED_OUTSIDE =
            Map.ofEntries(
                    waits(AWAIT, "result", "ready"),
                    waits(AWAIT + "$", "result", "ready"),
                    entry(PROMISE, "a wait for a scala.concurrent.Future", "ready", "result"),
                    entry(LATCH, "a wait for a scala.concurrent.Future", "<init>"),
                    entry(NEVER, "a wait for scala.concurrent.Future.never", PARK, PARK + "Nanos"),
                    waits("scala/concurrent/SyncVar", "get", "take", "put"),
                    waits("scala/concurrent/Channel", "read"),
                    waits("scala/concurrent/SyncChannel", "read", "write"),
                    entry(TRIE_MAP, shown(TRIE_MAP), "<init>", "RDCSS_READ_ROOT"),
                    entry(
                            TRIE_MAP + "Iterator",
                            shown(TRIE_MAP),
                            "hasNext",
                            "next",
                            "subdivide"));

    private final Map<String, String> refused;
    private final boolean isPool;
    private final Set<String> declared = new HashSet<>();

    private JmcScalaRefusalVisitor(
            ClassVisitor cv, Map<String, String> refused, boolean isPool) {
        super(Opcodes.ASM9, cv);
        this.refused = refused;
        this.isPool = isPool;
    }

    /**
     * Adds the refusals to a class of the Scala library.
     *
     * @param classFile the class file
     * @param instrumented whether the agent instruments the class with a given name (with dots)
     * @return the class file with the refusals, or {@code classFile} itself if the class has none
     */
    public static byte[] transform(byte[] classFile, Predicate<String> instrumented) {
        ClassReader reader = new ClassReader(classFile);
        String name = reader.getClassName();
        Map<String, String> refused = refused(name, instrumented);
        boolean isPool = name.startsWith(IMPLEMENTATION) && POOL.equals(reader.getSuperName());
        if (refused.isEmpty() && !isPool) {
            return classFile;
        }
        // The added code has no jumps, so the stack frames stay as they are.
        ClassWriter writer = new ClassWriter(reader, ClassWriter.COMPUTE_MAXS);
        reader.accept(new JmcScalaRefusalVisitor(writer, refused, isPool), 0);
        return writer.toByteArray();
    }

    private static Map.Entry<String, Map<String, String>> entry(
            String type, String what, String... methods) {
        return Map.entry(
                type,
                Arrays.stream(methods).collect(Collectors.toMap(method -> method, method -> what)));
    }

    /** For methods that wait, each refused with its own name. */
    private static Map.Entry<String, Map<String, String>> waits(String type, String... methods) {
        String shown = shown(type) + ".";
        return Map.entry(
                type,
                Arrays.stream(methods)
                        .collect(Collectors.toMap(method -> method, method -> shown + method)));
    }

    /** The name in Scala code, for example {@code scala.concurrent.Future.never}. */
    private static String shown(String type) {
        String name = type.endsWith("$") ? type.substring(0, type.length() - 1) : type;
        return name.replace('$', '.').replace('/', '.');
    }

    /** What is refused in a class, by the name of the method. */
    private static Map<String, String> refused(String type, Predicate<String> instrumented) {
        Map<String, String> outside = REFUSED_OUTSIDE.get(type);
        if (outside == null) {
            return REFUSED.getOrDefault(type, Map.of());
        }
        if (type.startsWith(TRIE_MAP)) {
            // The options are not named: an instrumented map is refused too.
            boolean isSeen =
                    TRIE_MAP_STATE.stream().allMatch(name -> instrumented.test(shown(name)));
            return isSeen ? Map.of() : outside;
        }
        String missing = notInstrumented(type, instrumented);
        if (missing == null) {
            return Map.of();
        }
        String when =
                " when "
                        + missing
                        + " is not instrumented"
                        + (missing.equals(WHOLE_LIBRARY) ? OPTIONS : "");
        return outside.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue() + when));
    }

    /**
     * What has to be instrumented for the methods of the class and is not, or null. It is the class
     * that is left out, or the library if that is left out as a whole. The bare prefix {@code scala.}
     * tells: it is in scope only if the library is on, and only an exclusion of all of it covers it.
     */
    private static String notInstrumented(String type, Predicate<String> instrumented) {
        boolean isAwait = type.equals(AWAIT) || type.equals(AWAIT + "$");
        Stream<String> needed =
                isAwait ? Stream.of(type, LATCH, NEVER, PROMISE) : Stream.of(type);
        return needed.filter(name -> !instrumented.test(name.replace('/', '.')))
                .map(name -> instrumented.test(LIBRARY) ? shown(name) : WHOLE_LIBRARY)
                .findFirst()
                .orElse(null);
    }

    /** Not for a bridge: it calls the method that is overridden. */
    private static boolean takesWork(Method method) {
        return !method.isBridge()
                && (method.getModifiers() & (Modifier.STATIC | Modifier.FINAL)) == 0
                && Arrays.stream(method.getParameterTypes()).anyMatch(WORK::contains);
    }

    private static boolean isSubmitting(String name, String descriptor) {
        return SUBMITTING.stream()
                .anyMatch(
                        method ->
                                method.getName().equals(name)
                                        && Type.getMethodDescriptor(method).equals(descriptor));
    }

    @Override
    public MethodVisitor visitMethod(
            int access, String name, String descriptor, String signature, String[] exceptions) {
        MethodVisitor mv = super.visitMethod(access, name, descriptor, signature, exceptions);
        declared.add(name + descriptor);
        String what = isPool && isSubmitting(name, descriptor) ? THREADS : refused.get(name);
        return new MethodVisitor(Opcodes.ASM9, mv) {
            @Override
            public void visitCode() {
                super.visitCode();
                if (what != null) {
                    JmcUnmodelledVisitor.refuse(mv, what);
                }
            }

            @Override
            public void visitMethodInsn(
                    int opcode, String owner, String name, String descriptor, boolean itf) {
                String wait = refused.get(owner + "." + name);
                if (wait != null) {
                    JmcUnmodelledVisitor.refuse(mv, wait);
                }
                super.visitMethodInsn(opcode, owner, name, descriptor, itf);
            }
        };
    }

    @Override
    public void visitEnd() {
        if (isPool) {
            for (Method method : SUBMITTING) {
                String descriptor = Type.getMethodDescriptor(method);
                if (!declared.contains(method.getName() + descriptor)) {
                    overrideRefusing(method.getName(), descriptor);
                }
            }
        }
        super.visitEnd();
    }

    /** Overrides a method of the pool; without a check it does what it did before. */
    private void overrideRefusing(String name, String descriptor) {
        MethodVisitor mv = super.visitMethod(Opcodes.ACC_PUBLIC, name, descriptor, null, null);
        mv.visitCode();
        JmcUnmodelledVisitor.refuse(mv, THREADS);
        mv.visitVarInsn(Opcodes.ALOAD, 0);
        JmcUnmodelledVisitor.loadArguments(mv, descriptor, 1);
        mv.visitMethodInsn(Opcodes.INVOKESPECIAL, POOL, name, descriptor, false);
        JmcUnmodelledVisitor.end(mv, descriptor);
    }
}
