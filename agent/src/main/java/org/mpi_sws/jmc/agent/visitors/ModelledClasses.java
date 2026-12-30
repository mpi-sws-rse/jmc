package org.mpi_sws.jmc.agent.visitors;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Which classes and methods of {@code java.util.concurrent} a checked program may use, and which
 * methods of {@code java.util.Vector} and {@code java.util.Stack}. This is the one place that lists them; everything that is not listed is refused (see {@link
 * JmcUnmodelledVisitor}). So are the calls that depend on the garbage collector: taking a reference from
 * a {@code ReferenceQueue}, and giving a {@code Cleaner} an action; and {@code clear} and {@code enqueue} of
 * a reference, which are no events; and giving a {@code java.util.Timer} a task, which a thread of the JDK
 * would run; and a parallel stream.
 *
 * <p>A class for which the agent writes another class name into the program, such as {@code
 * JmcAtomicInteger} for {@code AtomicInteger}, is not listed: its JDK name does not occur in the
 * program any more. What is refused of it is what the replacement does not declare.
 */
final class ModelledClasses {

    /** The package that is refused if nothing else is known. */
    private static final String CONCURRENT = "java/util/concurrent/";

    /** The package of JMC's replacements. */
    private static final String REPLACEMENTS = "org/mpi_sws/jmc/api/util/concurrent/";

    private static final String VECTOR = "java/util/Vector";

    private static final String STACK = "java/util/Stack";

    /**
     * Without shared state of their own, or interfaces whose instances are JMC's replacements or
     * classes of the program.
     */
    private static final Set<String> ALLOWED =
            Set.of(
                    "java/util/concurrent/TimeUnit",
                    "java/util/concurrent/Callable",
                    "java/util/concurrent/Delayed",
                    "java/util/concurrent/ThreadFactory",
                    "java/util/concurrent/RejectedExecutionHandler",
                    "java/util/concurrent/Executor",
                    "java/util/concurrent/ExecutorService",
                    "java/util/concurrent/ScheduledExecutorService",
                    "java/util/concurrent/Future",
                    "java/util/concurrent/RunnableFuture",
                    "java/util/concurrent/ScheduledFuture",
                    "java/util/concurrent/RunnableScheduledFuture",
                    "java/util/concurrent/BrokenBarrierException",
                    "java/util/concurrent/CancellationException",
                    "java/util/concurrent/CompletionException",
                    "java/util/concurrent/ExecutionException",
                    "java/util/concurrent/RejectedExecutionException",
                    "java/util/concurrent/TimeoutException");

    /**
     * Classes whose name stays in the program while the objects are of a subclass that JMC
     * provides. Allowed is what the subclass overrides.
     */
    private static final Map<String, String> SUBCLASSED =
            Map.of(
                    "java/util/concurrent/ThreadPoolExecutor",
                    REPLACEMENTS + "JmcExecutorService",
                    "java/util/concurrent/ScheduledThreadPoolExecutor",
                    REPLACEMENTS + "JmcScheduledExecutorService",
                    CONCURRENT + "CopyOnWriteArrayList", REPLACEMENTS + "JmcCopyOnWriteArrayList",
                    CONCURRENT + "ConcurrentSkipListMap", REPLACEMENTS + "JmcConcurrentSkipListMap",
                    CONCURRENT + "locks/ReentrantReadWriteLock",
                            REPLACEMENTS + "JmcReentrantReadWriteLock",
                    CONCURRENT + "locks/ReentrantReadWriteLock$ReadLock",
                            REPLACEMENTS + "JmcReentrantReadWriteLock$ReadLock",
                    CONCURRENT + "locks/ReentrantReadWriteLock$WriteLock",
                            REPLACEMENTS + "JmcReentrantReadWriteLock$WriteLock",
                    VECTOR, REPLACEMENTS + "JmcVector",
                    STACK, REPLACEMENTS + "JmcStack");

    /**
     * The replacements whose objects the program uses through an interface. If there are several for
     * one interface, each has to model or refuse by itself what the one named here declares.
     */
    private static final Map<String, String> IMPLEMENTED =
            Map.ofEntries(
                    Map.entry(CONCURRENT + "Executor", REPLACEMENTS + "JmcExecutorService"),
                    Map.entry(CONCURRENT + "ExecutorService", REPLACEMENTS + "JmcExecutorService"),
                    Map.entry(
                            CONCURRENT + "ScheduledExecutorService",
                            REPLACEMENTS + "JmcScheduledExecutorService"),
                    Map.entry(CONCURRENT + "Future", REPLACEMENTS + "JmcFuture"),
                    Map.entry(CONCURRENT + "ScheduledFuture", REPLACEMENTS + "JmcScheduledFuture"),
                    Map.entry(
                            CONCURRENT + "CompletionStage",
                            REPLACEMENTS + "JmcCompletableFuture"),
                    Map.entry(
                            CONCURRENT + "ConcurrentMap",
                            REPLACEMENTS + "JmcConcurrentSkipListMap"),
                    Map.entry(
                            CONCURRENT + "ConcurrentNavigableMap",
                            REPLACEMENTS + "JmcConcurrentSkipListMap"),
                    Map.entry(
                            CONCURRENT + "locks/ReadWriteLock",
                            REPLACEMENTS + "JmcReentrantReadWriteLock"),
                    Map.entry(
                            CONCURRENT + "locks/Lock",
                            REPLACEMENTS + "JmcReentrantReadWriteLock$ReadLock"),
                    Map.entry(CONCURRENT + "locks/Condition", REPLACEMENTS + "JmcCondition"));

    private static final String TIMED_LOCK = "tryLock(JLjava/util/concurrent/TimeUnit;)Z";

    /** JDK names of replacements that are not called Jmc followed by the JDK's name. */
    private static final Map<String, String> JDK_NAMES =
            Map.of(
                    REPLACEMENTS + "JmcExecutorService", "java/util/concurrent/ThreadPoolExecutor",
                    REPLACEMENTS + "JmcScheduledExecutorService",
                            "java/util/concurrent/ScheduledThreadPoolExecutor",
                    REPLACEMENTS + "JmcReentrantLock", "java/util/concurrent/locks/ReentrantLock",
                    REPLACEMENTS + "JmcReentrantReadWriteLock",
                            "java/util/concurrent/locks/ReentrantReadWriteLock",
                    REPLACEMENTS + "JmcThread", "java/lang/Thread",
                    REPLACEMENTS + "JmcVector", VECTOR,
                    REPLACEMENTS + "JmcStack", STACK);

    /** The classes whose {@code clear} and {@code enqueue} change what {@code get} returns. */
    private static final Set<String> REFERENCES =
            Set.of(
                    "java/lang/ref/Reference",
                    "java/lang/ref/WeakReference",
                    "java/lang/ref/SoftReference",
                    "java/lang/ref/PhantomReference",
                    // of Scala's library, around one of these
                    "scala/ref/Reference",
                    "scala/ref/WeakReference",
                    "scala/ref/SoftReference",
                    "scala/ref/PhantomReference");

    /** What a class file declares; the replacements and their superclasses only. */
    private record Declared(
            String superName,
            String[] interfaces,
            Set<String> methods,
            Set<String> instance) {}

    /** A method without its class. */
    record Method(String name, String descriptor) {}

    private static final Map<String, Optional<Declared>> DECLARED = new ConcurrentHashMap<>();

    private ModelledClasses() {}

    /**
     * Whether JMC models a method as it is called after all rewriting. For an interface the answer is
     * that for a replacement which implements it (see {@link #dependsOnObject}).
     *
     * @param owner the internal name of the class named by the call
     * @param name the method name
     * @param descriptor the method descriptor
     * @param special whether it is a constructor call or a call of a superclass's method
     * @return false if the call has to be refused
     */
    static boolean isModelled(String owner, String name, String descriptor, boolean special) {
        String method = name + descriptor;
        if (owner.equals("java/lang/ref/ReferenceQueue") || owner.equals("scala/ref/ReferenceQueue")) {
            // depends on the garbage collector, and on Reference.enqueue(), which is no event
            return !name.equals("remove") && !name.equals("poll");
        }
        if (REFERENCES.contains(owner)) {
            // no events, although another thread can see the change with get()
            return !method.equals("clear()V") && !method.equals("enqueue()Z");
        }
        if (isParallel(owner, name, descriptor)) {
            return false;
        }
        if (owner.startsWith("scala/ref/ReferenceWrapper")) {
            // the bodies of the trait, which a class that mixes it in calls: clear$ and, before 2.12, $class
            return !name.startsWith("clear") && !name.startsWith("enqueue");
        }
        if (owner.equals("java/lang/ref/Cleaner")) {
            // the action runs on a thread of the JDK, outside the schedule
            return !name.equals("register")
                    && !(name.equals("create") && descriptor.startsWith("(Ljava/util/concurrent/ThreadFactory;"));
        }
        if (owner.equals("java/util/Timer")) {
            // the task runs on a thread of the JDK, outside the schedule
            return !name.equals("schedule") && !name.equals("scheduleAtFixedRate");
        }
        if (owner.startsWith(REPLACEMENTS)) {
            return !method.equals(TIMED_LOCK) && isDeclared(owner, method);
        }
        if (owner.equals(CONCURRENT + "TimeUnit")) {
            // sleep excludes no order of events, so the check loses nothing by it
            return !name.equals("timedWait") && !name.equals("timedJoin");
        }
        String implementation = IMPLEMENTED.get(owner);
        if (implementation != null) {
            return isDeclared(implementation, method);
        }
        if (!isRefusedByDefault(owner) || ALLOWED.contains(owner)) {
            return true;
        }
        String subclass = SUBCLASSED.get(owner);
        // a constructor or superclass call that still names the JDK's class runs the JDK's code
        return subclass != null && !special && isDeclared(subclass, method);
    }

    /** Whether the methods of a class of the JDK are refused, except those that are listed. */
    private static boolean isRefusedByDefault(String type) {
        return type.startsWith(CONCURRENT) || type.equals(VECTOR) || type.equals(STACK);
    }

    /**
     * Whether a class is {@code java.util.Vector}, {@code java.util.Stack} or a replacement of one. The
     * elements of a replacement are not in the protected fields that a subclass inherits.
     */
    static boolean isVector(String type) {
        return switch (type) {
            case VECTOR, STACK, REPLACEMENTS + "JmcVector", REPLACEMENTS + "JmcStack" -> true;
            default -> false;
        };
    }

    /**
     * Whether a call lets the threads of the common pool, outside the schedule, run functions of the
     * program: it makes a stream parallel, or is one of the methods of {@code Arrays} that do so.
     */
    private static boolean isParallel(String owner, String name, String descriptor) {
        if (owner.equals("java/util/Arrays")) {
            return name.equals("parallelSetAll")
                    || name.equals("parallelPrefix")
                    // of objects: compareTo or a comparator
                    || name.equals("parallelSort") && descriptor.startsWith("([Ljava/lang/");
        }
        return name.equals("parallelStream") && descriptor.equals("()Ljava/util/stream/Stream;")
                || name.equals("parallel")
                        && owner.startsWith("java/util/stream/")
                        && descriptor.startsWith("()");
    }

    /**
     * Whether a call to an interface is modelled depends on the class of the object: it can be one of
     * the JDK, a replacement, or one of the program. A {@code Callable} is always a task.
     *
     * @param owner the internal name of the interface
     * @return whether the object has to be looked at
     */
    static boolean dependsOnObject(String owner) {
        return owner.startsWith(CONCURRENT) && !owner.equals(CONCURRENT + "Callable");
    }

    /**
     * Whether a call that names a class of the JDK can meet an object of that class, made by code
     * that is not transformed, in place of one of JMC's subclass.
     *
     * @param owner the internal name of the class
     * @return whether the object has to be looked at
     */
    static boolean canBeOfTheJdk(String owner) {
        return SUBCLASSED.containsKey(owner);
    }

    /** Whether a class of the JDK has threads, or shared state that JMC would have to see. */
    static boolean isUncontrolled(String type) {
        return type.equals("java/lang/Thread")
                || isRefusedByDefault(type) && !ALLOWED.contains(type);
    }

    /**
     * The methods that a class would inherit from the class of the JDK in whose place it extends a
     * replacement, and that JMC does not model. None for the thread pools: their replacements extend
     * the classes of the JDK, whose code calls such methods itself. Also the methods of a reference, a
     * {@code ReferenceQueue} or a {@code Timer} that JMC refuses; the garbage collector does not call them.
     *
     * @param superName the internal name of the superclass of a class
     * @return the methods; none if it is neither a replacement nor one of these classes
     */
    static List<Method> unmodelledMethods(String superName) {
        List<Method> methods = new ArrayList<>();
        if (superName != null && REFERENCES.contains(superName)) {
            return List.of(new Method("clear", "()V"), new Method("enqueue", "()Z"));
        }
        if ("java/util/Timer".equals(superName)) {
            return List.of(
                    new Method("schedule", "(Ljava/util/TimerTask;J)V"),
                    new Method("schedule", "(Ljava/util/TimerTask;Ljava/util/Date;)V"),
                    new Method("schedule", "(Ljava/util/TimerTask;JJ)V"),
                    new Method("schedule", "(Ljava/util/TimerTask;Ljava/util/Date;J)V"),
                    new Method("scheduleAtFixedRate", "(Ljava/util/TimerTask;JJ)V"),
                    new Method("scheduleAtFixedRate", "(Ljava/util/TimerTask;Ljava/util/Date;J)V"));
        }
        if ("scala/ref/ReferenceQueue".equals(superName)) {
            return List.of(
                    new Method("poll", "()Lscala/Option;"),
                    new Method("remove", "()Lscala/Option;"),
                    new Method("remove", "(J)Lscala/Option;"));
        }
        if ("java/lang/ref/ReferenceQueue".equals(superName)) {
            return List.of(
                    new Method("poll", "()Ljava/lang/ref/Reference;"),
                    new Method("remove", "()Ljava/lang/ref/Reference;"),
                    new Method("remove", "(J)Ljava/lang/ref/Reference;"));
        }
        if (superName == null || !superName.startsWith(REPLACEMENTS)) {
            return methods;
        }
        String jdk = jdkName(superName).replace('.', '/');
        Optional<Declared> replacement =
                DECLARED.computeIfAbsent(superName, ModelledClasses::read);
        if (replacement.isEmpty() || replacement.get().superName().startsWith(CONCURRENT)) {
            return methods;
        }
        while (jdk.startsWith(CONCURRENT)) {
            Optional<Declared> known = DECLARED.computeIfAbsent(jdk, ModelledClasses::read);
            if (known.isEmpty()) {
                break;
            }
            for (String method : known.get().instance()) {
                int end = method.indexOf('(');
                Method m = new Method(method.substring(0, end), method.substring(end));
                if (!isModelled(superName, m.name(), m.descriptor(), false)
                        && !methods.contains(m)) {
                    methods.add(m);
                }
            }
            jdk = known.get().superName();
        }
        return methods;
    }

    /**
     * The name of a class as the program knows it.
     *
     * @param owner an internal name, possibly of a replacement
     * @return the name of the JDK's class, with dots
     */
    static String jdkName(String owner) {
        String name = JDK_NAMES.get(owner);
        if (name == null && owner.startsWith(REPLACEMENTS + "Jmc")) {
            String simple = owner.substring((REPLACEMENTS + "Jmc").length());
            name = CONCURRENT + (simple.startsWith("Atomic") ? "atomic/" : "") + simple;
        }
        return (name == null ? owner : name).replace('/', '.');
    }

    /**
     * Whether a replacement has a method that JMC models: its own, or an inherited one that is not
     * the code of a class of the JDK that is replaced or refused.
     */
    private static boolean isDeclared(String type, String method) {
        String t = type;
        while (t != null) {
            Optional<Declared> known = DECLARED.computeIfAbsent(t, ModelledClasses::read);
            if (known.isEmpty()) {
                return false;
            }
            Declared c = known.get();
            if (c.methods().contains(method)) {
                return !isRefusedByDefault(t) || ALLOWED.contains(t);
            }
            if (method.startsWith("<init>")) {
                return false;
            }
            t = c.superName();
        }
        // a method of an interface that no class above implements
        for (t = type; t != null; t = DECLARED.get(t).get().superName()) {
            for (String i : DECLARED.computeIfAbsent(t, ModelledClasses::read).get().interfaces()) {
                if (isDeclared(i, method)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Optional<Declared> read(String type) {
        ClassLoader own = ModelledClasses.class.getClassLoader();
        try (InputStream in =
                own == null
                        ? ClassLoader.getSystemResourceAsStream(type + ".class")
                        : own.getResourceAsStream(type + ".class")) {
            if (in == null) {
                return Optional.empty();
            }
            ClassReader reader = new ClassReader(in);
            Set<String> methods = new HashSet<>();
            Set<String> instance = new TreeSet<>();
            reader.accept(
                    new ClassVisitor(Opcodes.ASM9) {
                        @Override
                        public MethodVisitor visitMethod(
                                int access,
                                String name,
                                String descriptor,
                                String signature,
                                String[] exceptions) {
                            methods.add(name + descriptor);
                            if ((access & (Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED)) != 0
                                    && (access & Opcodes.ACC_STATIC) == 0
                                    && !name.startsWith("<")) {
                                instance.add(name + descriptor);
                            }
                            return null;
                        }
                    },
                    ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            return Optional.of(
                    new Declared(
                            reader.getSuperName(),
                            reader.getInterfaces(),
                            methods,
                            instance));
        } catch (IOException e) {
            return Optional.empty();
        }
    }
}
