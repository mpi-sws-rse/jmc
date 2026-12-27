package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

import java.util.ArrayList;
import java.util.List;

/**
 * The only place where the lifecycle tests ({@code org.mpi_sws.jmc.mp.cutoff}) call the tool: {@link CutoffRun} takes
 * an engine only inside this package.
 */
public final class LifecycleBridge {

    private LifecycleBridge() {}

    /** A result as texts; {@code reason} and {@code failureClass} are empty if there is none. */
    public record Outcome(String verdict, String reason, String failureClass, String detail, long complete,
                          long blocked, String missing) {}

    /** What a run needs, in milliseconds; {@code fault} is that of {@link LifecycleEngine}, or null. */
    public record Setting(long setup, long iteration, long drain, int iterations,
                          List<Class<? extends Throwable>> failures, String fault) {}

    /** When the last run returned; System.nanoTime. */
    private static volatile long returnedAt;

    /** The report directory of the run of this JVM. */
    public static String reportPath() {
        return "build/test-results/cutoff-lifecycle/run-" + ProcessHandle.current().pid();
    }

    private static CutoffRun.Result run0(Runnable init, Setting s) {
        return CutoffRun.run(init, CutoffRun.Options.defaults().withLimits(s.setup(), s.iteration(), s.drain())
                        .withFailures(s.failures())
                        .withReportPath(reportPath()),
                control -> new LifecycleEngine(control, s.iterations(), s.fault()));
    }

    /** Runs the program with the tester's engine; the refusal of the run is passed on. */
    public static Outcome run(Runnable init, Setting s) {
        CutoffRun.Result r = run0(init, s);
        returnedAt = System.nanoTime();
        return outcome(r);
    }

    /** Runs the program with the engine of the cutoff mode and an event budget; fault and iterations are not used. */
    public static Outcome runCutoffEngine(Runnable init, Setting s, long maxEvents) {
        return outcome(CutoffRun.run(init, CutoffRun.Options.defaults()
                .withLimits(s.setup(), s.iteration(), s.drain()).withFailures(s.failures())
                .withReportPath(reportPath()).withMaxEvents(maxEvents)));
    }

    private static Outcome outcome(CutoffRun.Result r) {
        Verdict v = r.verdict();
        return new Outcome(v.kind().name(), v.reason() == null ? "" : v.reason().name(),
                v.failureClass() == null ? "" : v.failureClass(), v.detail(), r.complete(), r.blocked(),
                String.join(",", r.certificate().missing()));
    }

    /** A violation seen by the engine, or null. */
    public static String problem() {
        return LifecycleEngine.problem;
    }

    /**
     * Milliseconds from the begin of the engine's watched stall, and from the moment at which the stalled thread saw
     * the latch, to the return; -1 for none. The run does not wait for that thread, which may be off its processor when the
     * run returns; so this waits until it has looked, at most 10 s. If it looked after the return, the number is 0.
     */
    public static long[] stall() {
        long stalled = LifecycleEngine.stalledAt;
        long deadline = System.nanoTime() + 10_000_000_000L;
        while (stalled != 0 && LifecycleEngine.latchSeenAt == 0 && System.nanoTime() - deadline < 0) {
            Thread.onSpinWait();
        }
        long latched = LifecycleEngine.latchSeenAt;
        return new long[] {stalled == 0 ? -1 : (returnedAt - stalled) / 1_000_000,
            latched == 0 ? -1 : Math.max(0, (returnedAt - latched) / 1_000_000)};
    }

    /** The number of iterations that the engine has reset. */
    public static int resets() {
        return LifecycleEngine.resets;
    }

    /** Whether the engine broke a wait. */
    public static boolean breaking() {
        return LifecycleEngine.breaking;
    }

    /** The victim of a wait broken by the engine has acted. */
    public static void acted() {
        LifecycleEngine.acted = true;
    }

    /**
     * Whether the process was the last one chosen, and the thread that made this step waits for its own turn or has
     * ended: then the step is over, the commit is written, and the process was resumed.
     */
    public static boolean chosenAndResumed(long process) {
        Thread s = LifecycleEngine.scheduler;
        return LifecycleEngine.chosen == process && s != null
                && (s.getState() == Thread.State.WAITING || s.getState() == Thread.State.TERMINATED);
    }

    /** Whether the process chosen last has ended; also true if none was chosen, or the iteration was ended. */
    public static boolean chosenEnded() {
        long c = LifecycleEngine.chosen;
        return c <= 1 || c == LifecycleEngine.lastEnded;
    }

    /** Waits until the limit of the current phase has passed; the verdict may be latched already or not. */
    public static void awaitOverdue() {
        RunControl c = LifecycleEngine.lastControl;
        LifecycleEngine.await("overdue", () -> c.overdue() != null || c.latched());
    }

    /** Whether a verdict is latched. */
    public static boolean latched() {
        RunControl c = LifecycleEngine.lastControl;
        return c != null && c.latched();
    }

    /** The reason of the latched verdict; "none" if nothing is latched, or the verdict has no reason. */
    public static String latchedReason() {
        RunControl c = LifecycleEngine.lastControl;
        Verdict v = c == null ? null : c.verdict();
        return v == null || v.reason() == null ? "none" : v.reason().name();
    }

    /** Waits until a verdict is latched. */
    public static void awaitLatch() {
        LifecycleEngine.await("latch", LifecycleEngine.lastControl::latched);
    }

    /** Callbacks that have reached the engine. */
    public static int engineCalls() {
        return LifecycleEngine.CALLS.get();
    }

    /**
     * Callbacks after the end of the run, made by hand: START, FINISH and a request of process 2, and a question for
     * the next task. Returns what is wrong: an event that is not refused by HaltExecutionException, an answer other
     * than the end of the iteration, a callback that reached the engine, another verdict.
     */
    public static List<String> callbacksAfterClosure() {
        RunControl c = LifecycleEngine.lastControl;
        List<String> wrong = new ArrayList<>();
        int before = engineCalls();
        Verdict verdict = c.verdict();
        for (JmcRuntimeEvent.Type type : List.of(JmcRuntimeEvent.Type.START_EVENT, JmcRuntimeEvent.Type.FINISH_EVENT,
                JmcRuntimeEvent.Type.ND_EVENT)) {
            try {
                c.updateEvent(new JmcRuntimeEvent.Builder().type(type).taskId(2L).param("startedBy", 1L)
                        .param("failed", false).param("failure", "null").param("optionCount", 2).build());
                wrong.add("accepted-" + type);
            } catch (HaltExecutionException e) {
                // refused
            }
        }
        SchedulingChoice<?> choice = c.nextTask();
        if (choice == null || !choice.isBlockTask() || !Long.valueOf(1L).equals(choice.getTaskId())) {
            wrong.add("a-choice-after-closure");
        }
        if (engineCalls() != before) {
            wrong.add("engine-reached-after-closure");
        }
        if (c.verdict() != verdict) {
            wrong.add("verdict-changed");
        }
        return wrong;
    }

    /** Runs the program and lets the tool print the result and end the JVM. */
    public static void runAndHalt(Runnable init, Setting s) {
        CutoffRun.reportAndHalt(run0(init, s));
    }

    /** The exit code of the tool for a verdict. */
    public static int exitCode(String verdict) {
        return CutoffRun.exitCode(Verdict.Kind.valueOf(verdict));
    }
}
