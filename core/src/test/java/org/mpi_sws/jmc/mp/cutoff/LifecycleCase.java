package org.mpi_sws.jmc.mp.cutoff;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;

/**
 * One case of the lifecycle tests: a program, the limits, and the result derived by hand from DESIGN-A.md. It is run in
 * a JVM of its own by {@link LifecycleChildMain}; the parent compares with {@link LifecycleJvm#expect}.
 */
final class LifecycleCase {

    /** The three verdicts, and the refusal of a run by an exception. */
    enum V { SAFE, UNSAFE, UNKNOWN, REFUSED }

    /** The runtime's debug log: off; on before the run; switched on from outside just after the run has begun. */
    enum Debug { OFF, BEFORE, DURING }

    /** The result of a run, in the words of the design. */
    record Result(V verdict, String reason, String failureClass, String detail, long complete, long blocked,
                  String missing) {

        /** A refused run. */
        static Result refused(String detail) {
            return new Result(V.REFUSED, "", "", detail, 0, 0, "");
        }
    }

    /**
     * The limits of DESIGN-A 4.2, in milliseconds.
     *
     * @param setup {@code setupMillis}
     * @param iteration {@code iterationMillis}
     * @param drain {@code drainMillis}
     */
    record Limits(long setup, long iteration, long drain) {}

    /** Limits that no case with a prompt result comes near: a prompt result is below {@link #PROMPT_MS}. */
    static final Limits LONG = new Limits(30_000, 30_000, 10_000);
    /** Above it a result is not "at once": some limit of {@link #LONG} was waited for. */
    static final long PROMPT_MS = 9_000;
    /** Allowance for JVM and scheduling delay, on top of the bound of 4.2. */
    static final long SLACK_MS = 5_000;

    final String name;
    Set<V> verdicts;
    Set<String> reasons = Set.of();
    /** How the detail of the verdict begins; {@code null} if not tested. */
    String detail;
    /** How it ends; {@code null} if not tested. */
    String detailEnd;
    String failureClass;
    Limits limits = LONG;
    long minMs;
    /** The bound of 4.2 without {@link #SLACK_MS}, if limits matter in the case, and its time is printed; else 0. */
    long bound;
    long maxMs = PROMPT_MS;
    int iterations = 1;
    List<Class<? extends Throwable>> failures = List.of();
    List<String> required = List.of();
    boolean debugLog;
    /** In the verdict SAFE every iteration is counted as blocked; if not set, as complete (4.3). */
    boolean stuck;
    /** See {@link #safeUnless}; {@code null} for none. */
    String unknownIfSeen;
    String elseSeen;
    /** Names of conditions that the certificate must miss; {@link #missingExactly}: these and no other. */
    List<String> missing = List.of();
    boolean missingExactly;
    /** The class loader makes the loading of JMC's classes fail where the program says so. */
    boolean linkage;
    /** Further arguments of the child JVM; a property given here replaces that of {@link LifecycleJvm#start}. */
    List<String> jvmArgs = List.of();
    Runnable init;
    /** Replaces the plain run of {@link #init} if set. */
    Callable<Result> driver;
    /** Name of an injected fault of the test strategy, or null. */
    String fault;

    private LifecycleCase(String name, V... verdicts) {
        this.name = name;
        this.verdicts = EnumSet.copyOf(Arrays.asList(verdicts));
    }

    static LifecycleCase safe(String name) {
        return new LifecycleCase(name, V.SAFE);
    }

    static LifecycleCase unsafe(String name, Class<? extends Throwable> failure) {
        LifecycleCase c = new LifecycleCase(name, V.UNSAFE);
        c.failureClass = failure.getName();
        return c;
    }

    /** UNKNOWN with one of the reasons; none given: the design does not name the reason. */
    static LifecycleCase unknown(String name, String... reasons) {
        LifecycleCase c = new LifecycleCase(name, V.UNKNOWN);
        c.reasons = Set.of(reasons);
        return c;
    }

    static LifecycleCase refused(String name) {
        return new LifecycleCase(name, V.REFUSED);
    }

    static LifecycleCase neverUnsafe(String name) {
        return new LifecycleCase(name, V.SAFE, V.UNKNOWN);
    }

    LifecycleCase init(Runnable program) {
        this.init = program;
        return this;
    }

    LifecycleCase driver(Callable<Result> d) {
        this.driver = d;
        return this;
    }

    LifecycleCase iterations(int n) {
        this.iterations = n;
        return this;
    }

    @SafeVarargs
    final LifecycleCase failures(Class<? extends Throwable>... kinds) {
        this.failures = List.of(kinds);
        return this;
    }

    /** How the detail of the verdict must begin. */
    LifecycleCase detail(String text) {
        this.detail = text;
        return this;
    }

    /** How it must end, if a part between depends on the kind of the threads. */
    LifecycleCase detailEnd(String text) {
        this.detailEnd = text;
        return this;
    }

    /** Observations the program must have made: shows that the case was reached. */
    LifecycleCase observes(String... observations) {
        this.required = List.of(observations);
        return this;
    }

    /**
     * The verdict follows from what the program saw: UNKNOWN with the reason if it made the first observation, else
     * SAFE, and then it made the second one once in each iteration.
     */
    LifecycleCase safeUnless(String fault, String instead, String reason) {
        accepts(V.SAFE, V.UNKNOWN);
        this.reasons = Set.of(reason);
        this.unknownIfSeen = fault;
        this.elseSeen = instead;
        return this;
    }

    LifecycleCase stuck() {
        this.stuck = true;
        return this;
    }

    LifecycleCase missing(boolean exactly, String... names) {
        this.missing = List.of(names);
        this.missingExactly = exactly;
        return this;
    }

    /** Accepts these verdicts instead; the class of the failure is then left open. */
    LifecycleCase accepts(V first, V... others) {
        this.verdicts = EnumSet.of(first, others);
        this.failureClass = null;
        return this;
    }

    /**
     * Sets the debug log. If it is on before the run, the run is refused, whatever the program (ruling of the lead).
     * DURING uses the place of the fault: the engine's constructor switches the log on, after the test at the begin of
     * the run; the result is that without the log.
     */
    LifecycleCase debug(Debug d) {
        if (d == Debug.BEFORE) {
            this.debugLog = true;
            this.verdicts = EnumSet.of(V.REFUSED);
            this.failureClass = null;
        } else if (d == Debug.DURING) {
            this.fault = "DEBUG_LOG";
        }
        return this;
    }

    LifecycleCase within(long millis) {
        this.maxMs = millis;
        return this;
    }

    LifecycleCase jvmArgs(String... args) {
        this.jvmArgs = List.of(args);
        return this;
    }

    LifecycleCase fault(String f) {
        this.fault = f;
        return this;
    }

    /**
     * A case that ends by a limit: the result comes not before the limit, and not later than the bound of 4.2 (the
     * limit, one poll of 50 ms, two times the drain limit), plus {@link #SLACK_MS}.
     */
    LifecycleCase endsByLimit(Limits l, long limit) {
        this.limits = l;
        this.minMs = limit;
        this.bound = limit + 50 + 2 * l.drain();
        this.maxMs = limit + 50 + 2 * l.drain() + SLACK_MS;
        return this;
    }
}
