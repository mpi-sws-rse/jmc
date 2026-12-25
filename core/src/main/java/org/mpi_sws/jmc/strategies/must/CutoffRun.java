package org.mpi_sws.jmc.strategies.must;

import org.apache.logging.log4j.LogManager;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.Monitors;
import org.mpi_sws.jmc.api.mp.MpHarnessAccess;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Visibility;
import org.mpi_sws.jmc.api.mp.sync.AtomicInteger;
import org.mpi_sws.jmc.api.mp.sync.AtomicReference;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.api.mp.sync.Notify;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.LeftoverThreadExit;
import org.mpi_sws.jmc.runtime.TaskAlreadyPaused;
import org.mpi_sws.jmc.runtime.TaskManager;
import org.mpi_sws.jmc.runtime.TaskNotExists;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValueAdapter;
import org.mpi_sws.jmc.runtime.scheduling.MpFaultValue;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.Scheduler;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.AssertionSummariser;
import org.mpi_sws.jmc.strategies.mp.CallMarks;
import org.mpi_sws.jmc.strategies.mp.DeclaredState;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;

import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * One supervised run of a message-passing program, given by an <em>initialiser</em> that creates and starts all
 * processes and does nothing else in JMC. The tool waits for the processes; the initialiser awaits none.
 *
 * <p><b>Prototype.</b> It can be started inside this package only. {@link #run(Runnable, Options)} explores the program
 * with {@code must} ({@link MustStrategy}), without cutoffs yet; an engine of its own can be given by an {@link
 * EngineFactory}.
 *
 * <p><b>One run per JVM.</b> The runtime is static and cannot be shown to be clean afterwards, so a second call is
 * refused. Precondition: no other JMC check ran, runs, or will run in this JVM. A check that reached the set-up of the
 * runtime is detected, an earlier failure of one is not. After the run the process should end by {@link
 * #reportAndHalt}.
 *
 * <p><b>Bound</b> (item R8 of DESIGN-A 10.4). After a phase stops making progress, {@code run} returns within the rest
 * of its limit, plus one poll, plus two times {@code drainMillis}, if the JVM schedules the caller. The time before the
 * check thread starts (initialisation of JMC's classes) is not included. Without {@code
 * totalMillis} nothing is promised about the length of a run that makes progress. The caller interrupts nobody.
 *
 * <p>A cleanup of the program ({@code finally}) that does not end makes the run inconclusive.
 */
@JmcIgnoreInstrumentation
public final class CutoffRun {

    /** What a conclusive verdict rests on; printed with every verdict. */
    public static final String ASSUMPTIONS = "Assumptions: declared states determine the behaviour (O-D) and are"
            + " compared by value (O-val); processes share no Java state (O-iso) and are functions of their answers"
            + " (A-det); local code ends (S); a segment that ends in a failure or a failed assume declares nothing (E);"
            + " guards, equals and hashCode of messages and declared states, and the traversal of containers terminate,"
            + " are deterministic and have no effect that the program can observe (P); the guard of a receive is a"
            + " function of the message alone, for fixed captured values (P). Guards may be retained and reevaluated"
            + " after their receive returns and across reexecution. Their captured inputs must remain unchanged."
            + " Without this premise, executions may be missed even when no diagnostic is reported. SAFE and UNSAFE can"
            + " both be wrong then. Guard reevaluation detects some violations only: passing the checks does not"
            + " establish purity or stable captures. Further assumptions:"
            + " messages and declared states are immutable; the program uses JMC only through the public operations"
            + " of api.mp, without MpThread and MpHarnessAccess, and JmcAssert.check(boolean) (B); no"
            + " VirtualMachineError, asynchronous exception, or LinkageError that concerns a class of JMC is"
            + " swallowed or replaced by the program (R); a LinkageError that ends a process makes the"
            + " run UNKNOWN; the search reaches every terminal graph of the truncated programs, for the"
            + " program's communication model (A-enum, part C); the engine meets its obligations (DESIGN-A 7).";

    private static final long POLL_MILLIS = 50;
    /** Never cleared. */
    private static final AtomicBoolean USED = new AtomicBoolean();

    private CutoffRun() {}

    /**
     * The limits and the declared kinds of failure of a run.
     *
     * @param setupMillis limit of the set-up of the check, at least 1
     * @param iterationMillis limit of each iteration, at least 1
     * @param drainMillis limit of the tear-down, and of each wait for the end of threads, at least 1
     * @param totalMillis limit of the whole run; 0 for none
     * @param failures the classes of throwables that count as failures of the program, besides {@code AssertionError};
     *     {@code LinkageError} and its subclasses are refused, since one may concern a class of JMC
     * @param reportPath the checker's report directory; its files are deleted at the start
     */
    public record Options(long setupMillis, long iterationMillis, long drainMillis, long totalMillis,
                          List<Class<? extends Throwable>> failures, String reportPath) {

        /** Checks the limits and copies the list. */
        public Options {
            if (setupMillis < 1 || iterationMillis < 1 || drainMillis < 1 || totalMillis < 0) {
                throw new IllegalArgumentException("limits must be positive");
            }
            failures = List.copyOf(failures);
            for (Class<? extends Throwable> kind : failures) {
                if (LinkageError.class.isAssignableFrom(kind)) {
                    throw new IllegalArgumentException(kind.getName() + " cannot be declared as a failure");
                }
            }
            Objects.requireNonNull(reportPath, "reportPath");
        }

        /** The defaults: 30 s, 60 s, 10 s, no total limit, {@code AssertionError} only. */
        public static Options defaults() {
            return new Options(30_000, 60_000, 10_000, 0, List.of(), "build/test-results/jmc-report");
        }

        /** These options with other limits of the phases. */
        public Options withLimits(long setup, long iterationLimit, long drain) {
            return new Options(setup, iterationLimit, drain, totalMillis, failures, reportPath);
        }

        /** These options with a limit of the whole run; 0 for none. */
        public Options withTotal(long millis) {
            return new Options(setupMillis, iterationMillis, drainMillis, millis, failures, reportPath);
        }

        /** These options with other declared kinds of failure. */
        public Options withFailures(List<Class<? extends Throwable>> kinds) {
            return new Options(setupMillis, iterationMillis, drainMillis, totalMillis, kinds, reportPath);
        }

        /** These options with another report directory. */
        public Options withReportPath(String path) {
            return new Options(setupMillis, iterationMillis, drainMillis, totalMillis, failures, path);
        }
    }

    /**
     * What SAFE needs, besides that nothing was latched (item R9 of DESIGN-A 10.4). An empty worklist and a finished
     * check are not enough.
     *
     * @param initialised the initialiser returned in the first iteration and passed its test
     * @param noItemInProgress every item taken was counted or dropped
     * @param exhausted the engine found its worklist empty
     * @param completedNormally the check returned without an exception
     * @param gateClosed the gate is closed and no callback is inside
     * @param threadsEnded the threads of the processes, of the scheduler and of the check have ended
     * @param processesNoted in the last iteration, the threads seen are those of the processes created
     * @param strategyOurs the runtime still has the strategy of this run
     */
    public record Certificate(boolean initialised, boolean noItemInProgress, boolean exhausted,
                              boolean completedNormally, boolean gateClosed, boolean threadsEnded,
                              boolean processesNoted, boolean strategyOurs) {

        /** The names of the conditions that do not hold, as in the design. */
        public List<String> missing() {
            List<String> names = new ArrayList<>();
            add(names, initialised, "initialised");
            add(names, noItemInProgress, "itemInProgress");
            add(names, exhausted, "exhausted");
            add(names, completedNormally, "completion");
            add(names, gateClosed, "gate");
            add(names, threadsEnded, "threads");
            add(names, processesNoted, "processes");
            add(names, strategyOurs, "strategy");
            return names;
        }

        private static void add(List<String> names, boolean holds, String name) {
            if (!holds) {
                names.add(name);
            }
        }
    }

    /**
     * The result of a run.
     *
     * @param verdict the verdict
     * @param certificate the conditions for SAFE as they were when the verdict was read
     * @param complete executions in which all processes ended; 0 if the check did not complete
     * @param blocked executions that ended with a process that cannot go on; 0 if the check did not complete
     */
    public record Result(Verdict verdict, Certificate certificate, long complete, long blocked) {}

    /**
     * Makes the engine of a run, on the check thread, within the limit of the set-up. An engine that explores programs,
     * also one that wraps {@link MustStrategy}, must implement {@link CutoffEngine}: without it a failure of a process
     * becomes UNSAFE without a confirmation, which only a test double without a graph may rely on.
     */
    interface EngineFactory {
        SchedulingStrategy create(RunControl control);
    }

    /**
     * Runs a program with the {@code must} engine, once and for all in this JVM, as {@link #run(Runnable, Options,
     * EngineFactory)}.
     *
     * @param init the initialiser
     * @param options the options
     * @return the result
     * @throws IllegalStateException as there; also if the search of shared memory is switched on ({@code
     *     jmc.must.memory}, {@code jmc.agent.readValues}): then the one call of this JVM is not used up
     */
    static Result run(Runnable init, Options options) {
        Objects.requireNonNull(init, "init");
        Objects.requireNonNull(options, "options");
        MustStrategy.refuseSharedMemory();
        return run(init, options, MustStrategy::new);
    }

    /**
     * Runs a program once and for all in this JVM.
     *
     * <p>Refused if debug logging of the runtime is on: it formats objects on the threads of the program. The events of
     * {@code api.mp} are not formatted in any case; this is a second line of defence. It sees the levels as they are
     * now. It is no guarantee: a level can be changed later in the run.
     *
     * @param init the initialiser
     * @param options the options
     * @param factory makes the engine
     * @return the result
     * @throws IllegalStateException if this was called in this JVM before, a check reached the runtime's set-up, debug
     *     logging of the runtime is on, or a class of JMC cannot be initialised. Nothing was run then; the one call of
     *     this JVM is used up
     */
    static Result run(Runnable init, Options options, EngineFactory factory) {
        Objects.requireNonNull(init, "init");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(factory, "factory");
        if (!USED.compareAndSet(false, true)) {
            throw new IllegalStateException("one cutoff run per JVM");
        }
        if (JmcRuntime.strategy() != null) {
            throw new IllegalStateException("a JMC check ran in this JVM before");
        }
        refuseDebugLogging();
        initialiseClasses();
        RunControl control = new RunControl(options, hasAgent());
        FutureTask<Void> check = new FutureTask<>(() -> {
            new JmcModelChecker(configuration(options, factory, control)).check(new InitMain(init, control));
            return null;
        });
        Thread thread = new Thread(check, "jmc-cutoff-check");
        // With it, the threads it makes: a thread of the program that never ends does not keep the JVM alive.
        thread.setDaemon(true);
        long start = System.nanoTime();
        control.phase(RunControl.PhaseKind.SETUP);
        thread.start();
        return supervise(control, options, check, thread, start);
    }

    private static void refuseDebugLogging() {
        for (String name : List.of(JmcRuntime.class.getName(), TaskManager.class.getName(), Scheduler.class.getName(),
                Scheduler.class.getName() + "$SchedulerThread", JmcModelChecker.class.getName(),
                MpThread.class.getName())) {
            if (LogManager.getLogger(name).isDebugEnabled()) {
                throw new IllegalStateException("debug logging is on for " + name);
            }
        }
    }

    /**
     * Initialises the classes that an operation of the API uses, with their member classes. If one were loaded first by
     * a call of a process and that failed, the error would reach the program before the call is marked. Some code
     * is still linked only at its first use, for example the lambdas of the receives and the {@code equals}, {@code
     * hashCode} and {@code toString} of the records in {@code api.mp.sync}; for it (R) and the rule for {@code
     * LinkageError} hold.
     */
    private static void initialiseClasses() {
        try {
            initialise(Class.forName(MpThread.class.getPackageName() + ".ApiCall"));
            initialise(Class.forName(Mutex.class.getPackageName() + ".SyncCall"));
            initialise(Class.forName(Mutex.class.getPackageName() + ".SyncReply"));
            for (Class<?> c : List.of(Channel.class, Nondet.class, MpProcess.class, MpThread.class, Monitors.class,
                    MpHarnessAccess.class, Visibility.class, JmcAssert.class, Annotation.class,
                    CommunicationModel.class, MpMessage.class, Tid.class, JmcRuntime.class, JmcRuntimeEvent.class,
                    Generation.class, TaskManager.class, Scheduler.class, SchedulingChoice.class,
                    MpDeliveryValue.class, MpDeliveryValueAdapter.class, MpFaultValue.class, PrimitiveValue.class,
                    HaltTaskException.class, HaltExecutionException.class, HaltCheckerException.class,
                    JmcUnsupportedEventException.class, TaskNotExists.class, TaskAlreadyPaused.class,
                    ThreadExit.class, LeftoverThreadExit.class, DeclaredState.class, AssertionSummariser.class,
                    Mutex.class, Notify.class, AtomicInteger.class, AtomicReference.class,
                    org.mpi_sws.jmc.api.mp.sync.AtomicBoolean.class, CallMarks.class,
                    TrustedFailures.class, RunControl.class, Verdict.class)) {
                initialise(c);
            }
        } catch (ClassNotFoundException | LinkageError e) {
            throw new IllegalStateException("a class of JMC cannot be initialised", e);
        }
    }

    private static void initialise(Class<?> c) throws ClassNotFoundException {
        Class.forName(c.getName(), true, c.getClassLoader());
        for (Class<?> member : c.getDeclaredClasses()) {
            initialise(member);
        }
    }

    private static JmcCheckerConfiguration configuration(Options options, EngineFactory factory, RunControl control)
            throws JmcCheckerException {
        return new JmcCheckerConfiguration.Builder()
                .strategyConstructor(c -> {
                    control.engine(Objects.requireNonNull(factory.create(control), "engine"));
                    return control;
                })
                .numIterations(0)
                // The builder wants an iteration limit or a timeout; this one never passes.
                .timeout(Duration.ofMillis(Long.MAX_VALUE / 4))
                .debug(false)
                .reportPath(options.reportPath())
                .build();
    }

    /** Waits for the check, always for a limited time (R8), and gives the verdict. */
    private static Result supervise(RunControl control, Options options, FutureTask<Void> check, Thread thread,
                                    long start) {
        boolean interrupted = false;
        boolean done = false;
        Throwable thrown = null;
        // While no limit has passed and the scheduler is not lost: null. After that, when to stop waiting for the
        // check to end by itself.
        Long giveUp = null;
        while (!done && (giveUp == null || System.nanoTime() - giveUp < 0)) {
            try {
                long wait = TimeUnit.MILLISECONDS.toNanos(POLL_MILLIS);
                if (giveUp != null) {
                    wait = Math.min(wait, giveUp - System.nanoTime());
                }
                check.get(wait, TimeUnit.NANOSECONDS);
                done = true;
            } catch (ExecutionException e) {
                done = true;
                thrown = e.getCause();
            } catch (InterruptedException e) {
                interrupted = true;
            } catch (TimeoutException e) {
                // tested below
            }
            if (!done && giveUp == null && control.schedulerLost()) {
                // Reported at once, not at the limit of the iteration. A verdict latched before stays (R7).
                control.latch(Verdict.unknown(Verdict.Reason.SCHEDULER, "the scheduler ended during an iteration"));
                giveUp = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.drainMillis());
            }
            if (!done && giveUp == null) {
                RunControl.PhaseKind over = control.overdue();
                boolean total = options.totalMillis() > 0
                        && System.nanoTime() - start >= TimeUnit.MILLISECONDS.toNanos(options.totalMillis());
                if (over != null || total) {
                    // The next callback of the check sees this and ends it.
                    control.latch(Verdict.unknown(Verdict.Reason.TIME, "limit of " + (over != null ? over : "TOTAL")));
                    giveUp = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.drainMillis());
                }
            }
        }
        control.closeGate();
        boolean ended = false;
        if (done && !control.latched()) {
            // One deadline for all threads together.
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(options.drainMillis());
            ended = control.drain(deadline) && control.ownThreadsEnded(thread, deadline);
            if (!ended) {
                control.latch(Verdict.unknown(Verdict.Reason.CLEANUP, "a thread did not end after the check"));
            }
        }
        Certificate certificate = control.certificate(done && thrown == null, ended);
        control.latch(decide(certificate, thrown));
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        return new Result(control.verdict(), certificate, done ? control.complete() : 0,
                done ? control.blocked() : 0);
    }

    /** The verdict of a run in which nothing was latched. SAFE is given here and nowhere else (R9). */
    static Verdict decide(Certificate certificate, Throwable thrown) {
        List<String> missing = certificate.missing();
        if (missing.isEmpty()) {
            return Verdict.safe();
        }
        String detail = "missing: " + String.join(", ", missing);
        if (thrown instanceof JmcCheckerException) {
            // The checker's own text, e.g. a refused report directory; no throwable of the program reaches it.
            detail += "; " + thrown.getMessage();
        }
        return Verdict.unknown(Verdict.Reason.INCOMPLETE, 0, thrown == null ? null : thrown.getClass().getName(),
                detail);
    }

    /** Whether the JVM was started with a Java agent. One attached later is not seen (assumption B). */
    private static boolean hasAgent() {
        for (String argument : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            if (argument.startsWith("-javaagent")) {
                return true;
            }
        }
        for (String variable : List.of("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")) {
            String value = System.getenv(variable);
            if (value != null && value.contains("-javaagent")) {
                return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- launcher

    /** The exit code of a run that was refused by an exception. */
    static final int REFUSED_CODE = 30;

    /** The exit code of a verdict: 0 SAFE, 10 UNSAFE, 20 UNKNOWN. */
    static int exitCode(Verdict.Kind kind) {
        return switch (kind) {
            case SAFE -> 0;
            case UNSAFE -> 10;
            case UNKNOWN -> 20;
        };
    }

    /** The one result line. */
    static String resultLine(Result r) {
        Verdict v = r.verdict();
        String text = "CUTOFF-RESULT verdict=" + v.kind() + " reason=" + (v.reason() == null ? "-" : v.reason())
                + " process=" + v.process() + " class=" + (v.failureClass() == null ? "-" : v.failureClass())
                + " complete=" + r.complete() + " blocked=" + r.blocked()
                + " missing=" + String.join(",", r.certificate().missing()) + " detail=" + v.detail();
        return text.replace('\n', ' ').replace('\r', ' ');
    }

    /**
     * Prints the assumptions and the result, flushes, and ends the process at once. Not by {@code System.exit}: that
     * runs shutdown hooks, which may be code of the program and may hang.
     */
    static void reportAndHalt(Result r) {
        PrintStream out = System.out;
        out.println(ASSUMPTIONS);
        out.println(resultLine(r));
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(exitCode(r.verdict().kind()));
    }
}
