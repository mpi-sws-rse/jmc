package org.mpi_sws.jmc.strategies.must;

import org.apache.logging.log4j.LogManager;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.Monitors;
import org.mpi_sws.jmc.api.mp.MpHarnessAccess;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.mp.Visibility;
import org.mpi_sws.jmc.api.mp.sync.AtomicInteger;
import org.mpi_sws.jmc.api.mp.sync.AtomicReference;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.api.mp.sync.Notify;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.OneCheck;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.CheckAssumptions;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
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
import org.mpi_sws.jmc.strategies.mp.ApiCallers;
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
import java.util.function.BiFunction;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * One supervised run of a message-passing program, given by an <em>initialiser</em> that creates and starts all
 * processes and does nothing else in JMC. The tool waits for the processes; the initialiser awaits none.
 *
 * <p><b>Prototype.</b> It can be started inside this package only. {@link #run(Runnable, Options)} explores the program
 * with {@code must} ({@link MustStrategy}) up to the causal cutoffs of the key with declared states ({@link
 * KeyMode#DECLARED}): a process whose last event is a cutoff is not resumed in that execution. An engine of its own can
 * be given by an {@link EngineFactory}. {@link #checkDeclarations(Runnable, Options, int)} looks for wrong
 * declarations instead, and gives no verdict.
 *
 * <p><b>One run per JVM.</b> The runtime is static and cannot be shown to be clean afterwards, so a second call is
 * refused. Precondition: no other JMC check ran, runs, or will run in this JVM. A check that reached the set-up of the
 * runtime is detected, an earlier failure of one is not. No other check can begin until the last look is over. If one
 * runs already, {@code run} throws the {@link IllegalStateException} if that check has passed its set-up, or ends while
 * the run waits for it; the run is UNKNOWN(REFUSED) only if the check does not end in time. After the run the process
 * should end by {@link #reportAndHalt}.
 *
 * <p><b>Bound</b> (item R8 of DESIGN-A 10.4). After a phase stops making progress, {@code run} returns within the rest
 * of its limit, plus one poll, plus two times {@code drainMillis}, if the JVM schedules the caller. The time before the
 * check thread starts is not included: the initialisation of JMC's classes, and the wait for the end of another check,
 * at most {@code jmc.reset.threadWaitMillis}, by default 10 s. Without {@code
 * totalMillis} nothing is promised about the length of a run that makes progress. The caller interrupts nobody.
 * If SAFE would be the verdict, the last look for plain threads takes about 1 s more at most, with one exception: it
 * takes the monitors of thread groups and asks each thread for its state and its stack. A program that holds such a
 * monitor for ever, or whose subclass of {@code Thread} overrides these methods and does not return, keeps the caller
 * waiting.
 *
 * <p>A run in which a cleanup of the program ({@code finally}) does not end is not SAFE: it is UNKNOWN, unless a
 * failure was found before.
 *
 * <p><b>Plain threads.</b> The program must not create a {@code java.lang.Thread} of its own. One that lives when an
 * iteration or the run has ended makes the run UNKNOWN(REFUSED). One that calls an operation of {@code api.mp} or
 * {@code JmcAssert.check} before the last look at the end of the run makes it UNKNOWN(CALLER), also if the operation
 * raises no event or fails, or UNKNOWN(LATE_CALLBACK) if the reset comes during the call. Not seen: a thread that ends
 * earlier without such a call, the calls that {@link RunControl#refusePlainThreads} names, and what {@link
 * PlainThreads} names; for them, and for UNSAFE, assumption (B) is needed. A call after the last look changes nothing;
 * nor does one that begins before it and comes to its mark only after it. If JMC refuses the thread during the check,
 * the reason is REFUSED.
 *
 * <p><b>Limits that JMC notes</b> ({@link CheckLimits}), what makes a check incomplete for JMC ({@link
 * JmcRuntime#incomplete()}), and what its result assumes ({@link CheckAssumptions}): SAFE is not given if there is one
 * of them, and neither is NONE_FOUND of {@link #checkDeclarations(Runnable, Options, int)}. A thread for which the user
 * vouches ({@code jmc.threads.vouched}) and that can still run at the end is such a limit, and a replaced class of the
 * JDK that does not show every behaviour. The run is then UNKNOWN(REFUSED), and the check of the declarations
 * INCOMPLETE(REFUSED), with the text of the first limit; without a limit with that of the incomplete check, and else
 * with the assumption; with an agent too, in place of ISOLATION_RUN. UNSAFE and INCONSISTENT stay.
 *
 * <p><b>The agent, and assumption (B)</b> of {@link #ASSUMPTIONS}. Without the JMC agent, calls to unmodelled {@code
 * java.util.concurrent} classes run uncontrolled, and a SAFE verdict does not cover them. With the agent ({@code
 * -javaagent}), the calls that it knows as unmodelled are refused in instrumented classes; whatever it does, the run is
 * UNKNOWN: REFUSED with JMC's text after a refusal, also if the program swallows it, and ISOLATION_RUN in place of a
 * verdict. An agent attached after the start is not seen, and (B) excludes it; what it has recorded as not supported
 * when a failure or the end of the check is decided makes the run UNKNOWN(REFUSED).
 */
@JmcIgnoreInstrumentation
public final class CutoffRun {

    /**
     * What a conclusive verdict rests on; printed with every verdict (DESIGN-A 4.5, 7.1). Each premise has one line,
     * which begins with its label; the last three lines say which of them SAFE, UNSAFE and the counts need.
     */
    public static final String ASSUMPTIONS = ""
            + "Assumptions, not established by the tool:\n"
            + "(A-det) A process is a function of the answers it gets.\n"
            + "(O-iso) Processes share no Java state.\n"
            + "(O-D) The state d of the last checkpoint of each completed segment of a process (the local code up"
            + " to its next request or its end), with the identity of the process and its later answers,"
            + " determines all it does after that segment: requests, messages, later declarations, failure and"
            + " end. The search relies on this: a process is cut, that is, not explored further in that execution,"
            + " once the declared states, the events since then and the pending messages repeat in its causal"
            + " past. The diagnostics do not establish O-D. A violation can hide failures behind a cut and give"
            + " SAFE.\n"
            + "(O-val) Messages and declared states are immutable, and the program cannot tell apart two that JMC"
            + " takes for equal.\n"
            + "(S) Every local segment of a process ends: the code before its first request, between two"
            + " requests, and after the last one.\n"
            + "(E) No checkpoint comes after a failure, that is, a throwable that leaves the body of the process,"
            + " or after a failed assume. A checkpoint before it is allowed, as in checkpoint(s); check(inv(s))."
            + " Cleanup code that runs while JMC unwinds a process is not meant.\n"
            + "(Clean-up) JMC stops a process at a failed assume, at a cut, or at a receive at which it still waits"
            + " when the execution ends. The code that the process runs while JMC then unwinds it is no part of an"
            + " execution: what it does or asks of JMC is not examined. If that code does not end, or leaves a"
            + " thread behind, the run is not SAFE.\n"
            + "(Effectiveness) On every possible message and answer, not only on those seen in this run, local"
            + " code and the computations of (P) terminate, so that receive membership and equality of values are"
            + " decidable (T0 4.4).\n"
            + "(P) Every computation of the program that JMC invokes is pure, terminates, and is deterministic on"
            + " immutable inputs: guards; equals and hashCode of messages and declared states and of everything"
            + " inside them; the traversal of nested values and containers; record accessors; any formatting that"
            + " is kept. Pure means that no later action of a process depends on whether, when, how often, in"
            + " which order or on which thread it was called. The guard of a receive is a function of the message"
            + " alone, for fixed captured values. Guards may be retained and reevaluated after their receive"
            + " returns and across reexecution. Their captured inputs must remain unchanged. Without this premise,"
            + " executions may be missed even when no diagnostic is reported. SAFE and UNSAFE can both be wrong"
            + " then. Guard reevaluation detects some violations only: passing the checks does not establish"
            + " purity or stable captures.\n"
            + "(B) The program is in the supported fragment and uses JMC only through the public operations of"
            + " api.mp, without MpThread and MpHarnessAccess, and JmcAssert.check(boolean[, String]). It creates no"
            + " java.lang.Thread of its own, also not through a pool or a parallel stream.\n"
            + "(R) The program does not swallow or replace a VirtualMachineError, an asynchronous exception, or a"
            + " LinkageError that concerns a class of JMC. A LinkageError that ends a process makes the run"
            + " UNKNOWN.\n"
            + "(A-enum, part C) The search reaches every terminal graph of Q|B, for the program's communication"
            + " model, every B >= 1 and the scheduler next0; Q is the error encoding of the program instrumented"
            + " with its causal history, and Q|B stops each process after B events (DESIGN-A 7.1).\n"
            + "(Engine) The implementation meets O1 to O5, O6.1 to O6.5 and O7 to O11 (DESIGN-A 7). The"
            + " exhaustion certificate does not establish them.\n"
            + "SAFE needs all of these. A finite number of keys is not assumed.\n"
            + "UNSAFE needs only A-det, O-iso, O-val, (B), (R), (P) and the engine's part of Lemma U (DESIGN-A"
            + " 4.5).\n"
            + "That each execution is counted exactly once needs also A-enum (part N), O6.6 and (Q): the values"
            + " of a choice are distinct modulo O-val, as indices are.";

    private static final long POLL_MILLIS = 50;
    /** Never cleared. */
    private static final AtomicBoolean USED = new AtomicBoolean();
    /**
     * For tests only: runs when the check has ended and the verdict is latched, just before the last look ({@link
     * RunControl#lastVerdict}). No limit of the run holds for it.
     */
    static volatile Runnable beforeTheLastLook = () -> { };
    /** For tests only: runs when SAFE would be the verdict, just before the look for plain threads. */
    static volatile Runnable beforeTheLook = () -> { };

    private CutoffRun() {}

    /**
     * The limits and the declared kinds of failure of a run.
     *
     * <p>The time limits are those of a phase: the set-up, each iteration, and the tear-down. The last search for
     * further work, which finds none, has the limit of an iteration too. By default nothing limits the whole run: one
     * with k iterations can take about k times {@code iterationMillis}. {@link #withTotal} sets a limit for it, from
     * the start of the check. What item R8 promises is an end after a phase stops making progress, not a length of the
     * run.
     *
     * @param setupMillis limit of the set-up of the check, at least 1
     * @param iterationMillis limit of each iteration, at least 1
     * @param drainMillis limit of the tear-down, and of each wait for the end of threads, at least 1
     * @param totalMillis limit of the whole run; 0 for none
     * @param failures the classes of throwables that count as failures of the program, besides {@code AssertionError};
     *     {@code LinkageError} and its subclasses are refused, since one may concern a class of JMC
     * @param reportPath the checker's report directory; its files are deleted at the start
     * @param maxEvents the largest number of sends, receives and choices of one execution, at least 0; an execution
     *     that would go on beyond it makes the run inconclusive (DESIGN-A 4.5, <em>Event budget</em>)
     */
    public record Options(long setupMillis, long iterationMillis, long drainMillis, long totalMillis,
                          List<Class<? extends Throwable>> failures, String reportPath, long maxEvents) {

        /** Checks the limits and copies the list. */
        public Options {
            if (setupMillis < 1 || iterationMillis < 1 || drainMillis < 1 || totalMillis < 0) {
                throw new IllegalArgumentException("limits must be positive");
            }
            if (maxEvents < 0) {
                throw new IllegalArgumentException("the event budget must not be negative");
            }
            failures = List.copyOf(failures);
            // JMC refuses by a JmcUnsupportedFeatureException, a RuntimeException, so it can be of a declared kind. It
            // gives no UNSAFE: the run is told of a refusal before the exception is thrown (RunControl.noteRefusal).
            for (Class<? extends Throwable> kind : failures) {
                if (LinkageError.class.isAssignableFrom(kind)) {
                    throw new IllegalArgumentException(kind.getName() + " cannot be declared as a failure");
                }
            }
            Objects.requireNonNull(reportPath, "reportPath");
        }

        /** The defaults: 30 s, 60 s, 10 s, no total limit, {@code AssertionError} only, 100,000 events. */
        public static Options defaults() {
            return new Options(30_000, 60_000, 10_000, 0, List.of(), "build/test-results/jmc-report",
                    100_000);
        }

        /** These options with other limits of the phases. */
        public Options withLimits(long setup, long iterationLimit, long drain) {
            return new Options(setup, iterationLimit, drain, totalMillis, failures, reportPath, maxEvents);
        }

        /** These options with a limit of the whole run; 0 for none. */
        public Options withTotal(long millis) {
            return new Options(setupMillis, iterationMillis, drainMillis, millis, failures, reportPath, maxEvents);
        }

        /** These options with other declared kinds of failure. */
        public Options withFailures(List<Class<? extends Throwable>> kinds) {
            return new Options(setupMillis, iterationMillis, drainMillis, totalMillis, kinds, reportPath,
                    maxEvents);
        }

        /** These options with another report directory. */
        public Options withReportPath(String path) {
            return new Options(setupMillis, iterationMillis, drainMillis, totalMillis, failures, path, maxEvents);
        }

        /** These options with another event budget. */
        public Options withMaxEvents(long events) {
            return new Options(setupMillis, iterationMillis, drainMillis, totalMillis, failures, reportPath, events);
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
     * @param threadsEnded the threads of the processes and of the check have ended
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
     * The result of a run. Every iteration that ended normally is in exactly one of the three counts (DESIGN-A 4.3).
     *
     * @param verdict the verdict
     * @param certificate the conditions for SAFE as they were when the verdict was read
     * @param complete executions in which all processes ended; 0 if the check did not complete
     * @param blocked executions that ended with a process that cannot go on, and with none cut; 0 if the check did not
     *     complete
     * @param cut executions that ended with a process that was not continued after a cutoff; 0 if the check did not
     *     complete
     * @param receiveDeadlock those of {@code blocked} with a process stuck at a receive, each a deadlock of the
     *     program; others may be at a failed assume
     * @param assumeOnly those of {@code blocked} in which every process that has not ended is at a failed assume;
     *     {@code blocked} is the sum of the two
     * @param failure for UNSAFE what was executed up to the failure; {@code null} for the other verdicts, and if the
     *     engine gives no causal prefix, as only test doubles do
     */
    public record Result(Verdict verdict, Certificate certificate, long complete, long blocked, long cut,
                         long receiveDeadlock, long assumeOnly, FailureRecord failure) {}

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
        return start(init, options, factory, 0, (control, result) -> result);
    }

    /** Starts and supervises a run; {@code bound} is 0 for a cutoff run, and positive for a declaration check. */
    private static <T> T start(Runnable init, Options options, EngineFactory factory, int bound,
                               BiFunction<RunControl, Result, T> result) {
        Objects.requireNonNull(init, "init");
        Objects.requireNonNull(options, "options");
        Objects.requireNonNull(factory, "factory");
        if (!USED.compareAndSet(false, true)) {
            noteAttempt();
            throw new IllegalStateException("one cutoff run per JVM");
        }
        refuseAfterACheck();
        refuseDebugLogging();
        initialiseClasses();
        RunControl control = new RunControl(options, hasAgent(), bound);
        Result supervised;
        // Up to the last look: another check that begins would delete what JMC has noted for this one.
        try (OneCheck.Hold hold = OneCheck.hold()) {
            refuseAfterACheck();
            FutureTask<JmcModelCheckerReport> check = new FutureTask<>(() -> new JmcModelChecker(
                    configuration(options, factory, control)).check(new InitMain(init, control), hold));
            Thread thread = new Thread(check, "jmc-cutoff-check");
            // With it, the threads it makes: a thread of the program that never ends does not keep the JVM alive.
            thread.setDaemon(true);
            long start = System.nanoTime();
            control.watchPlainThreads(thread);
            ApiCallers.watch(control);
            control.phase(RunControl.PhaseKind.SETUP);
            // This thread waits with a time limit, so the checker would take it for a thread of the program. Closed
            // before it returns to the caller, whose code can be the user's.
            try (JmcRefusal.Supervision open = JmcRefusal.supervise()) {
                thread.start();
                supervised = supervise(control, options, check, thread, start);
            }
        } catch (JmcCheckerException e) {
            // Only of the hold: another check runs. Nothing of this run has begun.
            Certificate none = control.certificate(false, false);
            supervised = new Result(decide(none, e), none, 0, 0, 0, 0, 0, null);
        }
        return result.apply(control, supervised);
    }

    /**
     * As {@link OneCheck} does for a check: the caller can be a thread of the program that runs. It is a limit of the
     * check that runs, up to the last look at its notes, which can come after the end of the check; so the note is made
     * whether or not a check runs. One made while no program runs is lost: the next check deletes it.
     */
    private static void noteAttempt() {
        CheckLimits.note("the thread \"" + Thread.currentThread().getName() + "\" tried to begin a cutoff run during"
                + " this check; if the program of this check has started that thread, what the thread does in the"
                + " program is not covered");
    }

    private static void refuseAfterACheck() {
        if (JmcRuntime.strategy() != null) {
            noteAttempt();
            throw new IllegalStateException("a JMC check ran in this JVM before");
        }
    }

    /**
     * The bounded next-action consistency check (DESIGN-A 4.6), instead of a cutoff run: {@link #checkDeclarations(
     * Runnable, Options, int, EngineFactory)} with the {@code must} engine.
     *
     * @param init the initialiser
     * @param options the options
     * @param bound the number of events of its own after which a process is held, at least 1
     * @return the result, which is no verdict on safety
     * @throws IllegalArgumentException if the bound is not positive; the one call of this JVM is not used up
     * @throws IllegalStateException as {@link #run(Runnable, Options)}
     */
    static DeclarationCheck checkDeclarations(Runnable init, Options options, int bound) {
        Objects.requireNonNull(init, "init");
        Objects.requireNonNull(options, "options");
        requirePositive(bound);
        MustStrategy.refuseSharedMemory();
        return checkDeclarations(init, options, bound, MustStrategy::new);
    }

    /**
     * The check with an engine of its own. The engine finds the bound at its control ({@link RunControl#bound}). It
     * shares with {@link #run(Runnable, Options, EngineFactory)} the one call of this JVM, the limits, the supervision
     * and the refusals; the event budget counts too. If the engine reports a wrong declaration by the diagnostic of the
     * cutoff test ({@link RunControl#inconsistentDeclaration}), which gives no two traces, the outcome is {@code
     * INCOMPLETE} with the reason {@code DECLARATION}; the engine of {@code must} does not do so in a check.
     *
     * @throws IllegalArgumentException if the bound is not positive; the one call of this JVM is not used up
     * @throws IllegalStateException as there
     */
    static DeclarationCheck checkDeclarations(Runnable init, Options options, int bound, EngineFactory factory) {
        requirePositive(bound);
        return start(init, options, factory, bound, CutoffRun::checked);
    }

    private static void requirePositive(int bound) {
        if (bound < 1) {
            throw new IllegalArgumentException("the bound must be positive");
        }
    }

    /**
     * The result of a check from the way its run ended (DESIGN-A 4.6). The run has no definite verdict to give: a
     * failure latches nothing, and SAFE stands here for a finished search with the certificate, and does not leave this
     * method.
     */
    private static DeclarationCheck checked(RunControl control, Result r) {
        Verdict v = r.verdict();
        List<DeclarationCheck.Truncated> truncated = control.truncated();
        DeclarationCheck.Outcome outcome = DeclarationCheck.Outcome.INCOMPLETE;
        DeclarationCheck.Inconsistency inconsistency = null;
        DeclarationCheck.Stop stop = null;
        if (v.reason() == Verdict.Reason.DECLARATION && control.inconsistency() != null) {
            outcome = DeclarationCheck.Outcome.INCONSISTENT;
            inconsistency = control.inconsistency();
        } else if (v.kind() == Verdict.Kind.SAFE && truncated.isEmpty()) {
            outcome = DeclarationCheck.Outcome.NONE_FOUND;
        } else if (v.kind() == Verdict.Kind.UNKNOWN) {
            stop = new DeclarationCheck.Stop(v.reason(), v.process(), v.failureClass(), v.detail());
        } else {
            stop = new DeclarationCheck.Stop(Verdict.Reason.ENGINE, v.process(), v.failureClass(),
                    "the run ended in a way that a check does not have");
        }
        return new DeclarationCheck(outcome, control.bound(), inconsistency, stop, truncated, control.failuresSeen(),
                r.certificate(), r.complete(), r.blocked(), r.cut(), control.segments(), control.keys(),
                control.declarations());
    }

    private static void refuseDebugLogging() {
        for (String name : List.of(JmcRuntime.class.getName(), TaskManager.class.getName(), Scheduler.class.getName(),
                JmcModelChecker.class.getName(), MpThread.class.getName())) {
            if (LogManager.getLogger(name).isDebugEnabled()) {
                throw new IllegalStateException("debug logging is on for " + name);
            }
        }
    }

    /**
     * Initialises the classes that an operation of the API uses, with their member classes. If one were loaded first by
     * a call of a process and that failed, the error would reach the program before the call is marked.
     *
     * <p><b>What this does not cover.</b> Some code is linked only at its first use ({@code invokedynamic}: lambdas,
     * method references, record methods, string concatenation), outside a bracket. For it assumption (R) is needed: the
     * program does not swallow or replace a {@code LinkageError} that concerns a class of JMC. The full list, 67 items:
     *
     * <ul>
     *   <li>10 in {@link Channel}: the guard {@code m -> true} of {@code recv} and of {@code tryRecv} without a guard;
     *       the lambdas of the typed forms; {@code type::isInstance}; {@code type::cast} of {@code tryRecv}, after the
     *       call has ended;
     *   <li>39: {@code equals}, {@code hashCode} and {@code toString} of each of the 13 records of {@code api.mp.sync};
     *   <li>6: the same three methods of {@code Monitors.Notification.Send} and {@code Monitors.Notification.Recv};
     *   <li>5: the outer lambda in {@code create} of {@code Mutex}, {@code Notify}, {@code AtomicInteger}, {@code
     *       AtomicBoolean} and {@code AtomicReference}; a cutoff run refuses these objects anyway;
     *   <li>2: {@code Tid.toString}, with and without a role;
     *   <li>1: the text of the refusal in {@code Nondet.chooseIndex(0)};
     *   <li>4: the texts of the refusals in {@link SymInt} (a product that is not linear; an accessor of the wrong
     *       kind) and in {@link SymBool} ({@code constantValue} of a formula that is no constant; an accessor of the
     *       wrong kind).
     * </ul>
     *
     * <p>If such a linkage fails and the program swallows the error, the run can say SAFE, and UNSAFE if the program
     * then fails an assertion. If the error leaves the body, the run says UNKNOWN(LINKAGE). In the measurement of the
     * list the failure was forced; no natural trigger is known. Class files have no such gap: each one that a process
     * loads first is loaded inside a bracket.
     */
    private static void initialiseClasses() {
        try {
            initialise(Class.forName(MpThread.class.getPackageName() + ".ApiCall"));
            initialise(Class.forName(Mutex.class.getPackageName() + ".SyncCall"));
            initialise(Class.forName(Mutex.class.getPackageName() + ".SyncReply"));
            initialise(Class.forName(JmcRuntime.class.getPackageName() + ".SharedArrays"));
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
                    ApiCallers.class, TrustedFailures.class, RunControl.class, Verdict.class, FailureRecord.class,
                    DeclarationCheck.class, SegmentTable.class)) {
                initialise(c);
            }
            for (Class<?> c : List.of(Symbolic.class, SymInt.class, SymBool.class, MpLabel.Constraint.class)) {
                // Fails if a member class cannot be loaded; getNestMembers leaves such a class out.
                initialise(c);
                // All classes of the source file, by the list in the class file: also those that only the compiler
                // names, such as that of a switch over an enum, which getDeclaredClasses leaves out.
                for (Class<?> member : c.getNestMembers()) {
                    Class.forName(member.getName(), true, member.getClassLoader());
                }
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
                // No limit of the checker on the events of an execution: the cutoff mode has its own budget
                // (Options.maxEvents), and the checker's would end main under it, whatever jmc.maxEvents says.
                .maxEvents(0)
                .debug(false)
                .reportPath(options.reportPath())
                .build();
    }

    /** Waits for the check, always for a limited time (R8), and gives the verdict. */
    private static Result supervise(RunControl control, Options options, FutureTask<JmcModelCheckerReport> check,
                                    Thread thread, long start) {
        boolean interrupted = false;
        boolean done = false;
        Throwable thrown = null;
        JmcModelCheckerReport report = null;
        // While no limit has passed and the scheduler is not lost: null. After that, when to stop waiting for the
        // check to end by itself.
        Long giveUp = null;
        while (!done && (giveUp == null || System.nanoTime() - giveUp < 0)) {
            try {
                long wait = TimeUnit.MILLISECONDS.toNanos(POLL_MILLIS);
                if (giveUp != null) {
                    wait = Math.min(wait, giveUp - System.nanoTime());
                }
                report = check.get(wait, TimeUnit.NANOSECONDS);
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
                control.latch(Verdict.unknown(Verdict.Reason.SCHEDULER, "a scheduling step failed"));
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
            control.refusePlainThreads();
        }
        Certificate certificate = control.certificate(done && thrown == null, ended);
        Verdict decided = decide(certificate, thrown);
        if (decided.kind() == Verdict.Kind.SAFE && !control.latched()) {
            // The checker has asked the same, but on the thread of the check: one that waited for its end was at rest.
            // The order is: this look, the latch, the last look. If no thread is left now, each call of a plain thread
            // has come to its mark, which lastVerdict() reads.
            beforeTheLook.run();
            String left = JmcRefusal.plainThreadLeft();
            // The notes of the check are in its report. The limits that JMC keeps are read too, for what is noted after
            // the report, as by the look itself.
            List<String> limits = report.getLimits().isEmpty() ? CheckLimits.noted() : report.getLimits();
            String incomplete = report.getIncomplete();
            String assumption = report.getAssumption();
            if (left != null) {
                control.latch(Verdict.unknown(Verdict.Reason.REFUSED, left));
            } else if (!limits.isEmpty()) {
                // The look itself notes one for a thread that the user vouches for.
                control.latch(Verdict.unknown(Verdict.Reason.REFUSED,
                        "SAFE would hold only under a limit: " + limits.get(0)));
            } else if (incomplete != null) {
                control.latch(Verdict.unknown(Verdict.Reason.REFUSED,
                        "SAFE would hold only for an incomplete check: " + incomplete));
            } else if (assumption != null) {
                control.latch(Verdict.unknown(Verdict.Reason.REFUSED,
                        "SAFE would hold only under an assumption: " + assumption));
            }
        }
        control.latch(decided);
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
        long complete = done ? control.complete() : 0;
        long blocked = done ? control.blocked() : 0;
        long cut = done ? control.cutCount() : 0;
        long receiveDeadlock = done ? control.receiveDeadlock() : 0;
        long assumeOnly = done ? control.assumeOnly() : 0;
        FailureRecord failure = control.verdict().kind() == Verdict.Kind.UNSAFE ? control.failure() : null;
        beforeTheLastLook.run();
        // The last step: a call of a plain thread that comes to its mark before it is still seen.
        return new Result(control.lastVerdict(), certificate, complete, blocked, cut, receiveDeadlock, assumeOnly,
                failure);
    }

    /** The verdict of a run in which nothing was latched. SAFE is given here and nowhere else (R9). */
    static Verdict decide(Certificate certificate, Throwable thrown) {
        List<String> missing = certificate.missing();
        if (missing.isEmpty()) {
            return Verdict.safe();
        }
        if (thrown instanceof JmcCheckerException
                && thrown.getCause() instanceof JmcUnsupportedFeatureException refusal) {
            return Verdict.unknown(Verdict.Reason.REFUSED, refusal.getMessage());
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

    /**
     * The exit code of a verdict: 0 SAFE, 10 UNSAFE, 20 UNKNOWN. 0 means SAFE under the premises that are
     * printed ({@link #ASSUMPTIONS}); a caller must not take it for a verdict without conditions.
     */
    static int exitCode(Verdict.Kind kind) {
        return switch (kind) {
            case SAFE -> 0;
            case UNSAFE -> 10;
            case UNKNOWN -> 20;
        };
    }

    /** The labels of {@link #ASSUMPTIONS}, each with its parentheses, in their order. */
    static String labels() {
        return Pattern.compile("^\\([^)]*\\)", Pattern.MULTILINE).matcher(ASSUMPTIONS).results().map(MatchResult::group)
                .collect(Collectors.joining(", "));
    }

    /**
     * The one result line. For SAFE it ends with "assuming" and the labels of {@link #ASSUMPTIONS}, whose text is
     * printed above it. They come after the last field, so a reader of the fields finds the same as before.
     */
    static String resultLine(Result r) {
        Verdict v = r.verdict();
        String text = "CUTOFF-RESULT verdict=" + v.kind() + " reason=" + (v.reason() == null ? "-" : v.reason())
                + " process=" + v.process() + " class=" + (v.failureClass() == null ? "-" : v.failureClass())
                + " complete=" + r.complete() + " blocked=" + r.blocked() + " cut=" + r.cut()
                + " receiveDeadlock=" + r.receiveDeadlock() + " assumeOnly=" + r.assumeOnly()
                + " missing=" + String.join(",", r.certificate().missing()) + " detail=" + v.detail()
                + (v.kind() == Verdict.Kind.SAFE ? " assuming " + labels() : "");
        return text.replace('\n', ' ').replace('\r', ' ');
    }

    /**
     * Prints the assumptions, the failure record without messages and states, and the result, flushes, and ends the
     * process at once. Not by {@code System.exit}: that runs shutdown hooks, which may be code of the program and may
     * hang.
     */
    static void reportAndHalt(Result r) {
        PrintStream out = System.out;
        out.println(ASSUMPTIONS);
        if (r.failure() != null) {
            r.failure().lines().forEach(out::println);
        }
        out.println(resultLine(r));
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(exitCode(r.verdict().kind()));
    }

    /**
     * The exit code of a declaration check: 40 nothing found, 41 inconsistent, 42 incomplete; none is a verdict's.
     * Failures of the program that were seen do not change it.
     */
    static int exitCode(DeclarationCheck.Outcome outcome) {
        return switch (outcome) {
            case NONE_FOUND -> 40;
            case INCONSISTENT -> 41;
            case INCOMPLETE -> 42;
        };
    }

    /** Prints the result of a declaration check, flushes, and ends the process at once, as for a {@link Result}. */
    static void reportAndHalt(DeclarationCheck r) {
        r.lines().forEach(System.out::println);
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(exitCode(r.outcome()));
    }
}
