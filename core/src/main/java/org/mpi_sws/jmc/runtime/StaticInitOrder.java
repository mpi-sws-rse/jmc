package org.mpi_sws.jmc.runtime;

import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Finds static initializers that need each other, and refuses a check that uses their classes
 * after the initializers were run again. It has work only while the agent does not manage static
 * initialization: with that option no class registers and no initializer is run again.
 *
 * <p>The runtime runs the initializers again at the start of an execution, one after the other,
 * in the order in which they first finished in the JVM, in whatever execution or check that
 * was. Where the JVM ran one initializer inside
 * another, the inner one is then run first, and all of the outer one after it; in the JVM the
 * part of the outer one before the inner one came first. The two orders can give different
 * values if the inner initializer depends on that part, or that part on the inner one. Such a
 * dependence is taken to exist if the inner initializer, or code that it calls,
 *
 * <ul>
 *   <li>accesses a static field of the outer class, or
 *   <li>accesses a static field that the outer initializer, or code that it called, has accessed
 *       before, unless both only read it and its type is a primitive type, a class of a boxed
 *       value or {@code String}: through a field of another type the two can change one object;
 *   <li>is about to reach a field by reflection or through a handle, where the field is not seen
 *       ({@link #unseen}), or accesses any static field after the outer initializer has done so.
 * </ul>
 *
 * <p>This is seen while the JVM initializes the classes: the initializer that the agent
 * generates calls {@link #begin} and {@link #end}, and every access to a static field calls {@link
 * #used}. Remembered are the outer class, all classes whose initializers ran inside its
 * initializer at that moment, the class of the field through which the dependence was seen, and
 * every class of which one of these initializers writes a static field. From the next time the
 * initializers are run again, their static fields can hold wrong values. So can those of a
 * class whose initializer, when run again, reads a static field of such a class, and those of a
 * class of which the initializer of such a class writes a static field, when run again or when
 * the JVM ran it (the write can be missing when it is run again); they are remembered as well.
 * A check in which a static field of a remembered class is accessed ends as not supported.
 *
 * <p>The execution in which the JVM itself initializes the classes is not refused: its values are
 * the JVM's.
 *
 * <p>Limits; in each of them a check can get values that no execution in Java has.
 *
 * <ul>
 *   <li>Only instrumented code is seen: not an access in a class that the agent leaves out (an
 *       enum, for example), and not a reflective access that such a class makes. An access
 *       made by code that such a class calls counts for the initializer around it.
 *   <li>An agent that does not instrument field accesses sees nothing. Its classes register
 *       before their initializers run, so the outer one of two is run again first; where the
 *       outer initializer reads what the inner one assigns, it reads the previous execution's.
 *   <li>An interface is not seen as an initializer of its own, and neither is a class that the
 *       agent leaves out. The initializer of the latter is never run again, and the run for
 *       an interface assigns nothing. A check in which instrumented code accesses a static
 *       field of an instrumented interface with an initializer ends as not supported, and a
 *       class whose initializer reads one is remembered; an access by a class that the agent
 *       leaves out, by reflection, or through a class that the loader of the interface does
 *       not find is not seen.
 *   <li>Which field a call of reflection or of a handle writes is not known: the class of that
 *       field is not remembered.
 *   <li>A class whose initializer throws does not register and is not run again: what it
 *       wrote before it threw is missing in later executions. The class and the classes of
 *       which it has written a static field, or read one that holds an object, are
 *       remembered ({@link #failed}); what it did
 *       through an object, a class that the agent leaves out or reflection is not seen. The
 *       initializer of an interface or an enum, and that of a class under an agent that does
 *       not instrument field accesses, is not watched.
 *   <li>Two static fields that refer to one object are two fields here: an outer and an inner
 *       initializer that change the object through different fields are not seen to depend.
 *   <li>An object that is changed, but reached through a static field that is only read, does
 *       not make the class of that field remembered beyond the field of the dependence.
 *   <li>A dependence that goes through no static field (a file, a system property, a
 *       thread-local) is not seen.
 *   <li>Initializers in different threads: an initializer that starts a thread and waits for it
 *       is not seen as the outer one of what that thread initializes.
 * </ul>
 *
 * <p>Not a matter of this class: all initializers are run again before the program starts, in
 * the order above. An initializer that in Java reads what the program wrote
 * before the first use of its class, or classes whose order of first use depends on the
 * schedule, get the values of that order.
 */
public final class StaticInitOrder {

    /** An initializer that the JVM is running. */
    private static final class Frame {
        final Class<?> type;

        /** The static fields that it has accessed itself, each with whether it wrote one. */
        final Map<String, Boolean> accessed = new HashMap<>();

        /** The classes of which it has written a static field itself. */
        final Set<Class<?>> written = new HashSet<>();

        /** The classes of which it has itself written a static field or read an object. */
        final Set<Class<?>> touched = new HashSet<>();

        /** Whether it has made a call that can reach a field which is not seen. */
        boolean unseen;

        /** Whether it has begun after the end of the task or of its execution. */
        boolean late;

        /** The text of the refusal if it takes part in a dependence, or null. */
        String refusal;

        Frame(Class<?> type) {
            this.type = type;
        }
    }

    /** The initializers that the JVM is running in this thread, the innermost first. */
    private static final ThreadLocal<ArrayDeque<Frame>> RUNNING =
            ThreadLocal.withInitial(ArrayDeque::new);

    /** The class whose initializer the runtime is running again in this thread, or null. */
    private static final ThreadLocal<Class<?>> AGAIN = new ThreadLocal<>();

    /**
     * Classes whose static fields are wrong once the initializers are run again, each with the
     * text of its refusal: classes whose initializers need each other, classes that an
     * initializer has used that then ended with a throwable, and classes whose initializer has
     * read a field of an interface that is not a constant.
     */
    private static final Map<Class<?>, String> FOUND = new ConcurrentHashMap<>();

    /** Classes whose static fields can hold wrong values now, each with the text of its refusal. */
    private static final Map<Class<?>, String> WRONG = new ConcurrentHashMap<>();

    /**
     * For a class, the classes of which its initializer wrote a static field when the JVM ran
     * it. If the class gets wrong values, a write that depended on them may be missing or
     * different when the initializer is run again, so these classes are wrong with it.
     */
    private static final Map<Class<?>, Set<Class<?>>> WRITTEN = new ConcurrentHashMap<>();

    /**
     * For a class, the classes of which its initializer wrote a static field, or read one that
     * holds an object, when the JVM ran it. If the initializer ends with a throwable when it is run again, what it did to
     * them in the first run may be missing, so these classes are wrong with it.
     */
    private static final Map<Class<?>, Set<Class<?>>> TOUCHED = new ConcurrentHashMap<>();

    /** For a field, as owner and name: the text of its refusal, or the empty text. */
    private static final Map<String, String> FIELDS = new ConcurrentHashMap<>();

    /** Descriptors of classes whose objects cannot be changed. */
    private static final Set<String> VALUES =
            Set.of(
                    "Ljava/lang/String;",
                    "Ljava/lang/Boolean;",
                    "Ljava/lang/Byte;",
                    "Ljava/lang/Character;",
                    "Ljava/lang/Short;",
                    "Ljava/lang/Integer;",
                    "Ljava/lang/Long;",
                    "Ljava/lang/Float;",
                    "Ljava/lang/Double;");

    /** The number of initializers that have begun late, since the JVM started. */
    private static final AtomicInteger lateOnes = new AtomicInteger();

    /** The number of initializers that the JVM is running, in all threads. */
    private static final AtomicInteger running = new AtomicInteger();

    /** Whether {@link #FOUND} or {@link #WRONG} has an entry. */
    private static volatile boolean anyFound;

    /**
     * The interfaces with an initializer that the JVM has initialized. Their fields are final:
     * no execution sets them again, so an object of such a field is that of earlier executions.
     */
    private static final Set<Class<?>> INTERFACES = ConcurrentHashMap.newKeySet();

    /**
     * For a field, as owner and name: the interface of {@link #INTERFACES} that declares it, or
     * {@code void.class} if none does.
     */
    private static final Map<String, Class<?>> INTERFACE_FIELDS = new ConcurrentHashMap<>();

    /** For each interface of {@link #INTERFACES}: the count of executions when it registered. */
    private static final Map<Class<?>, Long> REGISTERED = new ConcurrentHashMap<>();

    /** The number of times the runtime has begun to run the initializers again. */
    private static final AtomicLong executions = new AtomicLong();

    /** Set while the calling thread looks a field up in {@link #INTERFACE_FIELDS}. */
    private static final ThreadLocal<Boolean> LOOKING = new ThreadLocal<>();

    /**
     * For a check in which an initializer that the JVM ran has failed: the text of the refusal
     * for the rest of that check. Entries of checks that have ended are removed when the
     * initializers are next run again.
     */
    private static final Map<Object, String> FAILED_IN = new ConcurrentHashMap<>();

    /** The entries of {@link #FAILED_IN} for initializers that have begun late. */
    private static final Map<Object, String> LATE_FAILURES = new ConcurrentHashMap<>();

    /**
     * The classes whose initializer has begun late and has not registered its class yet; for the table of a switch,
     * which never registers, has not ended yet.
     */
    private static final Set<Class<?>> BEGUN_LATE = ConcurrentHashMap.newKeySet();

    /**
     * The classes that no execution has used yet, although the JVM has initialized them, late (see {@link
     * Generation#beginsLate}). Java would initialize them at their first use in an execution, and until then not at
     * all, so they do not register: their initializers are not run at the start of an execution.
     */
    private static final Set<Class<?>> WAITING = ConcurrentHashMap.newKeySet();

    /**
     * The classes whose initializer has failed at their first use in this execution. For the JVM they are initialized,
     * but in Java every later use fails. In the next execution they wait again.
     */
    private static final Set<Class<?>> LOST = ConcurrentHashMap.newKeySet();

    /**
     * The classes whose initializer has failed when one that was run again at the start of this execution used them. In
     * Java the first use can be another one, so what the program sees is not known. In the next execution they wait
     * again.
     */
    private static final Set<Class<?>> UNSURE = ConcurrentHashMap.newKeySet();

    /**
     * Whether a use has to be looked at: {@link #BEGUN_LATE}, {@link #WAITING}, {@link #FIRST_USES}, {@link #LOST}
     * or {@link #UNSURE} has an element. Written under the monitor of {@link #WAITING}.
     */
    private static volatile boolean anyWaiting;

    /** How long a use waits for an initializer that has begun late. */
    private static volatile long longestLateRunMillis = 30_000;

    /** The registered class whose turn it is at the start of an execution, while its initializer initializes others. */
    private static final ThreadLocal<Class<?>> TURN = new ThreadLocal<>();

    /** The classes of {@link #WAITING} whose initializer a thread runs for the first use, with that thread. */
    private static final Map<Class<?>, Thread> FIRST_USES = new ConcurrentHashMap<>();

    /**
     * The classes whose static fields can hold random numbers of Java, or a generator of them, that no seed of the
     * program determines, each with the text of the refusal: their initializers were run again at the start of this
     * execution. Only under a strategy that repeats executions.
     */
    private static final Map<Class<?>, String> NUMBERS = new ConcurrentHashMap<>();

    /** For a field, as owner and name: the text of its refusal for {@link #NUMBERS}, or the empty text. */
    private static final Map<String, String> NUMBER_FIELDS = new ConcurrentHashMap<>();

    /** Whether {@link #NUMBERS} has an element. */
    private static volatile boolean anyNumbers;

    /**
     * Whether the agent tells of the accesses to static fields. It then tells of the end of each initializer that is
     * run again; without the accesses, only of the tables of switches on enums ({@link #endForGood}).
     */
    private static volatile boolean accessesSeen;

    /** Whether {@link #INTERFACES} has an element. */
    private static volatile boolean anyInterface;

    private StaticInitOrder() {}

    /**
     * Called when the JVM starts the initializer of a class.
     *
     * @param type the class
     */
    public static void begin(Class<?> type) {
        Frame frame = new Frame(type);
        frame.late = Generation.beginsLate();
        if (frame.late) {
            lateOnes.incrementAndGet();
            synchronized (WAITING) {
                BEGUN_LATE.add(type);
                anyWaiting = true;
            }
        }
        // In this order: after an error of the JVM in between, the number is too large, which only costs time.
        running.incrementAndGet();
        RUNNING.get().push(frame);
        Class<?> parent = type.getSuperclass();
        if (anyWaiting && parent != null) {
            // For the JVM it is initialized. In Java it would be now, before the body of this initializer.
            try {
                useOf(parent);
            } catch (Throwable thrown) {
                failed(type, thrown);
                throw thrown;
            }
        }
    }

    /**
     * The number of static initializers that have begun after the end of their task or of its execution. For tests.
     *
     * @return the number since the JVM started
     */
    public static int lateOnesForTest() {
        return lateOnes.get();
    }

    /**
     * Sets how long a use waits for an initializer that has begun late. For tests.
     *
     * @param millis the new limit
     * @return the limit before
     */
    public static long setLongestLateRunMillisForTest(long millis) {
        long before = longestLateRunMillis;
        longestLateRunMillis = millis;
        return before;
    }

    /** Whether the calling thread is in an initializer that has begun late; see {@link Generation#beginsLate}. */
    static boolean isInALateOne() {
        if (running.get() == 0) {
            return false;
        }
        // One that begins inside a late one is late too.
        Frame inner = RUNNING.get().peek();
        return inner != null && inner.late;
    }

    /**
     * Called when a thread of a pool takes a task: it is in no initializer then. After an error of the JVM, such as a
     * {@link StackOverflowError}, inside {@link #failed}, one can still be noted.
     */
    public static void threadTakesATask() {
        if (running.get() > 0) {
            ArrayDeque<Frame> stack = RUNNING.get();
            running.addAndGet(-stack.size());
            stack.clear();
        }
    }

    /**
     * Called when the initializer of a class that the JVM runs has ended; after a throwable, {@link #failed} is
     * called in its place.
     *
     * @param type the class
     */
    public static void end(Class<?> type) {
        accessesSeen = true;
        ended(type);
    }

    private static void ended(Class<?> type) {
        ArrayDeque<Frame> stack = RUNNING.get();
        boolean begun = false;
        for (Frame frame : stack) {
            begun |= frame.type == type;
        }
        if (begun) {
            Frame ended;
            do {
                ended = stack.pop();
                running.decrementAndGet();
            } while (ended.type != type);
            if (ended.late) {
                refuseWhatItHasWritten(ended);
            }
        }
    }

    /**
     * As {@link #end}, for the table of a switch on an enum. Its class does not register, and its initializer is not
     * run again: what it computes depends only on the enum. So no use has to wait for it or for its first use.
     *
     * @param type the class
     */
    public static void endForGood(Class<?> type) {
        ended(type);
        if (BEGUN_LATE.contains(type)) {
            synchronized (WAITING) {
                BEGUN_LATE.remove(type);
                noteWhetherAnyWaits();
            }
        }
    }

    /** Called under the monitor of {@link #WAITING} when a class has left one of the sets; wakes the uses that wait. */
    private static void noteWhetherAnyWaits() {
        anyWaiting = !WAITING.isEmpty()
                || !FIRST_USES.isEmpty()
                || !BEGUN_LATE.isEmpty()
                || !LOST.isEmpty()
                || !UNSURE.isEmpty();
        WAITING.notifyAll();
    }

    /**
     * In Java the code that used this class does not run, so no execution can find what the initializer has written
     * into another class. Nothing sets that field back.
     */
    private static void refuseWhatItHasWritten(Frame late) {
        for (Class<?> other : late.written) {
            // Also of a class that waits as well: its initializer sets back only the fields that it assigns.
            if (other != late.type) {
                anyFound = true;
                markWrong(
                        other,
                        "the static initializer of class "
                                + late.type.getName()
                                + ", which only clean-up code of a stopped thread has used, has written a static field"
                                + " of class "
                                + other.getName());
            }
        }
    }

    /**
     * Called when the initializer of a class that the JVM runs has ended with a throwable, the
     * program's or one by which JMC ends a thread. The JVM never runs it again and neither does
     * the runtime, while the classes of which it has written a static field get their initial
     * values again, and a use of the class itself fails where in Java a new run of the program
     * would initialize it. From the next time the initializers are run again, the class and
     * every class of which this initializer has written a static field, or read one that holds
     * an object, are taken as wrong: a check in which a static field of one of them is accessed
     * ends as not supported. A use of the failed class itself is not seen, since it fails in
     * the JVM first; so from its next execution on, the check in which the initializer failed
     * is refused as a whole, also if a thread that an earlier execution of that check has left
     * behind ran the initializer. Two uses of the class still get the error of the JVM: one in
     * the execution in which another thread failed the initializer, and one in a later check.
     * A thread that JMC ends after its initializer has returned and before the class has
     * registered is not seen here.
     *
     * @param type the class
     * @param thrown the throwable
     */
    public static void failed(Class<?> type, Throwable thrown) {
        try {
            noteFailure(type, thrown);
        } finally {
            ended(type);
        }
    }

    private static void noteFailure(Class<?> type, Throwable thrown) {
        synchronized (WAITING) {
            BEGUN_LATE.remove(type);
            WAITING.notifyAll();
        }
        String start =
                "the static initializer of class "
                        + type.getName()
                        + " has ended with "
                        + how(thrown);
        String refusal =
                start
                        + "; JMC cannot run it again, so the"
                        + " static fields that it has used can hold values that no execution"
                        + " in Java has";
        for (Frame frame : RUNNING.get()) {
            if (frame.type == type) {
                for (Class<?> other : frame.touched) {
                    FOUND.putIfAbsent(other, refusal);
                }
            }
        }
        FOUND.putIfAbsent(type, refusal);
        anyFound = true;
        // The check is read before the generation: a thread that carries no generation counts
        // for the current one, and a failure is then taken for the check read here, the older
        // one if another check begins in between.
        Object check = JmcRefusal.current();
        if (check != null && JmcRefusal.includes(check, Generation.ofCallingThread())) {
            // A use of the class itself fails in the JVM before it is seen here, so the rest of
            // this check is refused whatever it uses.
            String refused = start + "; JMC cannot run it again, so the check cannot go on";
            FAILED_IN.putIfAbsent(check, refused);
            if (isInALateOne()) {
                LATE_FAILURES.putIfAbsent(check, refused);
            }
        }
    }

    /**
     * Says why the check under way cannot pass although nothing was refused: clean-up code that Java does not run was
     * the first to use a class, and the initializer has failed there. To be asked when the check would pass, since a
     * failure of the program comes first; after an execution that is not the last, the next one is refused.
     *
     * @return the text of the refusal, or {@code null} if there is no reason
     */
    public static String failedLate() {
        Object check = JmcRefusal.current();
        String text = check == null ? null : LATE_FAILURES.get(check);
        return text == null ? null : "not supported: " + text;
    }

    /** Names what ended an initializer: the program's throwable, or JMC ending the thread. */
    private static String how(Throwable thrown) {
        // The JVM wraps what leaves an initializer that another initializer has started.
        Throwable inner = thrown;
        while (inner instanceof ExceptionInInitializerError && inner.getCause() != null) {
            inner = inner.getCause();
        }
        if (inner instanceof ThreadExit
                || inner instanceof HaltExecutionException
                || inner instanceof HaltTaskException
                || inner instanceof HaltCheckerException
                || inner instanceof JmcUnsupportedFeatureException
                || inner instanceof JmcUnsupportedEventException
                || (JmcRefusal.inACheck() && JmcRuntime.isToldToStop())) {
            return "JMC ending its thread, not with an exception of the program";
        }
        return "an exception (" + thrown.getClass().getName() + ")";
    }

    /**
     * Called when an initializer that the runtime runs again has ended with a throwable: the
     * static fields of its class are partly set, so the class is taken as wrong, and with it
     * the classes of which its first run wrote a static field or read one that holds an
     * object. Not if JMC
     * ended the execution there: the next execution runs the initializer again from its start.
     *
     * @param type the class
     * @param thrown the throwable
     */
    static void failedAgain(Class<?> type, Throwable thrown) {
        if (thrown instanceof ThreadExit
                || thrown instanceof HaltExecutionException
                || thrown instanceof HaltTaskException
                || thrown instanceof HaltCheckerException
                || thrown instanceof JmcUnsupportedFeatureException
                || thrown instanceof JmcUnsupportedEventException
                || JmcRuntime.isToldToStop()) {
            return;
        }
        anyFound = true;
        String refusal =
                "the static initializer of class "
                        + type.getName()
                        + " has ended with an exception ("
                        + thrown.getClass().getName()
                        + ") when JMC ran it again, so the static fields that it uses can hold"
                        + " values that no execution in Java has";
        markWrong(type, refusal);
        Set<Class<?>> touched = TOUCHED.get(type);
        if (touched != null) {
            for (Class<?> other : touched) {
                markWrong(other, refusal);
            }
        }
    }

    /**
     * Called when an interface with an initializer has registered.
     *
     * @param type the interface
     */
    static void interfaceWithInitializer(Class<?> type) {
        if (INTERFACES.add(type)) {
            REGISTERED.put(type, executions.get());
            INTERFACE_FIELDS.clear();
            anyInterface = true;
        }
    }

    /** Called before the runtime runs the initializers again. */
    static void beforeRunningAgain() {
        executions.incrementAndGet();
        synchronized (WAITING) {
            // In Java each run of the program initializes the class anew.
            WAITING.addAll(LOST);
            WAITING.addAll(UNSURE);
            LOST.clear();
            UNSURE.clear();
        }
        if (!FAILED_IN.isEmpty()) {
            Object check = JmcRefusal.current();
            FAILED_IN.keySet().removeIf(other -> other != check);
            LATE_FAILURES.keySet().removeIf(other -> other != check);
            String text = check == null ? null : FAILED_IN.get(check);
            if (text != null) {
                JmcRefusal.record(text);
            }
        }
        if (!FOUND.isEmpty() && !WRONG.keySet().containsAll(FOUND.keySet())) {
            for (Map.Entry<Class<?>, String> entry : FOUND.entrySet()) {
                markWrong(entry.getKey(), entry.getValue());
            }
        }
        if (anyNumbers) {
            anyNumbers = false;
            NUMBERS.clear();
            NUMBER_FIELDS.clear();
        }
    }

    /**
     * Takes the static fields of a class as wrong from now on, and with them those of the
     * classes of which its initializer wrote a static field.
     */
    private static void markWrong(Class<?> type, String refusal) {
        if (WRONG.putIfAbsent(type, refusal) == null) {
            FIELDS.clear();
            Set<Class<?>> written = WRITTEN.get(type);
            if (written != null) {
                for (Class<?> other : written) {
                    markWrong(other, refusal);
                }
            }
        }
    }

    /**
     * Whether a class whose initializer the JVM has just run has to wait for its first use in an execution. Asked once,
     * when the class would register.
     *
     * @param type the class
     * @return whether its initializer has begun late
     */
    static boolean waitsForItsFirstUse(Class<?> type) {
        if (!BEGUN_LATE.contains(type)) {
            return false;
        }
        synchronized (WAITING) {
            WAITING.add(type);
            BEGUN_LATE.remove(type);
            WAITING.notifyAll();
        }
        return true;
    }

    /**
     * Called at the entry of a static method and of a constructor, and before an object is made.
     *
     * @param type the class
     */
    public static void firstUse(Class<?> type) {
        if (anyWaiting) {
            useOf(type);
        }
    }

    /**
     * Called before an access to a static field of another class.
     *
     * @param owner the internal name of the class that the access names
     * @param name the name of the field
     */
    public static void firstUse(String owner, String name) {
        // Not from inside a lookup: a class loader of the program can access a static field itself.
        if (anyWaiting && LOOKING.get() == null) {
            // The JVM initializes the class that declares the field, after its superclasses. Few classes wait.
            for (Set<Class<?>> types : List.of(BEGUN_LATE, WAITING, LOST, UNSURE)) {
                for (Class<?> type : types) {
                    Class<?> declaring;
                    LOOKING.set(Boolean.TRUE);
                    try {
                        declaring = declaring(owner, name, type.getClassLoader());
                    } finally {
                        LOOKING.remove();
                    }
                    if (declaring != null && type.isAssignableFrom(declaring)) {
                        useOf(declaring);
                        return;
                    }
                }
            }
        }
    }

    /** Runs the initializers that wait, of a class and its superclasses, if the thread uses it in an execution. */
    private static void useOf(Class<?> type) {
        Class<?> again = AGAIN.get();
        if (again == null && (Generation.beginsLate() || JmcRuntime.isOutside())) {
            return;
        }
        Class<?> parent = type.getSuperclass();
        if (parent != null) {
            useOf(parent);
        }
        if (again == null && UNSURE.contains(type)) {
            JmcRefusal.refuse(
                    "the static initializer of class "
                            + type.getName()
                            + " has failed when JMC ran the initializer of another class again, which uses it");
        }
        if (LOST.contains(type) || UNSURE.contains(type)) {
            throw new NoClassDefFoundError("Could not initialize class " + type.getName());
        }
        if (BEGUN_LATE.contains(type)) {
            awaitTheLateRun(type);
            if (again == null && Generation.beginsLate()) {
                // The execution has ended meanwhile.
                return;
            }
        }
        if (!WAITING.contains(type)) {
            return;
        }
        Thread other = FIRST_USES.putIfAbsent(type, Thread.currentThread());
        if (other != null) {
            if (other != Thread.currentThread()) {
                JmcRefusal.record("class " + type.getName() + " is used by a task while another task initializes it");
            }
            return;
        }
        boolean stays = false;
        try {
            // Another thread can have ended the first use since the question above.
            if (WAITING.contains(type)) {
                if (again == null) {
                    initialize(type);
                } else {
                    initializeAgain(type, again);
                }
            }
        } catch (Throwable thrown) {
            // If JMC has ended the task, the class can be used in the next execution, unlike in the JVM.
            stays = isAStop(thrown);
            if (again == null) {
                end(type);
            }
            if (!stays) {
                (again == null ? LOST : UNSURE).add(type);
            }
            throw thrown;
        } finally {
            synchronized (WAITING) {
                if (!stays) {
                    WAITING.remove(type);
                }
                FIRST_USES.remove(type);
                // It is there if the execution has ended just before the initializer has begun.
                BEGUN_LATE.remove(type);
                noteWhetherAnyWaits();
            }
        }
    }

    private static void initialize(Class<?> type) {
        begin(type);
        JmcRuntimeUtils.startStaticInitEventWithoutYield();
        try {
            run(type, "$staticInitExplicit");
        } catch (Throwable thrown) {
            if (!isAStop(thrown)) {
                // The program can catch it, and the other tasks run again from here on.
                JmcRuntimeUtils.endStaticInitEventWithoutYield();
            }
            throw thrown;
        }
        JmcRuntimeUtils.endStaticInitEventWithoutYield();
        end(type);
        JmcRuntimeUtils.register(type, null);
    }

    /**
     * Waits until the run of an initializer that has begun late has ended, as the JVM would let the use wait. A thread
     * that no execution controls runs it, and it can wait there for ever: the check is refused then. Also, with a wrong
     * reason, if an error of the JVM has kept that thread from noting the end.
     */
    private static void awaitTheLateRun(Class<?> type) {
        long end = System.nanoTime() + longestLateRunMillis * 1_000_000;
        boolean interrupted = false;
        synchronized (WAITING) {
            while (BEGUN_LATE.contains(type)) {
                long left = (end - System.nanoTime()) / 1_000_000;
                if (left <= 0) {
                    break;
                }
                try {
                    WAITING.wait(left);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        if (BEGUN_LATE.contains(type)) {
            JmcRefusal.refuse(
                    "the static initializer of class "
                            + type.getName()
                            + " does not end: clean-up code of a stopped thread was the first to use the class, and"
                            + " the initializer still runs there");
        }
    }

    /**
     * For a use by an initializer that is run again at the start of an execution. The class registers before the
     * registered class whose turn it is: from then on its initializer has to run before all that need it.
     */
    private static void initializeAgain(Class<?> type, Class<?> again) {
        Class<?> turn = TURN.get();
        TURN.set(turn == null ? again : turn);
        AGAIN.set(type);
        try {
            run(type, "$staticInitExplicit");
            JmcRuntimeUtils.register(type, TURN.get());
        } finally {
            AGAIN.set(again);
            if (turn == null) {
                TURN.remove();
            }
        }
    }

    private static boolean isAStop(Throwable thrown) {
        return thrown instanceof ThreadExit
                || thrown instanceof HaltExecutionException
                || thrown instanceof HaltTaskException
                || thrown instanceof HaltCheckerException
                || thrown instanceof JmcUnsupportedFeatureException
                || thrown instanceof JmcUnsupportedEventException
                || JmcRuntime.isToldToStop();
    }

    /** Calls a method that the agent has generated; what the initializer throws comes out as from the JVM. */
    private static void run(Class<?> type, String method) {
        try {
            Method body = type.getDeclaredMethod(method);
            body.setAccessible(true);
            body.invoke(null);
        } catch (InvocationTargetException e) {
            Throwable thrown = e.getCause();
            if (thrown instanceof Error error) {
                throw error;
            }
            if (thrown instanceof RuntimeException stop && isAStop(thrown)) {
                throw stop;
            }
            throw new ExceptionInInitializerError(thrown);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Called around the initializer that the runtime runs again.
     *
     * @param type the class, or null when its initializer has ended
     */
    static void runningAgain(Class<?> type) {
        if (type == null) {
            AGAIN.remove();
        } else {
            AGAIN.set(type);
        }
    }

    /**
     * Called at every access to a static field.
     *
     * @param owner the internal name of the class that the access names
     * @param name the name of the field
     * @param descriptor the descriptor of the field
     * @param write whether the field is written
     */
    public static void used(String owner, String name, String descriptor, boolean write) {
        if (anyInterface && LOOKING.get() == null) {
            // Looked up outside the map, and not from inside a lookup: it can load a class
            // through a loader of the program, which can access a static field itself.
            String key = owner + '#' + name;
            Class<?> declaring = INTERFACE_FIELDS.get(key);
            if (declaring == null) {
                LOOKING.set(Boolean.TRUE);
                try {
                    declaring = ofInterface(owner, name);
                } finally {
                    LOOKING.remove();
                }
                INTERFACE_FIELDS.put(key, declaring);
            }
            if (declaring != void.class) {
                String refusal =
                        "class "
                                + declaring.getName()
                                + " is an interface with a field that is not a constant";
                Class<?> again = AGAIN.get();
                ArrayDeque<Frame> stack = RUNNING.get();
                Long registered = REGISTERED.get(declaring);
                boolean fresh = registered != null && registered == executions.get();
                if (again != null) {
                    // An initializer that is run again has read the field: its class holds
                    // what the field holds.
                    anyFound = true;
                    markWrong(again, refusal);
                } else if (!stack.isEmpty() && fresh) {
                    // So does the class of an initializer that the JVM runs, from the next
                    // time it is run again; now the field is as new as in Java.
                    FOUND.putIfAbsent(stack.peek().type, refusal);
                    anyFound = true;
                } else {
                    if (!stack.isEmpty()) {
                        FOUND.putIfAbsent(stack.peek().type, refusal);
                        anyFound = true;
                    }
                    Generation.exitIfLeftover();
                    JmcRefusal.record(refusal);
                }
            }
        }
        if (anyFound || running.get() > 0) {
            look(owner, name, descriptor, write);
        }
        randomNumbersUsed(owner, name, descriptor, write);
    }

    /**
     * Called before random numbers that no seed determines, under a strategy that repeats executions. If the calling
     * thread runs an initializer again, the numbers matter only if the execution uses what the initializer has made.
     * Its class is noted, with the classes of which it has written a static field or read one that holds an object:
     * what it has made can be reached through them.
     *
     * <p>A use can stay unseen: by a class that the agent leaves out, through another field that holds the same object,
     * or through an object of the JDK. The result therefore states the assumption that the program does not use what
     * the initializer has made.
     *
     * @param refusal the text of the refusal
     * @return whether the class is noted; otherwise the caller refuses the numbers
     */
    static boolean randomNumbersAgain(String refusal) {
        Class<?> again = AGAIN.get();
        if (again == null || !accessesSeen) {
            return false;
        }
        Frame inner = RUNNING.get().peek();
        String assumption =
                "the program does not use the random numbers that the static initializer of class "
                        + (inner == null ? again : inner.type).getName()
                        + " makes (earlier code in this JVM has initialized classes)";
        CheckAssumptions.note(assumption);
        // For a check whose executions run in other JVMs, which hand on the limits only.
        CheckLimits.note("The result assumes that " + assumption + ".");
        String text = refusal + " (called by the static initializer of class ";
        noteNumbers(again, text + again.getName() + ")");
        // Those that the JVM runs inside it.
        for (Frame frame : RUNNING.get()) {
            noteNumbers(frame.type, text + frame.type.getName() + ")");
        }
        return true;
    }

    private static void noteNumbers(Class<?> type, String refusal) {
        noteNumbersOf(type, refusal);
        for (Class<?> other : TOUCHED.getOrDefault(type, Set.of())) {
            noteNumbersOf(other, refusal);
        }
    }

    private static void noteNumbersOf(Class<?> type, String refusal) {
        if (NUMBERS.putIfAbsent(type, refusal) == null) {
            NUMBER_FIELDS.clear();
            anyNumbers = true;
        }
    }

    /** The text of {@link #NUMBERS} for the class that declares a field, whichever loader has it, or the empty text. */
    private static String numbersIn(String owner, String name) {
        for (Class<?> type : NUMBERS.keySet()) {
            Class<?> declaring =
                    type.getName().equals(owner.replace('/', '.'))
                            ? declaring(type, name)
                            : declaring(owner, name, type.getClassLoader());
            String refusal = declaring == null ? null : NUMBERS.get(declaring);
            if (refusal != null) {
                return refusal;
            }
        }
        return "";
    }

    /**
     * Called at every access to a static field. Refuses the check if the field can hold what {@link
     * #randomNumbersAgain} has noted. An initializer that is run again hands it on instead.
     *
     * @param owner the internal name of the class that the access names
     * @param name the name of the field
     * @param descriptor the descriptor of the field
     * @param write whether the access writes the field
     */
    static void randomNumbersUsed(String owner, String name, String descriptor, boolean write) {
        // Not from inside a lookup: a class loader of the program can access a static field itself.
        if (!anyNumbers || LOOKING.get() != null || !JmcRandomNumbers.repeats()) {
            return;
        }
        Class<?> again = AGAIN.get();
        String key = owner + '#' + name;
        String refusal = NUMBER_FIELDS.get(key);
        if (refusal == null) {
            LOOKING.set(Boolean.TRUE);
            try {
                refusal = numbersIn(owner, name);
            } finally {
                LOOKING.remove();
            }
            NUMBER_FIELDS.put(key, refusal);
        }
        if (again == null) {
            if (!refusal.isEmpty()) {
                JmcRefusal.record(refusal);
            }
            return;
        }
        Frame inner = RUNNING.get().peek();
        Class<?> type = inner == null ? again : inner.type;
        if (!refusal.isEmpty()) {
            noteNumbers(type, refusal);
        }
        String own = NUMBERS.get(type);
        if (own != null && (write || !isValue(descriptor))) {
            LOOKING.set(Boolean.TRUE);
            Class<?> declaring;
            try {
                declaring = declaring(owner, name, type.getClassLoader());
            } finally {
                LOOKING.remove();
            }
            if (declaring != null) {
                noteNumbersOf(declaring, own);
            }
        }
    }

    /**
     * Called before a call that can reach a field which {@link #used} does not see: one of
     * reflection, of a variable handle or of a method handle.
     */
    public static void unseen() {
        if (running.get() > 0) {
            ArrayDeque<Frame> stack = RUNNING.get();
            if (!stack.isEmpty()) {
                Frame inner = stack.peek();
                inner.unseen = true;
                if (stack.size() > 1) {
                    Frame outer = stack.peekLast();
                    found(
                            stack,
                            outer,
                            null,
                            "the static initializer of class "
                                    + inner.type.getName()
                                    + ", which runs inside the one of class "
                                    + outer.type.getName()
                                    + ", uses reflection or a handle");
                }
            }
        }
    }

    private static void look(String owner, String name, String descriptor, boolean write) {
        ArrayDeque<Frame> stack = RUNNING.get();
        Class<?> again = AGAIN.get();
        if (!stack.isEmpty()) {
            Frame inner = stack.peek();
            Class<?> declaring = declaring(owner, name, inner.type.getClassLoader());
            String dotted = owner.replace('/', '.');
            String field = (declaring == null ? dotted : declaring.getName()) + '#' + name;
            if (stack.size() > 1) {
                boolean value = isValue(descriptor);
                Frame outer = null;
                String how = null;
                for (Frame frame : stack) {
                    if (frame == inner) {
                        continue;
                    }
                    Boolean wrote = frame.accessed.get(field);
                    if (frame.type == declaring
                            || declaring == null && frame.type.getName().equals(dotted)) {
                        outer = frame;
                        how = "";
                    } else if (wrote != null && (wrote || write || !value)) {
                        outer = frame;
                        how = " through the static field " + field.replace('#', '.');
                    } else if (frame.unseen) {
                        outer = frame;
                        how = ", which has used reflection or a handle";
                    }
                }
                if (outer != null) {
                    found(
                            stack,
                            outer,
                            declaring,
                            "the static initializer of class "
                                    + inner.type.getName()
                                    + " uses class "
                                    + outer.type.getName()
                                    + how
                                    + ", whose static initializer has not finished");
                }
            }
            inner.accessed.merge(field, write, Boolean::logicalOr);
            // A value that is only read cannot be changed through what was read.
            if (declaring != null && (write || !isValue(descriptor))) {
                inner.touched.add(declaring);
                TOUCHED.computeIfAbsent(inner.type, type -> ConcurrentHashMap.newKeySet())
                        .add(declaring);
            }
            if (write && declaring != null) {
                inner.written.add(declaring);
                WRITTEN.computeIfAbsent(inner.type, type -> ConcurrentHashMap.newKeySet())
                        .add(declaring);
                if (inner.refusal != null) {
                    // written by an initializer whose values depend on the order
                    FOUND.putIfAbsent(declaring, inner.refusal);
                }
                String refusal = WRONG.get(inner.type);
                if (refusal != null) {
                    markWrong(declaring, refusal);
                }
            }
        } else if (again != null && write) {
            String refusal = WRONG.get(again);
            Class<?> declaring =
                    refusal == null ? null : declaring(owner, name, again.getClassLoader());
            if (declaring != null) {
                markWrong(declaring, refusal);
            }
        }
        if (WRONG.isEmpty()) {
            return;
        }
        String refusal = FIELDS.computeIfAbsent(owner + '#' + name, key -> wrong(owner, name));
        if (refusal.isEmpty()) {
            return;
        }
        if (!stack.isEmpty()) {
            // the JVM initializes a class from wrong values: wrong from now on
            markWrong(stack.peek().type, refusal);
        }
        if (again != null) {
            markWrong(again, refusal);
        }
        if (again == null) {
            Generation.exitIfLeftover();
            JmcRefusal.record(refusal);
        }
    }

    /**
     * Remembers the initializers from the innermost one to {@code outer}: their classes, the
     * classes of which they have written a static field, and the class of the field through
     * which the dependence was found, if there is one.
     */
    private static void found(
            ArrayDeque<Frame> stack, Frame outer, Class<?> through, String what) {
        String refusal = what + "; JMC cannot run initializers that need each other again";
        if (through != null) {
            FOUND.putIfAbsent(through, refusal);
        }
        for (Frame frame : stack) {
            if (frame.refusal == null) {
                frame.refusal = refusal;
            }
            FOUND.putIfAbsent(frame.type, refusal);
            for (Class<?> type : frame.written) {
                FOUND.putIfAbsent(type, refusal);
            }
            if (frame == outer) {
                break;
            }
        }
        anyFound = true;
    }

    /** Returns whether no object of a field of this type can be changed. */
    private static boolean isValue(String descriptor) {
        return descriptor.length() == 1 || VALUES.contains(descriptor);
    }

    /** Returns the text of the refusal if the field belongs to a class with wrong values. */
    private static String wrong(String owner, String name) {
        String dotted = owner.replace('/', '.');
        for (Map.Entry<Class<?>, String> entry : WRONG.entrySet()) {
            Class<?> type = entry.getKey();
            Class<?> named = type.getName().equals(dotted) ? type : null;
            Class<?> declaring =
                    named != null
                            ? declaring(named, name)
                            : declaring(owner, name, type.getClassLoader());
            if (declaring != null) {
                String refusal = WRONG.get(declaring);
                return refusal == null ? "" : refusal;
            }
            if (named != null) {
                // the field is not found in the class that the access names: taken as its own
                return entry.getValue();
            }
        }
        return "";
    }

    /**
     * Returns the interface with an initializer that declares the field, or {@code void.class}.
     */
    private static Class<?> ofInterface(String owner, String name) {
        String dotted = owner.replace('/', '.');
        for (Class<?> type : INTERFACES) {
            Class<?> named = type.getName().equals(dotted) ? type : null;
            Class<?> declaring =
                    named != null
                            ? declaring(named, name)
                            : declaring(owner, name, type.getClassLoader());
            if (declaring != null) {
                return INTERFACES.contains(declaring) ? declaring : void.class;
            }
        }
        return void.class;
    }

    /** Returns the class that declares the static field, or null if none is found. */
    private static Class<?> declaring(String owner, String name, ClassLoader loader) {
        try {
            return declaring(Class.forName(owner.replace('/', '.'), false, loader), name);
        } catch (ClassNotFoundException | LinkageError e) {
            return null;
        }
    }

    private static Class<?> declaring(Class<?> type, String name) {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            Class<?> found = declares(c, name) ? c : inInterfaces(c, name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static Class<?> inInterfaces(Class<?> type, String name) {
        for (Class<?> i : type.getInterfaces()) {
            Class<?> found = declares(i, name) ? i : inInterfaces(i, name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    private static boolean declares(Class<?> type, String name) {
        try {
            Field field = type.getDeclaredField(name);
            return Modifier.isStatic(field.getModifiers());
        } catch (NoSuchFieldException | LinkageError | SecurityException e) {
            return false;
        }
    }
}
