package org.mpi_sws.jmc.runtime;

import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Initializes the static fields of a class at its first use in each execution.
 *
 * <p>Used when the agent manages static initialization. The static initializer that the JVM runs
 * for such a class does nothing; the class has a generated method that stores the initial values
 * into its static fields ({@link JmcClassMetadata#STATIC_RESET_NAME}) and one with the body of
 * the original initializer ({@link JmcClassMetadata#STATIC_INIT_BODY_NAME}). The instrumented
 * code calls {@link #ensure} or {@link #ensureField} before each use that makes the JVM
 * initialize a class: making an object, calling a static method, reading or writing a static
 * field. The first such call in an execution stores the initial values and runs the body, in
 * the calling task, after the same for the superclass. So every execution of a check, and a
 * replay, finds the same values in these fields and initializes a class at the same step.
 *
 * <p>What is not as in Java:
 *
 * <ul>
 *   <li>The body of a class runs in one task. A use of the class by another task while the
 *       body runs is refused, and so is a use after the body was stopped by JMC.
 *   <li>Under the strategy trust, a class with an initializer body that is first used when a
 *       task besides main exists can be used by that one task only; a use by a second task,
 *       also through a subclass, is refused. Nothing orders the initialization before that
 *       second use for the strategy. For this rule a use of a class without an initializer
 *       body asks its superclasses again, so under trust it fails if the initializer of a
 *       superclass has failed, also where Java had initialized the subclass before.
 *   <li>A static method that is native initializes its class in the JVM only: no call
 *       precedes it.
 *   <li>The fields of an interface are final and cannot be set again. An interface with a
 *       field that is not a constant is refused when such a field is used, and when a class is
 *       initialized that inherits a default method from it.
 *   <li>The static initializer of an enum, of an interface and of a class that JMC does not
 *       instrument runs once in the JVM. A use of a class with static fields from inside it
 *       is refused: every execution but the first would lack it.
 *   <li>A static field that is first used through a method handle or variable handle of
 *       {@code java.lang.invoke}, through a method reference to a reflective method, or through
 *       {@code Unsafe} is not initialized by that use: no call precedes it.
 *   <li>The static fields of an enum, of a class with a finalizer and of a class that JMC does
 *       not instrument are not set again; they keep what earlier executions left.
 *   <li>A class or interface in a named module that does not open its package to the runtime
 *       cannot be inspected; a class with static fields, or any interface, that the agent
 *       changed there is refused at its first use.
 *   <li>Only the strategies named in {@link #SUPPORTED} are supported; under another one the
 *       first use of such a class is refused.
 *   <li>Outside a check a class keeps what the last execution left. A class with an initializer
 *       body that no execution has initialized cannot be used outside a check.
 * </ul>
 */
public final class StaticInit {

    /** The strategies under which a class is initialized at its first use. */
    private static final Set<String> SUPPORTED =
            Set.of(
                    "org.mpi_sws.jmc.strategies.RandomSchedulingStrategy",
                    "org.mpi_sws.jmc.strategies.pct.PCTSchedulingStrategy",
                    "org.mpi_sws.jmc.strategies.pct.FairPCTSchedulingStrategy",
                    "org.mpi_sws.jmc.strategies.trust.TrustStrategy");

    /** The strategy under which a class used late belongs to one task. */
    private static final String TRUST = "org.mpi_sws.jmc.strategies.trust.TrustStrategy";

    /** Where the initialization of a class stands in an execution. */
    private enum Phase {
        RUNNING,
        DONE,
        STOPPED,
        FAILED
    }

    /** What the runtime knows about a class. The fields that change are guarded by the object. */
    private static final class State {
        /** The generated method that stores the initial values, or {@code null}. */
        final MethodHandle reset;

        /** The generated method with the body of the initializer, or {@code null}. */
        final MethodHandle body;

        /** Whether the class or one of its superclasses has one of the two methods. */
        final boolean managed;

        /** The execution in which the class was last initialized; -1 if in none. */
        long generation = -1;

        Phase phase;
        Long task;
        Throwable error;

        /** Whether a task besides main existed at the first use. */
        boolean late;

        /**
         * An interface with a field that is not a constant from which the class inherits a
         * default method, or {@code null}.
         */
        final Class<?> refusedInterface;

        State(Class<?> type) {
            this.reset = generated(type, JmcClassMetadata.STATIC_RESET_NAME);
            this.body = generated(type, JmcClassMetadata.STATIC_INIT_BODY_NAME);
            Class<?> parent = type.getSuperclass();
            this.managed =
                    reset != null || body != null || (parent != null && STATES.get(parent).managed);
            Class<?> own = type.isInterface() ? null : markedWithDefault(type);
            this.refusedInterface =
                    own != null || parent == null ? own : STATES.get(parent).refusedInterface;
        }
    }

    private static final ClassValue<State> STATES =
            new ClassValue<>() {
                @Override
                protected State computeValue(Class<?> type) {
                    return new State(type);
                }
            };

    /** Whether a class is an interface that the agent marked. */
    private static final ClassValue<Boolean> MARKED =
            new ClassValue<>() {
                @Override
                protected Boolean computeValue(Class<?> type) {
                    if (!type.isInterface() || ofThePlatform(type)) {
                        return false;
                    }
                    try {
                        MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                                .findStaticGetter(
                                        type, JmcClassMetadata.INTERFACE_MARK, boolean.class);
                        return true;
                    } catch (NoSuchFieldException e) {
                        return false;
                    } catch (IllegalAccessException e) {
                        // A module that is closed to the runtime.
                        if (JmcClassMetadata.lookup(type.getClassLoader(), type.getName())
                                != null) {
                            // The agent changed the interface and may have marked it.
                            throw unusable(type, e);
                        }
                        return false;
                    }
                }
            };

    /** For each class named at an access, the class that declares the static field of a name. */
    private static final ClassValue<Map<String, Class<?>>> DECLARING =
            new ClassValue<>() {
                @Override
                protected Map<String, Class<?>> computeValue(Class<?> type) {
                    return new ConcurrentHashMap<>();
                }
            };

    private StaticInit() {}

    /**
     * Whether a class belongs to the Java platform. The agent gives such a class no generated
     * member, and its members are not open to a lookup.
     */
    private static boolean ofThePlatform(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        return loader == null || loader == ClassLoader.getPlatformClassLoader();
    }

    /**
     * Looks up a generated method of a class by its exact name and type, which neither
     * initializes the class nor loads the classes that its other methods name.
     */
    private static MethodHandle generated(Class<?> type, String name) {
        if (type.isInterface() || type.isArray() || type.isPrimitive() || ofThePlatform(type)) {
            return null;
        }
        JmcClassMetadata record = JmcClassMetadata.lookup(type.getClassLoader(), type.getName());
        boolean recorded =
                record != null
                        && (name.equals(JmcClassMetadata.STATIC_RESET_NAME)
                                ? record.declaresStaticReset()
                                : record.declaresStaticInitBody());
        if (record != null && !recorded) {
            return null;
        }
        MethodHandles.Lookup lookup;
        try {
            lookup = MethodHandles.privateLookupIn(type, MethodHandles.lookup());
        } catch (IllegalAccessException e) {
            if (recorded) {
                throw unusable(type, e);
            }
            // A class in a module that is closed to the runtime is none that the agent changed.
            return null;
        }
        try {
            MethodHandle found = lookup.findStatic(type, name, MethodType.methodType(void.class));
            // The lookup also finds a static method that the class inherits.
            return lookup.revealDirect(found).getDeclaringClass() == type ? found : null;
        } catch (NoSuchMethodException | IllegalArgumentException e) {
            // No such method, or an inherited one of a superclass that the class cannot access
            // by name.
            if (recorded) {
                throw unusable(type, e);
            }
            return null;
        } catch (IllegalAccessException | RuntimeException e) {
            throw unusable(type, e);
        }
    }

    /**
     * Ends the check as not supported for a class whose members the runtime cannot inspect. An
     * exception alone could be caught by the program, or end a thread without failing the check.
     */
    private static RuntimeException unusable(Class<?> type, Throwable cause) {
        refuse(type, "has members that cannot be inspected (" + cause + ")");
        return new IllegalStateException(cause);
    }

    /**
     * Called before an access to a static field. Initializes the class that declares the field,
     * which need not be the class named at the access: a field that a subclass inherits
     * initializes the superclass only.
     *
     * @param owner the class named at the access
     * @param name the name of the field
     */
    public static void ensureField(Class<?> owner, String name) {
        Class<?> declaring =
                DECLARING.get(owner).computeIfAbsent(name, n -> declaring(owner, n));
        ensureDeclared(declaring);
    }

    /** An interface of a class, direct or inherited by an interface, that is refused. */
    private static Class<?> markedWithDefault(Class<?> type) {
        for (Class<?> implemented : type.getInterfaces()) {
            if (MARKED.get(implemented) && hasDefaultMethod(implemented)) {
                return implemented;
            }
            Class<?> found = markedWithDefault(implemented);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static boolean hasDefaultMethod(Class<?> type) {
        try {
            for (Method method : type.getDeclaredMethods()) {
                if (method.isDefault()) {
                    return true;
                }
            }
        } catch (LinkageError e) {
            // A method of the interface names a class that is missing; the others are unknown.
            return true;
        }
        return false;
    }

    /**
     * Called before a read or write of a field by reflection. Initializes the class that
     * declares the field, if the field is static.
     *
     * @param field the field; {@code null} is left to the call that follows
     */
    public static void ensureDeclaring(Field field) {
        if (field != null && Modifier.isStatic(field.getModifiers())) {
            ensureDeclared(field.getDeclaringClass());
            OutsideStatics.read(field);
        }
    }

    /** Before a use of a static field of the class or interface that declares it. */
    private static void ensureDeclared(Class<?> declaring) {
        if (declaring.isInterface()) {
            if (MARKED.get(declaring)) {
                refuse(declaring, "is an interface with a field that is not a constant");
            }
            return;
        }
        ensure(declaring);
    }

    /** Whether the program declared a static field of a class final. */
    private static boolean declaredFinal(Class<?> declaring, String name) {
        JmcClassMetadata metadata =
                JmcClassMetadata.lookup(declaring.getClassLoader(), declaring.getName());
        if (metadata == null) {
            return false;
        }
        // By name: the agent may have changed the type of the field.
        for (JmcClassMetadata.Member member : metadata.getOriginalMembers()) {
            if (!member.method()
                    && member.name().equals(name)
                    && Modifier.isStatic(member.access())
                    && Modifier.isFinal(member.access())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Called before a write of a field by reflection. As {@link #ensureDeclaring}, and refuses
     * the write as Java does if the program declared the field static and final: such a field
     * may have lost the modifier in the class that runs.
     *
     * @param field the field; {@code null} is left to the call that follows
     * @throws IllegalAccessException if the program declared the field static and final
     */
    public static void ensureDeclaringForWrite(Field field) throws IllegalAccessException {
        if (field == null || !Modifier.isStatic(field.getModifiers())) {
            return;
        }
        Class<?> declaring = field.getDeclaringClass();
        ensureDeclared(declaring);
        if (declaredFinal(declaring, field.getName())) {
            throw new IllegalAccessException(
                    "Can not set static final "
                            + field.getType().getName()
                            + " field "
                            + declaring.getName()
                            + "."
                            + field.getName());
        }
        OutsideStatics.written(field);
    }

    /** The static initializers that the JVM runs once and that a thread is inside of. */
    private static final class RunOnce {
        int depth;

        /** Whether the outermost one was announced to the strategy. */
        boolean announced;

        /** The class of the outermost one. */
        Class<?> type;
    }

    private static final ThreadLocal<RunOnce> RUN_ONCE = ThreadLocal.withInitial(RunOnce::new);

    /** Not between two executions of a check: an event of that time would belong to the next one. */
    private static boolean inAnExecution() {
        return JmcRefusal.inACheck() && !JmcRuntime.isOutside();
    }

    /**
     * Called at the beginning of a static initializer that the JVM runs once: that of an
     * interface, an enum, or another class whose static fields JMC does not initialize. Until
     * {@link #exitRunOnce} the calling thread may not use a class that is initialized in every
     * execution: the use would be missing from every later execution.
     *
     * <p>The JVM lets no other thread use the class while the initializer runs, and JMC cannot
     * see that wait. Under the strategies that keep other tasks out of an initialization, the
     * initializer is announced as one. Under trust, which does not, and which expects every
     * execution to report the same events, an event from inside the initializer is refused.
     *
     * @param type the class of the initializer
     */
    public static void enterRunOnce(Class<?> type) {
        RunOnce state = RUN_ONCE.get();
        if (state.depth == 0) {
            state.type = type;
            // Under trust first: the other question ends a left-over thread, and here that would break the class.
            if (!under(TRUST) && inAnExecution()) {
                event(JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT, type);
                state.announced = true;
            }
        }
        state.depth++;
    }

    /**
     * Called at the end of a static initializer that the JVM runs once, also when it ends with
     * an exception. Only the end of the outermost one reports an event, and if that event ends
     * with an exception the initializer calls this method once more; the second call finds no
     * initializer and does nothing.
     */
    public static void exitRunOnce() {
        RunOnce state = RUN_ONCE.get();
        if (state.depth == 0) {
            return;
        }
        state.depth--;
        if (state.depth == 0 && state.announced) {
            state.announced = false;
            if (inAnExecution()) {
                JmcRuntime.updateEvent(
                        new JmcRuntimeEvent.Builder()
                                .type(JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT)
                                .taskId(JmcRuntime.currentTask())
                                .build());
            }
        }
    }

    /**
     * Called before an event is reported. Under trust, refuses an event of a thread that is
     * inside a static initializer that the JVM runs once.
     */
    static void beforeEvent() {
        RunOnce state = RUN_ONCE.get();
        if (state.depth > 0 && inAnExecution() && under(TRUST)) {
            refuse(state.type, "has a static initializer that runs once and reports an event");
        }
    }

    /**
     * Stands for {@code Class.forName} with a loader: looks the class up and, if asked to
     * initialize it, does what a first use does.
     *
     * @param name the name of the class
     * @param initialize whether to initialize the class
     * @param loader the loader
     * @return the class
     * @throws ClassNotFoundException as {@code Class.forName}
     */
    public static Class<?> forName(String name, boolean initialize, ClassLoader loader)
            throws ClassNotFoundException {
        Class<?> type = Class.forName(name, initialize, loader);
        if (initialize) {
            ensure(type);
        }
        return type;
    }

    /**
     * Tells whether a static field gets its initial value again at the first use of its class
     * in each execution: the class has the generated method that stores the initial values,
     * and the field is not final in the class as the agent returned it.
     *
     * <p>For a strategy that must know whether a write to a static field outlives the execution.
     *
     * @param declaring the class that declares the field
     * @param name the name of the field
     * @return whether the field is set again in every execution
     */
    public static boolean setsAgain(Class<?> declaring, String name) {
        if (STATES.get(declaring).reset == null) {
            return false;
        }
        try {
            int modifiers = declaring.getDeclaredField(name).getModifiers();
            return Modifier.isStatic(modifiers) && !Modifier.isFinal(modifiers);
        } catch (NoSuchFieldException | LinkageError e) {
            return false;
        }
    }

    /**
     * Whether every execution stores the default value in the field and runs no initializer body of the
     * class, which could store another one.
     */
    static boolean setsDefaults(Class<?> declaring, String name) {
        return setsAgain(declaring, name) && STATES.get(declaring).body == null;
    }

    /** The class or interface that declares a static field as seen from a class. */
    private static Class<?> declaring(Class<?> owner, String name) {
        for (Class<?> type = owner; type != null; type = type.getSuperclass()) {
            if (declares(type, name)) {
                return type;
            }
            for (Class<?> implemented : type.getInterfaces()) {
                Class<?> found = declaring(implemented, name);
                if (declares(found, name)) {
                    return found;
                }
            }
        }
        return owner;
    }

    private static boolean declares(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            return Modifier.isStatic(field.getModifiers());
        } catch (NoSuchFieldException e) {
            return false;
        } catch (LinkageError e) {
            throw unusable(type, e);
        }
    }

    /**
     * Called before a use that initializes a class. In the first call of an execution for the
     * class, stores the initial values of its static fields and runs the body of its
     * initializer, after the same for its superclass.
     *
     * @param type the class
     * @throws JmcUnsupportedFeatureException if the use is refused; see the class comment
     * @throws ExceptionInInitializerError if the body throws an exception
     * @throws NoClassDefFoundError if the body has failed earlier in this execution
     */
    public static void ensure(Class<?> type) {
        State state = STATES.get(type);
        if (state.refusedInterface != null) {
            refuse(
                    state.refusedInterface,
                    "is an interface with a field that is not a constant");
        }
        if (!state.managed) {
            return;
        }
        // Also between two executions: the next one would take the class for initialized.
        if (JmcRuntime.isOutside()) {
            outsideACheck(type);
            return;
        }
        Generation.exitIfLeftover();
        if (RUN_ONCE.get().depth > 0) {
            refuse(type, "is used by a static initializer that runs once, not in every execution");
        }
        if (state.reset == null && state.body == null) {
            // Nothing of its own to initialize: only its superclasses count.
            ensure(type.getSuperclass());
            return;
        }
        long now = Generation.current();
        Long caller = JmcRuntime.currentTask();
        boolean inherited = false;
        synchronized (state) {
            if (state.generation == now) {
                switch (state.phase) {
                    case DONE:
                        if (state.late && !state.task.equals(caller) && under(TRUST)) {
                            refuse(type, "is first used after a thread was started, by two tasks");
                        }
                        if (state.body != null || !under(TRUST)) {
                            return;
                        }
                        // The rule above is also that of its superclasses, whose initializers
                        // this use would wait for.
                        inherited = true;
                        break;
                    case RUNNING:
                        if (state.task.equals(caller)) {
                            return;
                        }
                        refuse(type, "is used by a task while another task initializes it");
                        return;
                    case STOPPED:
                        refuse(type, "is used after its initializer was stopped");
                        return;
                    default:
                        NoClassDefFoundError error =
                                new NoClassDefFoundError(
                                        "Could not initialize class " + type.getName());
                        error.initCause(state.error);
                        throw error;
                }
            }
            if (!inherited) {
                SchedulingStrategy strategy = JmcRuntime.strategy();
                if (strategy != null && !SUPPORTED.contains(strategy.getClass().getName())) {
                    refuse(type, "is initialized at its first use, not supported by this strategy");
                }
                state.generation = now;
                state.phase = Phase.RUNNING;
                state.task = caller;
                state.error = null;
                // Storing the initial values reports nothing; only a body has events to order.
                state.late = state.body != null && JmcRuntime.taskCount() > 1;
            }
        }
        if (inherited) {
            ensure(type.getSuperclass());
            return;
        }
        initialize(type, state);
    }

    /** Stores the initial values and runs the body, between the events of an initialization. */
    private static void initialize(Class<?> type, State state) {
        boolean bracket = state.body != null;
        boolean end = bracket;
        try {
            if (state.reset != null) {
                state.reset.invokeExact();
            }
            if (bracket) {
                event(JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT, type);
            }
            Class<?> parent = type.getSuperclass();
            if (parent != null) {
                ensure(parent);
            }
            if (bracket) {
                state.body.invokeExact();
            }
            set(state, Phase.DONE, null);
        } catch (Throwable thrown) {
            if (thrown instanceof ThreadExit || thrown instanceof HaltExecutionException) {
                // The execution is over: no further event belongs to it.
                end = false;
                set(state, Phase.STOPPED, null);
                throw sneaky(thrown);
            }
            if (thrown instanceof HaltTaskException
                    || thrown instanceof HaltCheckerException
                    || thrown instanceof JmcUnsupportedFeatureException
                    || thrown instanceof JmcUnsupportedEventException) {
                set(state, Phase.STOPPED, null);
                throw sneaky(thrown);
            }
            Throwable error =
                    thrown instanceof Error ? thrown : new ExceptionInInitializerError(thrown);
            set(state, Phase.FAILED, error);
            throw sneaky(error);
        } finally {
            if (end) {
                event(JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT, type);
            }
        }
    }

    private static void set(State state, Phase phase, Throwable error) {
        synchronized (state) {
            state.phase = phase;
            state.error = error;
        }
    }

    private static void event(JmcRuntimeEvent.Type kind, Class<?> type) {
        JmcRuntime.updateEvent(
                new JmcRuntimeEvent.Builder()
                        .type(kind)
                        .taskId(JmcRuntime.currentTask())
                        .param("class", type.getName())
                        .build());
    }

    private static boolean under(String strategyClass) {
        SchedulingStrategy strategy = JmcRuntime.strategy();
        return strategy != null && strategy.getClass().getName().equals(strategyClass);
    }

    private static void refuse(Class<?> type, String reason) {
        JmcRefusal.refuse("class " + type.getName() + " " + reason);
    }

    /**
     * A use outside a check. A class that an execution has initialized keeps what that execution
     * left, and a class without an initializer body has its initial values from the JVM. Any
     * other class would be used without its initializer having run.
     */
    private static void outsideACheck(Class<?> type) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            State state = STATES.get(current);
            if (!state.managed) {
                return;
            }
            synchronized (state) {
                if (state.body != null && state.generation == -1) {
                    throw new JmcUnsupportedFeatureException(
                            "not supported: class "
                                    + current.getName()
                                    + " has a static initializer and is used outside a check");
                }
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable thrown) throws T {
        throw (T) thrown;
    }
}
