package org.mpi_sws.jmc.checker;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.CheckAssumptions;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeConfiguration;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.RegionProfiler;
import org.mpi_sws.jmc.runtime.StaticInitOrder;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.solver.SolverUtil;
import org.mpi_sws.jmc.strategies.ExecutionReportingStrategy;
import org.mpi_sws.jmc.strategies.ReplayableSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.estimation.EstimationStrategy;
import org.mpi_sws.jmc.strategies.state.HeapWatch;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.util.ExceptionUtil;

import java.util.List;

/**
 * Manages a JMC model-checking run from start to finish.
 *
 * <p>Given a {@link JmcCheckerConfiguration} and a {@link JmcTestTarget} (the program under test),
 * {@code JmcModelChecker} derives a runtime configuration, sets up the {@link JmcRuntime}, and drives
 * the exploration loop — running the target once per iteration under the runtime's control until the
 * iteration budget or timeout is reached, or a violation is found. It collects the outcome into a
 * {@link JmcModelCheckerReport} and maps the runtime's halt signals ({@link HaltTaskException}, {@link
 * HaltExecutionException}, {@link HaltCheckerException}) onto the checker's {@link JmcCheckerException}
 * hierarchy. It is invoked from the JUnit integration via {@code JmcTestExecutor}; the checker itself
 * has no dependency on JUnit or reflection, seeing only a {@link JmcTestTarget}.
 */
public class JmcModelChecker {

    /** Logger for run-level progress and error reporting. */
    private static final Logger LOGGER = LogManager.getLogger(JmcModelChecker.class);

    /**
     * The system property that sets when the checker ends a check because the heap of the JVM is nearly full: a
     * percentage of the greatest heap size, from 1 to 100; 0 turns the check off. Without it the limit is 90. The
     * heap is looked at between two iterations; while less than the limit is in use that costs two calls of the
     * runtime. From the limit on, one collection is asked for, and the check ends if the part in use is still
     * within 10 points of the limit. A strategy that watches the heap itself ({@code mp-state}) is left alone.
     * A JVM that ignores requests for a collection ({@code -XX:+DisableExplicitGC}) makes garbage count as in use,
     * so the check can end there although a collection would have made room. The workers of a split check turn
     * the check off: each is a JVM of its own that reports a full heap in its own way, and an end as incomplete
     * here would not be carried into the result of the split.
     */
    public static final String HEAP_PROPERTY = "jmc.maxHeapPercent";

    /**
     * What the report says when the checker ended the check because the heap was nearly full, before every
     * execution that was asked for had run or every execution had been explored; the number of executions that
     * ran follows it.
     */
    public static final String ENDED_BY_THE_HEAP =
            "the check ended early because the heap was nearly full; give the JVM more memory (-Xmx) or bound the"
                    + " check";

    /**
     * Whether a strategy claims to explore every execution, so that its answer to {@link
     * SchedulingStrategy#hasUnexplored} says whether a check that ends early is incomplete. A strategy that samples
     * leaves the default of that method, which answers no for another reason: it never claims to be complete. An
     * estimation answers no too, since its iterations are trials.
     *
     * @param strategy the strategy of the check
     * @return whether the strategy defines {@code hasUnexplored} itself
     */
    public static boolean exploresEveryExecution(SchedulingStrategy strategy) {
        if (strategy instanceof MeasureGraphCoverageStrategy coverage) {
            strategy = coverage.measured();
        }
        if (strategy instanceof EstimationStrategy) {
            return false;
        }
        try {
            return strategy.getClass().getMethod("hasUnexplored").getDeclaringClass() != SchedulingStrategy.class;
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tells when the heap is nearly full of what the strategy keeps; asked between two iterations. */
    private final HeapWatch heap = HeapWatch.ofJvm(HEAP_PROPERTY);

    /** The immutable configuration driving this run (iterations, strategy, timeout, ...). */
    private final JmcCheckerConfiguration config;

    /**
     * Constructs a new JMC model checker with the given configuration.
     *
     * @param config the configuration to use
     */
    public JmcModelChecker(JmcCheckerConfiguration config) {
        this.config = config;
    }

    /**
     * Offers an assertion failure of the current iteration to the strategy.
     *
     * @param failure the assertion failure
     * @return whether the strategy has taken over the failure (see {@link
     *     ExecutionReportingStrategy#deferFailure})
     */
    private static boolean deferredToStrategy(Throwable failure) {
        return JmcRuntime.strategy() instanceof ExecutionReportingStrategy
                && ((ExecutionReportingStrategy) JmcRuntime.strategy()).deferFailure(failure);
    }

    /**
     * Offers a throwable of the current iteration that is not an assertion failure to the
     * strategy. A halt of the checker is not offered.
     *
     * @param failure the throwable
     * @return whether the strategy has taken it over (see {@link
     *     ExecutionReportingStrategy#deferOtherFailure})
     */
    private static boolean otherDeferredToStrategy(Throwable failure) {
        return !(failure instanceof HaltCheckerException)
                && JmcRuntime.strategy() instanceof ExecutionReportingStrategy
                && ((ExecutionReportingStrategy) JmcRuntime.strategy()).deferOtherFailure(failure);
    }

    /**
     * The text of an assertion failure of the current iteration, asked for once. The text is a
     * method that the class of the failure can override: code of the program, which runs here
     * while the run is live, and a strategy can halt it. The strategy {@code jmt} does so if
     * the text waits for a monitor that another thread holds for good. The halt must not leave
     * the handling of the failure and be reported in its place: the failure is then named by
     * its class.
     *
     * <p>A text that returns another string each time it is asked is reported with the first
     * one. Not covered: a text that waits and is not halted (the check does not end), and a
     * text that throws anything but a halt (that exception takes the place of the failure, as
     * before).
     *
     * @param failure the assertion failure
     * @return its text, or the name of its class if the text was halted
     */
    private static String textOf(Throwable failure) {
        try {
            return failure.getMessage();
        } catch (HaltExecutionException | HaltTaskException halted) {
            // Only the names of the classes: the halt can be of a class of the program too.
            LOGGER.debug(
                    "The text of the failure {} was halted by {}",
                    failure.getClass().getName(),
                    halted.getClass().getName());
            return failure.getClass().getName();
        }
    }

    /**
     * The failure of the current iteration that a task recorded ({@link JmcRuntime#taskFailed}):
     * one other than main, or main if it caught a failure of the strategy. Returned as the halt
     * that ends the checking. Asked once per iteration, before the iteration is reset and however
     * it ended; the record of the iteration is closed by it.
     *
     * <p>A failed assertion of the program is offered to a strategy that reports failures
     * itself ({@link ExecutionReportingStrategy#deferFailure}) and left to it if it takes it,
     * as a failed assertion of the main task is: such a strategy decides whether the run of
     * this iteration is an execution of the program. Any other error, a refused operation and
     * an error of the strategy are not offered.
     *
     * <p>If the checker reports a failure of the main task for the iteration, that failure is
     * the one reported and the failure of the other task is logged only. A failed assertion of
     * main that a strategy took over does not count: the failure of the other task is handled
     * as if main had not failed.
     *
     * <p>Not reported: the failure of a task that was not scheduled before the iteration
     * ended, and what a task throws after the runtime told it to stop.
     *
     * @param iteration the current iteration
     * @param report the report, which gets the iteration and the message of the failure
     * @param mainFailed whether the checker reports a failure of the main task
     * @return the halt to throw after the reset, or {@code null} if there is none to throw
     */
    private static HaltCheckerException failureOfATask(
            int iteration, JmcModelCheckerReport report, boolean mainFailed) {
        JmcRuntime.TaskFailure failed = JmcRuntime.taskFailure();
        if (failed == null) {
            return null;
        }
        String message =
                failed.who()
                        + " failed in iteration "
                        + iteration
                        + ": "
                        + failed.text();
        if (mainFailed) {
            LOGGER.error("{} (reported: the failure of the main task)", message);
            return null;
        }
        Throwable error = failed.error();
        try {
            if (error instanceof AssertionError && deferredToStrategy(error)) {
                LOGGER.debug("{}: failure left to the strategy", failed.who());
                return null;
            }
        } catch (RuntimeException | Error thrownByTheStrategy) {
            // Not taken over: the failure is reported here.
            LOGGER.warn("The strategy could not be offered the failure of a task");
        }
        report.setErrorIteration(iteration);
        report.setErrorMessage(message);
        LOGGER.error(message);
        try {
            JmcRuntime.recordTrace();
        } catch (RuntimeException | Error traceFailure) {
            LOGGER.warn("The trace of iteration {} could not be recorded", iteration);
        }
        return HaltCheckerException.error(message, error);
    }

    /** In a replay that the main task fails itself: logs the failure of another task. */
    private static void logFailureOfATask() {
        if (JmcRefusal.refused() != null) {
            // The refusal is what the replay reports; another failure can be its consequence.
            return;
        }
        JmcRuntime.TaskFailure failed = JmcRuntime.taskFailure();
        if (failed != null) {
            LOGGER.error("{} failed: {}", failed.who(), failed.text());
        }
    }

    /**
     * In a replay: logs the failure that a task recorded (see {@link #failureOfATask}), and puts it into the
     * report.
     *
     * @param report the report of the replay
     * @return {@code true} if a task recorded a failure
     */
    private static boolean reportFailureOfATask(JmcModelCheckerReport report, Throwable[] cause) {
        if (JmcRefusal.refused() != null) {
            // The refusal is what the replay reports; another failure can be its consequence.
            return false;
        }
        JmcRuntime.TaskFailure failed = JmcRuntime.taskFailure();
        if (failed == null) {
            return false;
        }
        String message = failed.who() + " failed: " + failed.text();
        report.setErrorMessage(message);
        cause[0] = failed.error();
        LOGGER.error(message);
        return true;
    }

    /**
     * Lets the strategy report what it holds for the iteration that has just been reset. Called
     * where the checker ends the checking after an iteration that did not fail: no iteration
     * follows from which the strategy could report it.
     *
     * @throws HaltCheckerException an error, if the strategy holds a failure (see {@link
     *     ExecutionReportingStrategy#reportLastIteration})
     */
    private static void reportLastIteration() throws HaltCheckerException {
        if (JmcRuntime.strategy() instanceof ExecutionReportingStrategy) {
            ((ExecutionReportingStrategy) JmcRuntime.strategy()).reportLastIteration();
        }
    }

    /**
     * Runs the full model-checking exploration for a test target and returns its report.
     *
     * <p>Derives a {@link JmcRuntimeConfiguration} from {@link #config} (instantiating the scheduling
     * strategy), sets up the {@link JmcRuntime}, and repeatedly: initializes an iteration, invokes the
     * target (one interleaving), reports a {@code FINISH_EVENT} for the main task, and resets. The loop
     * handles the runtime's halt signals — a {@link HaltTaskException} is logged and the run continues;
     * a {@link HaltExecutionException} requesting re-execution is retried without being counted,
     * unless the execution ended in a deadlock, while
     * other flavors are recorded as errors; a plain assertion error triggers {@link
     * JmcRuntime#recordTrace()} and ends the run as a bug. Iteration count and timeout are checked each
     * pass, raising {@link HaltCheckerException#ok()} / {@link HaltCheckerException#timeout()} to stop;
     * a failure that the strategy holds for the last iteration takes their place (see {@link
     * ExecutionReportingStrategy#reportLastIteration}). If the program throws one of the two itself, the
     * check ends there, and it is incomplete.
     * On normal completion or timeout the report is finalized; other failures are rethrown as {@link
     * JmcCheckerException}. Once set up, the runtime is always torn down. (This method does not itself
     * perform bytecode instrumentation — that is done by the agent at class load.)
     *
     * <p>Two checks at the same time in one JVM are not supported: they would share the runtime and
     * the symbolic solver. The second one waits for the first and is refused if that does not end. A check
     * may follow another one; it starts with an empty solver.
     *
     * @param target the test target to check (its {@code invoke()} runs the instrumented program)
     * @return the report generated by the model checker
     * @throws JmcCheckerException if model checking fails (a violation, an unexpected error, or an
     *     invalid configuration surfaced while deriving the runtime configuration)
     */
    public JmcModelCheckerReport check(JmcTestTarget target) throws JmcCheckerException {
        try (OneCheck.Hold hold = OneCheck.hold()) {
            return check(target, hold);
        }
    }

    /**
     * As {@link #check(JmcTestTarget)}, for a tool that keeps other checks out during several of its own.
     *
     * @param target the test target to check
     * @param hold what the tool has got from {@link OneCheck#hold()}; it stays open
     * @return the report generated by the model checker
     * @throws JmcCheckerException as {@link #check(JmcTestTarget)}, and if a check runs under the hold already
     */
    public JmcModelCheckerReport check(JmcTestTarget target, OneCheck.Hold hold) throws JmcCheckerException {
        Runnable end = hold.begin();
        try {
            return checkAlone(target);
        } finally {
            end.run();
        }
    }

    private JmcModelCheckerReport checkAlone(JmcTestTarget target) throws JmcCheckerException {
        JmcRuntimeConfiguration runtimeConfig = config.toRuntimeConfiguration();
        JmcModelCheckerReport report = new JmcModelCheckerReport(runtimeConfig.getReportPath());
        report.setupReportPath(config.getWipeReportPath());
        long startTime = System.currentTimeMillis();
        long timeoutMarker = 0L;
        if (config.getTimeout() != null) {
            timeoutMarker = startTime + config.getTimeout().toMillis();
        }
        emptySolvers();
        CheckAssumptions.begin();
        OneCheck.beginLimits();
        // Before the set-up: from then on the runtime takes a thread that it does not know for a task.
        JmcRefusal.begin();
        boolean setUp = false;
        try {
            JmcRuntime.setup(runtimeConfig);
            setUp = true;
        } catch (JmcUnsupportedFeatureException e) {
            throw new JmcCheckerException(e.getMessage(), e);
        } finally {
            if (!setUp) {
                JmcRefusal.end();
            }
        }
        int numIterations = config.getNumIterations();
        int iteration = 0;
        // Number of iterations for which initIteration returned, i.e. that actually ran. The loop
        // counter alone cannot give this, because a strategy may end the run from initIteration.
        int completedIterations = 0;
        // Whether the checking ended without a failure.
        boolean passed = false;
        RegionProfiler.begin();
        // For every result, also that of a check that fails or is stopped.
        String premise = JmcRuntime.strategy().premise();
        report.setPremise(premise);
        try {
            LOGGER.info("JMC checker started");
            while (true) {
                boolean successfulIteration = true;
                boolean started = false;
                // Whether the checker reports a failure of the main task for this iteration:
                // it is then the one reported. A failed assertion of main that a strategy took
                // over is not: the strategy may drop it.
                boolean mainFailed = false;
                // Whether main has ended the check itself. No strategy ends it that way while
                // the program runs.
                boolean endedByTheProgram = false;
                try {
                    LOGGER.debug("Running iteration {}", iteration);
                    JmcRuntime.initIteration(iteration, report);
                    // From here the iteration counts as having run, whatever happens to it.
                    // A strategy that ends the run does so from initIteration, before this line.
                    started = true;
                    RegionProfiler.count(RegionProfiler.Counter.ITER_STARTED);
                    runWithinTheBound(target);
                } catch (HaltTaskException e) {
                    RegionProfiler.count(RegionProfiler.Counter.ITER_MAIN_HALTED);
                    LOGGER.debug(
                            "Halting execution: {} due to main thread halted: {}",
                            iteration,
                            e.getMessage());
                } catch (HaltExecutionException e) {
                    if (e.isReexecutionNeeded()) {
                        RegionProfiler.count(RegionProfiler.Counter.ITER_REEXEC);
                        // Since we are going to re-execute, do not count this iteration,
                        // unless it ended in a deadlock.
                        // Without an iteration budget (0) there is nothing to raise: raising
                        // it would set a budget of one iteration and end the checking here.
                        if (numIterations > 0 && !JmcRuntime.strategy().countsDeadlock()) {
                            numIterations++;
                        }
                    } else {
                        // Not a successful iteration: without this, the finally block below
                        // would throw HaltCheckerException.ok() on the last iteration and
                        // discard the exception in flight, reporting a failed run as OK.
                        successfulIteration = false;
                        mainFailed = true;
                        report.setErrorIteration(iteration);
                        report.setErrorMessage(e.getMessage());
                        LOGGER.error(
                                "Halting execution: {} due to exception: {}",
                                iteration,
                                e.getMessage());
                        throw e;
                    }
                } catch (Throwable e) {
                    // A halt of the checker is not a failure of the iteration, also if an
                    // assertion failure is its cause: a strategy ends the checking that way
                    // with a failure it has decided to report. It is passed on as it is.
                    boolean assertionError =
                            !(e instanceof HaltCheckerException)
                                    && ExceptionUtil.isAssertionError(e);
                    if (assertionError ? deferredToStrategy(e) : otherDeferredToStrategy(e)) {
                        // The strategy reports the failure later, if the execution of this
                        // iteration is an execution of the program under its model.
                        LOGGER.debug("Failure in iteration {} left to the strategy", iteration);
                        continue;
                    }
                    successfulIteration = false;
                    if (started && isDoneOrTimeout(e) && JmcRuntime.boundMessage() == null) {
                        endedByTheProgram = true;
                        // Also in place of "out of time": the time of the check has not run out.
                        throw HaltCheckerException.ok();
                    }
                    // A halt by which the checking ends without a failure of main (done, out
                    // of time, or the execution ended for its number of events) is no failure
                    // of main: a failure of another task is then reported.
                    mainFailed =
                            !(isDoneOrTimeout(e)
                                    || (e.getClass() == HaltCheckerException.class
                                            && JmcRuntime.boundMessage() != null));
                    // Catchall for any other throwable. Throwable rather than Exception, because
                    // an AssertionError raised by the program under test is an Error; if it were
                    // not caught here, the finally block below would throw
                    // HaltCheckerException.ok() on the last iteration and report the failed run
                    // as completed.
                    report.setErrorIteration(iteration);
                    if (assertionError) {
                        String text = textOf(e);
                        report.setErrorMessage(
                                String.format(
                                        "Halting execution: %d due to assertion error: %s",
                                        iteration, text));
                        LOGGER.error("Assertion error in iteration {}: {}", iteration, text);
                        JmcRuntime.recordTrace();
                        throw HaltCheckerException.error(
                                "Assertion error in iteration " + iteration + ": " + text, e);
                    } else {
                        throw e;
                    }
                } finally {
                    RegionProfiler.enter(RegionProfiler.Region.RESET_END);
                    // First, because the strategy can be offered the failure of a task next. Told after a
                    // refusal too: the strategy must not say that it has explored every execution.
                    String held =
                            endedByTheProgram ? JmcRuntime.strategy().endedByTheProgram() : null;
                    // After a refusal, what else failed can be its consequence: the refusal
                    // is what the check reports, and the record of a task's failure is left.
                    HaltCheckerException taskFailure =
                            JmcRefusal.refused() != null
                                    ? null
                                    : failureOfATask(iteration, report, mainFailed);
                    if (taskFailure != null || JmcRefusal.refused() != null) {
                        successfulIteration = false;
                    }
                    if (endedByTheProgram && taskFailure == null && JmcRefusal.refused() == null) {
                        JmcRuntime.noteEndedByTheProgram();
                    }
                    try {
                        try {
                            JmcRuntime.resetIteration(iteration);
                        } catch (RuntimeException resetFailure) {
                            // A failed iteration is already on its way out with its own exception (an
                            // assertion, a halt): a failure of the reset, such as a debug-mode
                            // consistency check that requires every task to end with a finish event,
                            // which a thread stopped by that failure has not, must not replace it.
                            // Nor does it replace a refusal, which can be recorded during the reset.
                            if (successfulIteration && JmcRefusal.refused() == null) {
                                throw resetFailure;
                            }
                            logResetFailure(iteration, resetFailure);
                        } catch (Error resetFailure) {
                            if (JmcRefusal.refused() == null) {
                                throw resetFailure;
                            }
                            logResetFailure(iteration, resetFailure);
                        }
                        RegionProfiler.iterationCommit(started);
                        if (iteration % 50000 == 0) {
                            LOGGER.info("Completed {} iterations", iteration);
                            RegionProfiler.enter(RegionProfiler.Region.RESET_GC);
                            try {
                                RegionProfiler.count(RegionProfiler.Counter.GC_CALLS);
                                System.gc();
                            } finally {
                                RegionProfiler.exit(RegionProfiler.Region.RESET_GC);
                            }
                        }
                    } finally {
                        RegionProfiler.exit(RegionProfiler.Region.RESET_END);
                    }
                    if (iteration == 0) {
                        RegionProfiler.cut();
                    }
                    iteration++;
                    if (started) {
                        completedIterations++;
                    }
                    // In place of whatever else ended the iteration, which can be a consequence:
                    // the refusal has ended one task, and the others went on without it.
                    JmcRefusal.throwIfRefused();
                    if (taskFailure != null) {
                        throw taskFailure;
                    }
                    if (endedByTheProgram) {
                        // As at the end of the budget: a failure that the strategy holds is reported.
                        if (held != null) {
                            throw HaltCheckerException.error(held);
                        }
                        reportLastIteration();
                    }
                    if (numIterations != 0 && iteration >= numIterations && successfulIteration) {
                        // A failure the strategy holds for this iteration ends the checking
                        // in place of the budget.
                        reportLastIteration();
                        if (JmcRuntime.strategy().hasUnexplored()) {
                            // The bound that was asked for: the local one grows with each re-execution.
                            JmcRuntime.noteEndedByTheBound(config.getNumIterations());
                        }
                        throw HaltCheckerException.ok();
                    }
                    if (successfulIteration && !JmcRuntime.strategy().watchesTheHeap() && heap.full()) {
                        // Between two iterations, as the bound above: what the strategy holds for this
                        // iteration is reported first, and a failure among it ends the check in place of
                        // the heap.
                        reportLastIteration();
                        LOGGER.warn("The heap is nearly full after {} iterations ({}); the check ends here",
                                iteration, heap.found());
                        // Not noted only if a strategy that explores every execution has none left. A strategy
                        // that samples has no end of its own: whatever it was asked for, it ran less.
                        if (!exploresEveryExecution(JmcRuntime.strategy()) || JmcRuntime.strategy().hasUnexplored()) {
                            // The local bound grows with each re-execution; the count is taken against the bound
                            // that was asked for.
                            boolean bounded = numIterations != 0;
                            int counted = iteration - (numIterations - config.getNumIterations());
                            JmcRuntime.noteEndedByALimit(ENDED_BY_THE_HEAP + ": after "
                                    + (bounded ? counted + " of " + config.getNumIterations() : "" + iteration)
                                    + " executions");
                        }
                        throw HaltCheckerException.ok();
                    }
                    long curTime = System.currentTimeMillis();
                    if (timeoutMarker != 0L && curTime > timeoutMarker && successfulIteration) {
                        // Likewise in place of the timeout.
                        reportLastIteration();
                        report.setErrorIteration(iteration);
                        String errorMessage =
                                String.format("Halting execution: %d due to timeout", iteration);
                        report.setErrorMessage(errorMessage);
                        LOGGER.error(errorMessage);
                        throw HaltCheckerException.timeout();
                    }
                }
            }
        } catch (HaltCheckerException e) {
            if (e.isOkay()) {
                if (JmcRuntime.strategy() instanceof ExecutionReportingStrategy) {
                    // For such a strategy the iterations are runs, not explored executions.
                    LOGGER.info("Model checking performed: {} runs", completedIterations);
                    completedIterations =
                            ((ExecutionReportingStrategy) JmcRuntime.strategy())
                                    .exploredExecutions();
                }
                passed = true;
                report.setTotalIterations(completedIterations);
                String incomplete = JmcRuntime.incomplete();
                String assumption = stateAssumption(report);
                if (incomplete == null && assumption != null) {
                    LOGGER.info(
                            "Model checking completed, assuming {}. It covered {} iterations",
                            assumption,
                            completedIterations);
                } else if (incomplete == null) {
                    LOGGER.info(
                            "Model checking completed covering: {} iterations", completedIterations);
                } else {
                    report.setIncomplete(incomplete);
                    LOGGER.warn(
                            "Model checking incomplete: {}. It covered {} iterations{}",
                            incomplete,
                            completedIterations,
                            assumption == null ? "" : ", assuming " + assumption);
                }
            } else if (e.isTimeout()) {
                passed = true;
                report.setTotalIterations(
                        JmcRuntime.strategy() instanceof ExecutionReportingStrategy
                                ? ((ExecutionReportingStrategy) JmcRuntime.strategy())
                                        .exploredExecutions()
                                : completedIterations);
                String assumption = stateAssumption(report);
                LOGGER.error(
                        "Model checker timeout out: {}{}",
                        e.getMessage(),
                        assumption == null ? "" : ", assuming " + assumption);
            } else {
                report.setErrorIteration(-1);
                report.setErrorMessage(String.format("Model checking failed: %s", e.getMessage()));
                LOGGER.error("Model checking failed: {}", e.getMessage());
                if (e.getCause() != null) {
                    throw new JmcCheckerException(e.getMessage(), e.getCause());
                } else {
                    throw new JmcCheckerException(e.getMessage());
                }
            }
        } catch (Exception e) {
            throw unexpected(e, report);
        } finally {
            RegionProfiler.end(runtimeConfig.getReportPath());
            // The duration runs from startTime to the end of teardown, and is recorded even when
            // teardown throws.
            String late = null;
            try {
                tearDown(report);
                if (passed) {
                    // A scheduling step or a delivery that outlasted the last reset can record a
                    // refusal after it. A thread of the program that is left over records none.
                    String left = JmcRefusal.refused() == null ? JmcRefusal.plainThreadLeft() : null;
                    JmcRefusal.throwIfRefused();
                    if (left == null) {
                        left = StaticInitOrder.failedLate();
                    }
                    if (left != null) {
                        throw new JmcUnsupportedFeatureException(left);
                    }
                }
            } catch (JmcUnsupportedFeatureException e) {
                throw unexpected(e, report);
            } finally {
                late = JmcRefusal.end();
                report.setTotalTimeMillis(System.currentTimeMillis() - startTime);
                if (premise != null) {
                    LOGGER.info("Premise of this result: {}", premise);
                }
            }
            if (passed && late != null) {
                // Recorded after the last look.
                throw unexpected(new JmcUnsupportedFeatureException(late), report);
            }
            int totalIterations = report.getTotalIterations();
            int completed = report.getCompletedIterations();
            int blocked = report.getBlockedIterations();
            LOGGER.info("Model checking explored: {} completed iterations", completed);
            LOGGER.info("Model checking explored: {} blocked iterations", blocked);
            if (completed + blocked != totalIterations) {
                // A strategy that stops an iteration at a state it has visited before, or at one of its limits.
                LOGGER.info("Model checking explored: {} iterations that ended before the end of an execution",
                        totalIterations - completed - blocked);
            }
            report.setLimits(CheckLimits.noted());
            logLimits(report.getLimits());
        }
        return report;
    }

    private static void logLimits(List<String> limits) {
        for (String limit : limits) {
            LOGGER.warn("The result holds under this limit: {}", limit);
        }
    }

    private static void logResetFailure(int iteration, Throwable resetFailure) {
        LOGGER.warn(
                "The reset after iteration {} ended with an exception, which is not reported in place"
                        + " of the failure or refusal before it: {}",
                iteration,
                resetFailure.getMessage());
    }

    /** The exception for an unexpected end of the checking, which is put into the report as well. */
    private static JmcCheckerException unexpected(Exception e, JmcModelCheckerReport report) {
        report.setErrorIteration(-1);
        report.setErrorMessage(
                String.format("Model checking failed with unexpected exception: %s", e.getMessage()));
        LOGGER.error("Model checking failed with unexpected exception: {}", e.getMessage());
        return new JmcCheckerException(e.getMessage(), e.getCause() != null ? e.getCause() : e);
    }

    /** Tears the runtime down. A failure of that does not replace a refusal. */
    private static void tearDown(JmcModelCheckerReport report) {
        try {
            JmcRuntime.tearDown(report);
        } catch (RuntimeException | Error e) {
            if (JmcRefusal.refused() == null) {
                throw e;
            }
            LOGGER.warn("The tear-down after a refusal failed: {}", e.getMessage());
        }
    }

    /**
     * Puts what the program's use of the replacements assumes into the report.
     *
     * @return the assumption, or {@code null} if there is none
     */
    private static String stateAssumption(JmcModelCheckerReport report) {
        String assumption = CheckAssumptions.noted();
        if (assumption != null) {
            report.setAssumption(assumption);
        }
        return assumption;
    }

    /**
     * Removes what earlier checks in this JVM have left in the symbolic solver. Also for a strategy
     * without a solver: it must not see that of an earlier check.
     *
     * @throws JmcCheckerException if a solver cannot be emptied
     */
    private static void emptySolvers() throws JmcCheckerException {
        try {
            SolverUtil.startCheck();
        } catch (RuntimeException e) {
            throw new JmcCheckerException("Cannot empty the symbolic solver for a new check", e);
        }
    }

    /**
     * Reproduces a single recorded schedule for a test target instead of exploring.
     *
     * <p>As for {@link #check}: not at the same time as another check in the JVM, and with an empty
     * solver.
     *
     * <p>Sets up the runtime for replay via {@link JmcRuntime#setupReplay(JmcRuntimeConfiguration)}
     * (which requires a replay-capable strategy) and runs exactly one iteration (initialize, invoke
     * the target, report the main {@code FINISH_EVENT}, reset). It catches {@link HaltTaskException},
     * {@link HaltExecutionException}, {@link AssertionError}, and {@link HaltCheckerException} to log
     * the outcome into a throwaway report, and always tears the runtime down. It returns nothing —
     * replay is for observing the reproduced run. Methods annotated with {@code @JmcReplay} use {@link
     * #replayOrFail}.
     *
     * <p>A failure that a task other than main recorded is put into that report and logged if
     * main did not fail itself; if main failed, it is logged only. Any other throwable of main
     * is passed on after that. A run that is out of time, or has more events than the bound,
     * is no failure of main: the failure of the other task is then the one reported. An error
     * with which the strategy ends the replay when the iteration is reset takes the place of
     * that failure in the report. If the run made a call that JMC does not support, that
     * refusal is thrown at the end and is the text of the report, in place of everything else.
     * That includes one recorded during the tear-down after main has failed; {@link #check} reports
     * the failure of main then. A replay without a failure is also refused if a thread that JMC does not
     * control can still go on.
     *
     * @param target the test target to replay
     * @throws JmcCheckerException if an error occurs during replay (e.g. deriving the runtime
     *     configuration or setting up replay), if the run has more events than the bound and no
     *     task other than main recorded a failure, or if the run made a call that JMC does not
     *     support
     */
    public void replay(JmcTestTarget target) throws JmcCheckerException {
        replayUnderTheHold(target);
    }

    private TaskOrMainFailure replayUnderTheHold(JmcTestTarget target) throws JmcCheckerException {
        try (OneCheck.Hold hold = OneCheck.hold()) {
            Runnable end = hold.begin();
            try {
                return replayAlone(target);
            } finally {
                end.run();
            }
        }
    }

    private TaskOrMainFailure replayAlone(JmcTestTarget target) throws JmcCheckerException {
        JmcRuntimeConfiguration runtimeConfig = config.toRuntimeConfiguration();
        emptySolvers();
        OneCheck.beginLimits();
        JmcRefusal.begin();
        boolean setUp = false;
        try {
            JmcRuntime.setupReplay(runtimeConfig);
            setUp = true;
        } catch (JmcUnsupportedFeatureException e) {
            throw new JmcCheckerException(e.getMessage(), e);
        } finally {
            if (!setUp) {
                JmcRefusal.end();
            }
        }
        long startTime = System.currentTimeMillis();

        JmcModelCheckerReport dummyReport =
                new JmcModelCheckerReport(runtimeConfig.getReportPath());
        // Whether the failure of a task other than main is in the report already: the reset
        // of the iteration forgets the record.
        Throwable[] cause = new Throwable[1];
        boolean reported = false;
        boolean failed = false;
        try {
            JmcRuntime.initIteration(0, dummyReport);
            runWithinTheBound(target);
            reported = reportFailureOfATask(dummyReport, cause);
            JmcRuntime.resetIteration(0);
        } catch (HaltTaskException e) {
            reportFailureOfATask(dummyReport, cause);
            LOGGER.debug("Halting execution: due to main thread halted: {}", e.getMessage());
        } catch (HaltExecutionException e) {
            if (e.getClass() == HaltExecutionException.class && e.isReexecutionNeeded()) {
                // Main did not fail: the failure of another task stays the one reported.
                reportFailureOfATask(dummyReport, cause);
                LOGGER.debug("Halting execution: re-execution requested in a replay");
            } else {
                failed = true;
                logFailureOfATask();
                cause[0] = e.getCause();
                dummyReport.setErrorMessage(e.getMessage());
                LOGGER.error("Halting execution: due to exception: {}", e.getMessage());
            }
        } catch (AssertionError e) {
            cause[0] = e;
            logFailureOfATask();
            dummyReport.setErrorMessage(
                    String.format("Halting execution due to assertion error: %s", e.getMessage()));
            LOGGER.error("Assertion error: {}", e.getMessage());
        } catch (HaltCheckerException e) {
            boolean plain = e.getClass() == HaltCheckerException.class;
            if (plain && e.isOkay()) {
                reportFailureOfATask(dummyReport, cause);
                LOGGER.info("Replay completed successfully.");
            } else if (plain
                    && (e.isTimeout() || JmcRuntime.boundMessage() != null)
                    && (reported || reportFailureOfATask(dummyReport, cause))) {
                // Out of time, or ended for its number of events, is no failure of main: the
                // failure of the other task is the one reported.
                LOGGER.info(
                        "Replay ended early: {}",
                        e.isTimeout() ? "out of time" : JmcRuntime.boundMessage());
            } else {
                logFailureOfATask();
                dummyReport.setErrorIteration(-1);
                dummyReport.setErrorMessage(String.format("Replaying failed: %s", e.getMessage()));
                LOGGER.error("Replaying failed: {}", e.getMessage());
                if (JmcRuntime.boundMessage() != null) {
                    // The run was cut short: it shows nothing about the recorded execution.
                    throw new JmcCheckerException(e.getMessage());
                }
            }
        } catch (Throwable e) {
            // Main fails the replay itself and is passed on: the other task's failure is logged.
            failed = true;
            logFailureOfATask();
            throw e;
        } finally {
            long endTime = System.currentTimeMillis();
            String left = null;
            String refused;
            try {
                tearDown(dummyReport);
                if (!failed && dummyReport.getErrorMessage() == null && JmcRefusal.refused() == null) {
                    left = JmcRefusal.plainThreadLeft();
                    if (left == null) {
                        left = StaticInitOrder.failedLate();
                    }
                }
            } finally {
                refused = JmcRefusal.end();
            }
            if (refused == null) {
                refused = left;
            }
            dummyReport.setTotalTimeMillis(endTime - startTime);
            if (refused != null) {
                dummyReport.setErrorMessage(refused);
                throw new JmcCheckerException(
                        refused, new JmcUnsupportedFeatureException(refused));
            }
            logLimits(CheckLimits.noted());
        }
        String message = dummyReport.getErrorMessage();
        return message == null ? null : new TaskOrMainFailure(message, cause[0]);
    }

    /** With what a replay failed; the cause can be null. */
    private record TaskOrMainFailure(String message, Throwable cause) {}

    /**
     * As {@link #replay}, but throws also for a failure that {@link #replay} only logs: that of a task other than
     * main, or one that ends the replay. A test that replays an execution then fails for each of them.
     *
     * @param target the test target to replay
     * @throws JmcCheckerException if any task failed, with the error of the task as the cause, or as {@link #replay}
     */
    public void replayOrFail(JmcTestTarget target) throws JmcCheckerException {
        TaskOrMainFailure failure;
        try {
            failure = replayUnderTheHold(target);
        } catch (RuntimeException e) {
            // A target that calls a method by reflection wraps what the method throws.
            if (ExceptionUtil.isAssertionError(e)) {
                String text = JmcRuntime.textOf(ExceptionUtil.withoutReflection(e));
                throw new JmcCheckerException("Assertion error in the replay: " + text, e);
            }
            throw e;
        }
        if (failure != null) {
            throw new JmcCheckerException(failure.message(), failure.cause());
        }
        String incomplete = JmcRuntime.incomplete();
        LOGGER.warn(
                "The replay ended without a failure: the failure that was stored has not occurred{}",
                incomplete == null ? "" : " (" + incomplete + ")");
    }

    /**
     * Whether {@link #replay} follows the schedule that a failed check has stored. Under a strategy that stores one
     * but does not read it, a replay is the first execution of the seed, and only a check finds the failure again.
     *
     * @return false for such a strategy
     * @throws JmcCheckerException if the configuration names no valid strategy
     */
    public boolean followsStoredSchedule() throws JmcCheckerException {
        return !(config.toRuntimeConfiguration().getStrategy() instanceof ReplayableSchedulingStrategy strategy)
                || strategy.followsRecordedTrace();
    }

    /**
     * Runs the target once and reports the end of main. After a deadlock the strategy stops main,
     * which can then run code that a program in a deadlock does not reach, such as a {@code finally}
     * block: how main ends is then of no importance. If the strategy asks for it ({@link
     * SchedulingStrategy#runsTasksAfterMain()}), the call returns when the other tasks have run as far
     * as they can, also if the runtime has halted main.
     *
     * @param target the target
     * @throws HaltCheckerException if the execution was ended for its number of events, or because the
     *     strategy does not support an operation. What main has thrown then may follow from its halt; it is
     *     named in the message.
     * @throws HaltTaskException if main was halted, or if the execution has ended for a deadlock:
     *     what main has thrown or done then follows from its halt
     */
    private static void runWithinTheBound(JmcTestTarget target) {
        Throwable thrown = null;
        boolean runOn = JmcRuntime.strategy().runsTasksAfterMain();
        try {
            HaltTaskException halted = null;
            try {
                invoke(target);
            } catch (Throwable e) {
                if (JmcRuntime.strategy().endedInDeadlock() && JmcRuntime.errorOfTheVirtualMachine(e) == null) {
                    LOGGER.debug("Main ended after a deadlock by {}", e.getClass().getName());
                } else if (runOn && e instanceof HaltTaskException) {
                    JmcRuntime.checkBound();
                    halted = (HaltTaskException) e;
                } else {
                    throw e;
                }
            }
            if (JmcRuntime.strategy().endedInDeadlock()) {
                throw HaltExecutionException.reexecutionNeeded();
            }
            JmcRuntime.updateEvent(
                    new JmcRuntimeEvent.Builder()
                            .type(JmcRuntimeEvent.Type.FINISH_EVENT)
                            .taskId(1L)
                            .build());
            JmcRuntime.checkBound();
            if (runOn) {
                runTasksAfterMain();
                JmcRuntime.checkBound();
            }
            if (halted != null) {
                throw halted;
            }
        } catch (HaltTaskException e) {
            JmcRuntime.checkBound();
            throw e;
        } catch (HaltExecutionException e) {
            // Any other halt is a failure, which stays the result.
            if (e.isReexecutionNeeded()) {
                JmcRuntime.checkBound();
            }
            throw e;
        } catch (RuntimeException | Error e) {
            thrown = ExceptionUtil.withoutReflection(e);
            throw e;
        } finally {
            String message = JmcRuntime.boundMessage();
            if (message != null) {
                if (thrown != null && !isSignal(thrown)) {
                    message +=
                            " The program has also thrown "
                                    + JmcRuntime.textOf(thrown)
                                    + " after it was ended; this may be a failure or follow from the end.";
                }
                throw HaltCheckerException.error(message);
            }
            if (JmcRuntime.endsForDeadlock()
                    && !JmcRuntime.strategy().endedInDeadlock()
                    && (thrown == null || JmcRuntime.errorOfTheVirtualMachine(thrown) == null)) {
                // If the strategy has found it, the strategy decides whether the execution counts.
                throw HaltTaskException.blocked(1L);
            }
        }
    }

    /** Whether this is a halt of the checker that says that the checking is done or out of time. */
    private static boolean isDoneOrTimeout(Throwable thrown) {
        return thrown.getClass() == HaltCheckerException.class
                && (((HaltCheckerException) thrown).isOkay()
                        || ((HaltCheckerException) thrown).isTimeout());
    }

    /** Whether JMC itself has thrown this to end the execution or one of its threads. */
    private static boolean isSignal(Throwable thrown) {
        return thrown instanceof HaltCheckerException
                || thrown instanceof HaltExecutionException
                || thrown instanceof HaltTaskException
                || thrown instanceof ThreadExit;
    }

    /** Lets the other tasks run, until the strategy chooses main again. */
    private static void runTasksAfterMain() {
        // The scheduler skips a step of an interrupted thread, and main would wait for ever.
        boolean interrupted = Thread.interrupted();
        try {
            JmcRuntime.yield();
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Runs the target. If JMC had stopped main, by an assumption that does not hold for example, what a
     * {@code finally} block throws after that is not a behaviour of the program, and what has stopped main
     * is thrown in its place ({@link JmcRuntime#rethrowIfHalted}). Nor is a failure from before the
     * stop that has not left main a behaviour: if main waits for ever in {@code close()} or a {@code
     * finally} block, the failure never gets out. An error of the virtual machine is reported
     * all the same, see {@link JmcRuntime#errorOfTheVirtualMachine}.
     */
    private static void invoke(JmcTestTarget target) {
        try {
            target.invoke();
        } catch (Throwable e) {
            if (JmcRuntime.isTaskHalted()
                    && JmcRuntime.boundMessage() == null
                    && !(e instanceof HaltCheckerException)
                    && !(e instanceof ThreadExit)) {
                VirtualMachineError error = JmcRuntime.errorOfTheVirtualMachine(e);
                if (error == null) {
                    JmcRuntime.rethrowIfHalted();
                } else {
                    LOGGER.error("In the clean-up of main, which JMC had stopped: {}", JmcRuntime.textOf(error));
                    if (isSignal(ExceptionUtil.withoutReflection(e))) {
                        // It came from close(), and Java throws what was thrown first.
                        throw error;
                    }
                }
            }
            throw e;
        }
    }
}
