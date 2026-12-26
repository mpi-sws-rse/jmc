package org.mpi_sws.jmc.runtime;

import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Ends a check whose program reaches a call that JMC does not model.
 *
 * <p>The same holds for an event that the strategy cannot handle, for example a message under the
 * strategy trust: see {@link #recorded}.
 *
 * <p>A call that is not modelled would run without the scheduling strategy, and the check would miss
 * executions or report failures that do not exist. The agent puts a call to {@link #refuse} before
 * it. The refusal is recorded and thrown: the exception ends the task, and the record ends the check,
 * because the program can catch the exception, or a future can keep it. The checker asks for the
 * record at the end of every iteration.
 *
 * <p>Outside a check nothing is refused. A thread left over from an earlier iteration is ended.
 *
 * <p>Limits. As the runtime, this serves one check at a time. The check ends with the iteration, so
 * not at all if the program catches the exception and then runs for ever. A class whose static
 * initialiser is refused stays unusable in this JVM, also for a later check.
 */
public final class JmcRefusal {

    /**
     * A refusal. It has no exception that the program can reach and change.
     *
     * @param message the text the check ends with
     * @param event the type of the refused event, or {@code null} for a call
     * @param by who has refused the event, or {@code null} for a call
     */
    private record Refusal(String message, JmcRuntimeEvent.Type event, String by) {}

    /** One check or replay and its first refusal. */
    private static final class Run {
        final AtomicReference<Refusal> refused = new AtomicReference<>();
    }

    /** The running check, or null. */
    private static volatile Run run;

    private JmcRefusal() {}

    /** Called by the checker when a check or a replay starts. */
    public static void begin() {
        run = new Run();
    }

    /** Called by the checker when a check or a replay has ended. */
    public static void end() {
        run = null;
    }

    /**
     * Refuses a call. Nothing is recorded for a task that was told to stop, as in {@link #recorded}.
     *
     * @param name the name of what is not supported
     * @throws JmcUnsupportedFeatureException if a check is running
     */
    public static void refuse(String name) {
        // Read before the test for a thread of an earlier check: the thread then cannot record its
        // refusal in a later check that starts after the test.
        Run current = run;
        if (current == null) {
            return;
        }
        Generation.exitIfLeftover();
        String message = "not supported: " + name;
        if (!JmcRuntime.isToldToStop()) {
            current.refused.compareAndSet(null, new Refusal(message, null, null));
        }
        throw new JmcUnsupportedFeatureException(message);
    }

    /**
     * Records that a strategy refuses an event of the program that it cannot handle. The strategy
     * throws the exception; the record ends the check also if the program catches it. Nothing is
     * recorded for a task that was told to stop: what it does after that is no part of an execution.
     * The next task of its worker counts: in Java a free worker of the pool could run it. Limit: if
     * the pool has no other worker, that task never runs in Java, and its refusal is reported too.
     *
     * @param refusal the exception that the strategy throws
     * @return {@code refusal}
     */
    public static JmcUnsupportedEventException recorded(JmcUnsupportedEventException refusal) {
        Run current = run;
        if (current != null && !JmcRuntime.isToldToStop()) {
            Generation.exitIfLeftover();
            current.refused.compareAndSet(null, new Refusal(refusal.getMessage(), refusal.type(), refusal.by()));
        }
        return refusal;
    }

    /**
     * Records a refusal without an exception: the check ends with it after this iteration, whatever
     * else ends the iteration. For a strategy that finds in a scheduling step that it cannot go on.
     *
     * @param name the name of what is not supported
     */
    public static void record(String name) {
        Run current = run;
        if (current != null) {
            current.refused.compareAndSet(null, new Refusal("not supported: " + name, null, null));
        }
    }

    /**
     * Refuses a wait with a time limit; a limit of 0 is none.
     *
     * @param millis the limit
     * @param name the name of the call
     * @throws JmcUnsupportedFeatureException if there is a limit and a check is running
     */
    public static void refuseIfTimed(long millis, String name) {
        if (millis != 0) {
            refuse(name);
        }
    }

    /**
     * Refuses a call to an interface of {@code java.util.concurrent}, unless it runs code of the
     * program, or of one of JMC's replacements that model the method. A class of the program can
     * inherit the method from a class of {@code java.util.concurrent}; the call is refused then.
     *
     * @param object the object of the call; {@code null} is left to the call
     * @param modelled whether the replacements model the method
     * @param method the name of the method
     * @param descriptor the descriptor of the method
     * @param name the name of the call
     * @throws JmcUnsupportedFeatureException if the call is refused and a check is running
     */
    public static void refuseUnlessOfProgram(
            Object object, boolean modelled, String method, String descriptor, String name) {
        if (run == null || object == null) {
            return;
        }
        Class<?> type = object.getClass();
        Origin origin = ORIGIN.get(type);
        if ((origin == Origin.JDK || origin == Origin.REPLACEMENT && !modelled)
                && !isDeclaredByProgram(type, method, descriptor)) {
            refuse(name);
        }
    }

    /**
     * Refuses an object of a class that JMC replaces, if a library made it. The program would use it
     * as one of the replacement and fail with a {@code ClassCastException}, which only ends the thread.
     *
     * @param object the object, or {@code null}
     * @param replacement JMC's class
     * @param replaced the class that it replaces
     * @param source where the object comes from
     * @return the object
     * @throws JmcUnsupportedFeatureException if the object is of the replaced class only and a check
     *     is running
     */
    public static Object refuseUnlessReplacement(
            Object object, Class<?> replacement, Class<?> replaced, String source) {
        if (replaced.isInstance(object) && !replacement.isInstance(object)) {
            refuse("a " + replaced.getName() + " that JMC did not make, from " + source);
        }
        return object;
    }

    /** Whether the method that an object of the class runs is written in the program. */
    private static boolean isDeclaredByProgram(Class<?> type, String method, String descriptor) {
        if (declaredIn(type) != Origin.PROGRAM) {
            return false;
        }
        try {
            Class<?>[] parameters =
                    MethodType.fromMethodDescriptorString(descriptor, type.getClassLoader())
                            .parameterArray();
            return declaredIn(type.getMethod(method, parameters).getDeclaringClass())
                    == Origin.PROGRAM;
        } catch (NoSuchMethodException | LinkageError | TypeNotPresentException e) {
            // also if a class named in the declaration of some method does not exist
            return false;
        }
    }

    private enum Origin {
        PROGRAM,
        REPLACEMENT,
        JDK
    }

    /** Where the methods come from that a class declares itself. */
    private static Origin declaredIn(Class<?> type) {
        if (type.getName().startsWith("org.mpi_sws.jmc.api.")) {
            return Origin.REPLACEMENT;
        }
        ClassLoader loader = type.getClassLoader();
        return loader == null || loader == ClassLoader.getPlatformClassLoader()
                ? Origin.JDK
                : Origin.PROGRAM;
    }

    /** Where the code of a class comes from: its own, or that of a superclass which it can inherit. */
    private static final ClassValue<Origin> ORIGIN =
            new ClassValue<>() {
                @Override
                protected Origin computeValue(Class<?> type) {
                    Origin own = declaredIn(type);
                    if (own != Origin.PROGRAM) {
                        return own;
                    }
                    Class<?> up = type.getSuperclass();
                    boolean ends =
                            up == null
                                    || up.getClassLoader() == null
                                            && !up.getName().startsWith("java.util.concurrent.");
                    return ends ? Origin.PROGRAM : ORIGIN.get(up);
                }
            };

    /**
     * Returns the first refusal of the running check.
     *
     * @return its message, or {@code null} if there is none
     */
    public static String refused() {
        Run current = run;
        Refusal first = current == null ? null : current.refused.get();
        return first == null ? null : first.message();
    }

    /**
     * Throws the first refusal of the running check, if there is one.
     *
     * @throws JmcUnsupportedFeatureException the refusal
     */
    public static void throwIfRefused() {
        Run current = run;
        Refusal first = current == null ? null : current.refused.get();
        if (first == null) {
            return;
        }
        if (first.event() == null) {
            throw new JmcUnsupportedFeatureException(first.message());
        }
        throw new JmcUnsupportedFeatureException(
                first.message(), new JmcUnsupportedEventException(first.event(), first.by()));
    }
}
