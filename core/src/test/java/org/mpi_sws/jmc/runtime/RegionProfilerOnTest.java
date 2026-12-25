package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Profiler-on tests: the hand-made programs of {@link RegionProfilerPrograms} run through the real
 * runtime in a JVM with {@code -Djmc.regions=true}, and their result blocks are checked against
 * counts derived by hand from the scripts, and against the identities of the counters.
 *
 * <p>Notation of the derivations: {@code eN} is the N-th enable of an iteration with its type and
 * task, {@code DN} the decision of the take of {@code eN}, and the kind follows from the record:
 * a first decision of the iteration is {@code D_ITER}; a pausing record whose task is chosen is
 * {@code D_SAME}, else {@code D_CHANGE}; a first-yield record gives {@code D_FIRST_SELF/OTHER}; an
 * end record {@code D_END}; the stop of a block-execution choice {@code D_BLOCK}, a later stop
 * {@code D_STOP}. A wait is "same" when the waiter's own enable is the last before the decision
 * that ended it. Main is task 1; children are numbered in order of creation.
 */
public class RegionProfilerOnTest {

    /** The block of one program: "kind:name" to the whole-run value; and the program's output. */
    record Block(Map<String, Long> v, String log) {

        long get(String key) {
            Long x = v.get(key);
            return x == null ? 0 : x;
        }

        long c(String counter) {
            return get("counter:" + counter);
        }

        long meta(String name) {
            return get("meta:" + name);
        }

        long kind(String name) {
            return get("kind:" + name);
        }

        long entries(String region) {
            return get("entries:" + region);
        }

        void eq(long expected, String counter) {
            assertEquals(expected, c(counter), counter + "\n" + log);
        }
    }

    private static Block run(String program) throws Exception {
        Path dir = Path.of("build/region-on");
        Files.createDirectories(dir);
        Path out = dir.resolve(program + ".tsv");
        Path log = dir.resolve(program + ".log");
        Files.deleteIfExists(out);
        List<String> cmd = new ArrayList<>(List.of(
                System.getProperty("java.home") + File.separator + "bin" + File.separator + "java",
                "-Djmc.regions=true", "-Djmc.regions.out=" + out.toAbsolutePath(),
                "-cp", System.getProperty("java.class.path"),
                RegionProfilerPrograms.class.getName(), program));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!p.waitFor(300, TimeUnit.SECONDS)) {
            p.destroyForcibly().waitFor();
            fail("program " + program + " did not end; log " + log);
        }
        String text = Files.readString(log, StandardCharsets.UTF_8);
        String tail = text.length() > 4000 ? text.substring(text.length() - 4000) : text;
        assertTrue(text.contains("PROGRAM " + program + " done"), "program failed:\n" + tail);
        assertTrue(Files.exists(out), "no block:\n" + tail);
        Map<String, Long> v = new HashMap<>();
        for (String line : Files.readAllLines(out, StandardCharsets.UTF_8)) {
            String[] f = line.split("\t");
            if (f.length >= 3 && !line.startsWith("#")) {
                try {
                    v.put(f[0] + ":" + f[1], Long.parseLong(f[2]));
                } catch (NumberFormatException e) {
                    v.put(f[0] + ":" + f[1] + ":text", 1L);
                }
            }
        }
        String block = Files.readString(out, StandardCharsets.UTF_8);
        return new Block(v, "program log:\n" + tail + "\nblock:\n" + block);
    }

    /**
     * The identities of the design (exact ones, and those with the slack C + Wo), and the bounds
     * of the correction counters; and the error counters zero. Iterations by outcome only for a run that ended (a
     * run whose scheduler thread failed never commits its iteration).
     */
    private static void identities(Block b, boolean ended) {
        String m = "\n" + b.log;
        long wo = b.meta("waits_open");
        long cAll = b.c("MARK_CONFLICTS");
        long slack = cAll + wo;
        assertEquals(0, b.meta("profiler_hook_errors"), "hook errors" + m);
        assertEquals(0, b.c("MISMATCHES"), "MISMATCHES" + m);
        assertEquals(0, b.c("ENTER_ON_STOPPED"), "ENTER_ON_STOPPED" + m);
        // takes by queue state
        assertEquals(b.c("SCHED_WAKEUPS"), b.c("SCHED_BLOCKED_TAKES") + b.c("SCHED_READY_TAKES"),
                "takes by queue state" + m);
        // takes by outcome
        assertEquals(b.c("SCHED_WAKEUPS"), b.c("DECISIONS") + b.c("SCHED_IDLE") + b.c("TAKES_UNDECIDED")
                + b.meta("takes_open"), "takes by outcome" + m);
        // decisions by kind
        long kinds = 0;
        for (String k : new String[] {"D_SAME", "D_CHANGE", "D_END", "D_FIRST_SELF", "D_FIRST_OTHER", "D_ITER",
                "D_STOP", "D_BLOCK"}) {
            kinds += b.c(k);
        }
        assertEquals(b.c("DECISIONS"), kinds, "decisions by kind" + m);
        // decisions by completion
        assertEquals(b.c("DECISIONS"), b.c("DECISION_RELEASES") + b.c("DECISION_NOT_RELEASED")
                + b.c("DECISION_THREW") + b.meta("decisions_open"), "decisions by completion" + m);
        // enables by type
        assertEquals(b.c("ENABLES"), b.c("ENABLES_PAUSE") + b.c("ENABLES_END") + b.c("ENABLES_FIRST"),
                "enables by type" + m);
        // enables by take
        assertEquals(b.c("ENABLES"), b.c("SCHED_WAKEUPS") - b.c("TAKES_WITHOUT_RECORD")
                + b.meta("records_pending_pause") + b.meta("records_pending_end")
                + b.meta("records_pending_first"), "enables by take" + m);
        // off-path threads by cause
        assertEquals(b.c("OFFPATH_THREADS"), b.c("RESET_ENDED_WAITS") + b.c("CROSSED_UNPARKED"),
                "off-path threads by cause" + m);
        // wait sub-counts
        assertTrue(b.c("BLOCKED_WAITS") <= b.c("RESUMES"), "wait sub-counts" + m);
        assertTrue(b.c("RESET_BLOCKED_WAITS") <= b.c("RESET_ENDED_WAITS"), "wait sub-counts" + m);
        assertTrue(b.c("RESUMES_EXCEPTIONAL") <= b.c("RESUMES"), "wait sub-counts" + m);
        // completions by wait, within C + Wo
        long w3 = b.c("RESUMES") - (b.c("DECISION_RELEASES") + b.c("RELEASES_OUTSIDE_DECISION")
                - b.meta("marks_left_decision"));
        assertTrue(Math.abs(w3) <= slack, "decision completions by wait " + w3 + m);
        long w4 = b.c("RESET_RELEASES") - (b.c("RESET_ENDED_WAITS") + b.meta("marks_left_reset"));
        assertTrue(Math.abs(w4) <= slack, "reset completions by wait " + w4 + m);
        long w5 = b.c("TERMINATE_RELEASES") - (b.c("TERMINATE_ENDED_WAITS") + b.meta("marks_left_terminate"));
        assertTrue(Math.abs(w5) <= slack, "termination completions by wait " + w5 + m);
        // parks by end
        assertEquals(b.c("PARKS"), b.c("RESUMES") + b.c("RESET_ENDED_WAITS") + b.c("TERMINATE_ENDED_WAITS")
                + b.c("WAITS_UNATTRIBUTED") + b.c("WAITS_INTERRUPTED") + wo, "parks by end" + m);
        // same waits by flag and order
        assertEquals(b.c("WAITS_SAME"), b.c("WAITS_MARK_SELF_PAUSE") - b.kind("WAITS_RECORD_ONLY:pause")
                + b.kind("WAITS_SEQ_ONLY:pause"), "same waits by flag and order pause" + m);
        assertEquals(b.c("WAITS_FIRST_SELF"), b.c("WAITS_MARK_SELF_FIRST") - b.kind("WAITS_RECORD_ONLY:first")
                + b.kind("WAITS_SEQ_ONLY:first"), "same waits by flag and order first" + m);
        // the corrections' bound I + N0 + Nn
        long n0 = 0;
        for (String k : new String[] {"D_SAME", "D_CHANGE", "D_END", "D_FIRST_SELF", "D_FIRST_OTHER", "D_ITER",
                "D_STOP", "D_BLOCK"}) {
            n0 += b.kind("DECISIONS:" + k + "/none/other");
        }
        long bound = b.c("DECISIONS_INTERFERED") + n0 + b.c("DECISIONS_NULL_RECORD");
        assertTrue(b.c("WAITS_SEQ_ONLY") + b.c("WAITS_RECORD_ONLY") <= bound, "waiter-side corrections bounded" + m);
        assertTrue(b.c("SAME_RULE_OLD_ONLY") + b.c("SAME_RULE_RECORD_ONLY") <= bound,
                "decision-side corrections bounded" + m);
        // D_SAME rebuilt from the waits
        long eq3 = b.c("WAITS_SAME") + b.kind("WAITS_RECORD_ONLY:pause") - b.kind("WAITS_SEQ_ONLY:pause")
                + b.meta("marks_left_decision_self_pause")
                + b.kind("DECISION_NOT_RELEASED:D_SAME/pause/self") + b.kind("DECISION_THREW:D_SAME/pause/self")
                - b.kind("DECISION_RELEASES:D_ITER/pause/self") - b.kind("DECISION_RELEASES:D_STOP/pause/self")
                - b.kind("DECISION_RELEASES:D_BLOCK/pause/self");
        long open = b.meta("decisions_open");
        assertTrue(Math.abs(b.c("D_SAME") - eq3) <= b.kind("MARK_CONFLICTS:decision") + wo + open,
                "D_SAME rebuilt from the waits D_SAME " + b.c("D_SAME") + " rebuilt " + eq3 + m);
        // iterations by outcome
        if (ended) {
            assertEquals(b.c("ITER_STARTED"), b.c("ITER_COMPLETE") + b.c("ITER_BLOCKED")
                    + b.c("ITER_UNREPORTED"), "iterations by outcome" + m);
        }
    }

    /** The counters a scripted run without stops, resets of parked tasks or failures keeps at zero. */
    private static void zero(Block b, String... names) {
        for (String n : names) {
            b.eq(0, n);
        }
    }

    /**
     * Main starts a child that yields once and joins it; two iterations.
     *
     * <pre>
     * iteration 0, script 1 2 1 2 1 1:
     *   e1 pause(1) init       D1 -> 1  D_ITER   pause self   main resumes, same (e1 last)
     *   main: start = pause(1) without enable, wait
     *   e2 first(2)            D2 -> 2  D_FIRST_SELF          child resumes, first-self
     *   e3 pause(2) child      D3 -> 1  D_CHANGE              main resumes (start's wait)
     *   e4 pause(1) join req   D4 -> 2  D_CHANGE              child resumes (e3 is not last)
     *   e5 end(2)              D5 -> 1  D_END                 main resumes
     *   e6 pause(1) join done  D6 -> 1  D_SAME    pause self  main resumes, same
     * iteration 1, script 1 1 2 2 1 1:
     *   e1 pause(1)  D1 -> 1 D_ITER self (same) | e2 first(2) D2 -> 1 D_FIRST_OTHER (main resumes)
     *   e3 pause(1)  D3 -> 2 D_CHANGE (child's first wait ends, e2 is not last)
     *   e4 pause(2)  D4 -> 2 D_SAME (same) | e5 end(2) D5 -> 1 D_END | e6 pause(1) D6 -> 1 D_SAME (same)
     * </pre>
     *
     * Old rule (chosen = last enabler): D1, D2, D6 / D1, D4, D6 same: 6 of 12. Events through the
     * scheduler per iteration: main's start, child's start and finish, join request and completion,
     * main's finish: 6.
     */
    @Test
    public void startJoinCountsByHand() throws Exception {
        Block b = run("startJoin");
        identities(b, true);
        b.eq(2, "ITER_STARTED");
        b.eq(12, "ENABLES");
        b.eq(8, "ENABLES_PAUSE");
        b.eq(2, "ENABLES_FIRST");
        b.eq(2, "ENABLES_END");
        b.eq(12, "SCHED_WAKEUPS");
        b.eq(12, "DECISIONS");
        b.eq(2, "D_ITER");
        b.eq(3, "D_SAME");
        b.eq(3, "D_CHANGE");
        b.eq(2, "D_END");
        b.eq(1, "D_FIRST_SELF");
        b.eq(1, "D_FIRST_OTHER");
        b.eq(2, "D_ITER_SELF");
        b.eq(6, "DECISIONS_SAME");
        b.eq(6, "DECISIONS_CHANGE");
        assertEquals(2, b.kind("DECISIONS:D_ITER/pause/self"), b.log);
        assertEquals(3, b.kind("DECISIONS:D_SAME/pause/self"), b.log);
        assertEquals(3, b.kind("DECISIONS:D_CHANGE/pause/other"), b.log);
        assertEquals(2, b.kind("DECISIONS:D_END/end/other"), b.log);
        assertEquals(1, b.kind("DECISIONS:D_FIRST_SELF/first/self"), b.log);
        assertEquals(1, b.kind("DECISIONS:D_FIRST_OTHER/first/other"), b.log);
        b.eq(12, "DECISION_RELEASES");
        b.eq(12, "RESUMES");
        // The strategy sleeps before each answer: every waiter is parked before its decision.
        b.eq(12, "BLOCKED_WAITS");
        b.eq(12, "PARKS");
        b.eq(5, "WAITS_SAME");
        b.eq(5, "WAITS_MARK_SELF_PAUSE");
        b.eq(1, "WAITS_FIRST_SELF");
        b.eq(1, "WAITS_MARK_SELF_FIRST");
        b.eq(12, "RT_EVENTS");
        b.eq(2, "THREAD_STARTS");
        b.eq(4, "TASKS");
        b.eq(2, "FIRST_START_WINDOWS");
        b.eq(1, "GC_CALLS");
        zero(b, "RESET_RELEASES", "TERMINATE_RELEASES", "RESET_ENDED_WAITS", "OFFPATH_THREADS", "SCHED_IDLE",
                "TAKES_WITHOUT_RECORD", "TAKES_UNDECIDED", "DECISION_NOT_RELEASED", "DECISION_THREW",
                "DECISIONS_INTERFERED", "DECISIONS_NULL_RECORD", "WAITS_SEQ_ONLY", "WAITS_RECORD_ONLY",
                "SAME_RULE_OLD_ONLY", "SAME_RULE_RECORD_ONLY", "MARK_CONFLICTS", "RELEASES_OUTSIDE_DECISION",
                "RESUMES_EXCEPTIONAL", "WAITS_NO_FUTURE", "WAITS_UNATTRIBUTED", "ITER_REEXEC",
                "DECISION_STAMPS_OVERWRITTEN", "ENABLE_BACKLOG");
        assertEquals(0, b.meta("decisions_open"), b.log);
        assertEquals(0, b.meta("takes_open"), b.log);
        assertEquals(0, b.meta("waits_open"), b.log);
        assertEquals(0, b.meta("offpath_enables"), b.log);
        assertEquals(0, b.meta("offpath_completions"), b.log);
        // Regions: one entry per iteration of each reset part; the statics region from iteration 1.
        for (String r : new String[] {"R-strat:init", "R-strat:reset", "R-reset:advance", "R-reset:strategy",
                "R-reset:task-manager", "R-reset:sync-locks", "R-reset:end"}) {
            assertEquals(2, b.entries(r), r + "\n" + b.log);
        }
        assertEquals(1, b.entries("R-reset:statics"), b.log);
        assertEquals(1, b.entries("R-reset:gc"), b.log);
        assertEquals(12, b.entries("R-strat:event"), b.log);
        assertEquals(12, b.entries("R-strat:next"), b.log);
        assertEquals(0, b.entries("R-sched:sleep"), b.log);
        assertEquals(12, b.entries("R-handoff:yield"), b.log);
        // Second halves, one per decision-ended wait, by kind.
        assertEquals(3, b.entries("R-handoff:resume-same"), b.log);
        assertEquals(3, b.entries("R-handoff:resume-change"), b.log);
        assertEquals(2, b.entries("R-handoff:resume-end"), b.log);
        assertEquals(1, b.entries("R-handoff:resume-first-self"), b.log);
        assertEquals(1, b.entries("R-handoff:resume-first-other"), b.log);
        assertEquals(2, b.entries("R-handoff:resume-other"), b.log);
        b.eq(6, "HANDOFF_OLD_SAME_N");
        b.eq(6, "HANDOFF_OLD_CHANGE_N");
    }

    /**
     * The block-execution and block-task paths; the child's body yields once more after a stop.
     *
     * <pre>
     * iteration 0, script 1 2 BLOCK_EXEC:
     *   e1 pause(1) D1 -> 1 D_ITER self (same) | e2 first(2) D2 -> 2 D_FIRST_SELF (first-self)
     *   e3 pause(2) D3 block execution: stop of task 2 = D_BLOCK pause self; child's wait ends
     *      exceptionally (same: e3 is last); its second yield in stop-all mode enables nothing
     *      and its wait finds no future
     *   e4 end(2)   D4 stop of task 1 = D_STOP end other; main's start wait ends exceptionally;
     *      re-execution
     * iteration 1, script 1 2 BLOCK_TASK(2) 1 1 1:
     *   e1 D1 D_ITER self (same) | e2 first(2) D2 -> 2 D_FIRST_SELF (first-self)
     *   e3 pause(2) D3 block task 2: D_SAME pause self, ends exceptionally (same)
     *   e4 end(2) D4 -> 1 D_END | e5 pause(1) D5 -> 1 D_SAME (same) | e6 pause(1) D6 -> 1 D_SAME (same)
     * </pre>
     *
     * Old rule: D1 D2 D3 / D1 D2 D3 D5 D6 same: 8 of 10.
     */
    @Test
    public void blockPathsCountsByHand() throws Exception {
        Block b = run("block");
        identities(b, true);
        b.eq(2, "ITER_STARTED");
        b.eq(1, "ITER_REEXEC");
        b.eq(10, "ENABLES");
        b.eq(6, "ENABLES_PAUSE");
        b.eq(2, "ENABLES_FIRST");
        b.eq(2, "ENABLES_END");
        b.eq(10, "DECISIONS");
        b.eq(2, "D_ITER");
        b.eq(2, "D_FIRST_SELF");
        b.eq(1, "D_BLOCK");
        b.eq(1, "D_STOP");
        b.eq(3, "D_SAME");
        b.eq(1, "D_END");
        b.eq(1, "D_BLOCK_SELF");
        b.eq(0, "D_STOP_SELF");
        b.eq(8, "DECISIONS_SAME");
        assertEquals(1, b.kind("DECISIONS_SAME:D_BLOCK"), b.log);
        assertEquals(1, b.kind("DECISION_RELEASES:D_BLOCK/pause/self"), b.log);
        assertEquals(1, b.kind("DECISION_RELEASES:D_STOP/end/other"), b.log);
        assertEquals(3, b.kind("DECISION_RELEASES:D_SAME/pause/self"), b.log);
        b.eq(10, "DECISION_RELEASES");
        b.eq(10, "RESUMES");
        b.eq(3, "RESUMES_EXCEPTIONAL");
        b.eq(10, "BLOCKED_WAITS");
        b.eq(6, "WAITS_SAME");
        b.eq(6, "WAITS_MARK_SELF_PAUSE");
        b.eq(2, "WAITS_FIRST_SELF");
        b.eq(1, "WAITS_NO_FUTURE");
        b.eq(0, "WAITS_NO_FUTURE_AFTER_ENABLE");
        zero(b, "RESET_RELEASES", "OFFPATH_THREADS", "DECISION_NOT_RELEASED", "DECISION_THREW",
                "WAITS_SEQ_ONLY", "WAITS_RECORD_ONLY", "MARK_CONFLICTS", "RELEASES_OUTSIDE_DECISION");
    }

    /**
     * A stop of a running task, which completes no future. Children 2 and 3 are plain threads; 2
     * sleeps after its first wait, 3 starts after a delay.
     *
     * <pre>
     * iteration 0, script 1 2 BLOCK_EXEC:
     *   e1 pause(1) D1 -> 1 D_ITER self (same)
     *   main: pause(1), starts 2 and 3, waits
     *   e2 first(2) D2 -> 2 D_FIRST_SELF (first-self); 2 runs and sleeps, with no future
     *   e3 first(3) D3 block execution: stop of task 3 = D_BLOCK first self; 3's wait ends
     *      exceptionally (first-self); 3 terminates (no future) and ends
     *   e4 end(3)   D4 stop of task 2 (highest task neither created nor terminated) = D_STOP end
     *      other: 2 has no future, the stop completes nothing
     *   e5 end(2)   D5 stop of task 1 = D_STOP end other; main's wait ends exceptionally;
     *      re-execution
     * iteration 1, script 1 2 3 IDLE 1:
     *   e1 D1 -> 1 D_ITER self (same) | e2 first(2) D2 -> 2 D_FIRST_SELF; 2 sleeps
     *   e3 first(3) D3 -> 3 D_FIRST_SELF | e4 end(3): no task in 10 tries (idle take); 3's end
     *      cleared the current task
     *   e5 end(2)   2 is not the current task, so its end record names no task: D5 -> 1 is D_ITER
     *      (a record without a task) end other; main's wait ends
     * </pre>
     *
     * In iteration 0 the current task at e4 and e5 is the task of the stop before (3, then 2), so
     * those records name their task. 10 enables (2 pausing, 4 first-yield, 4 end), 10 wake-ups, 9
     * decisions, 1 idle take, 8 resumes, all blocked, 2 of them exceptional. Old rule (chosen =
     * last enabler): D1 D2 D3 / D1 D2 D3 same: 6 of 9. Strategy calls: 3 / 3 + 10 + 1.
     */
    @Test
    public void stopOfRunningTaskCountsByHand() throws Exception {
        Block b = run("stopRunning");
        identities(b, true);
        // Takes by queue state: a ready take needs an enable that reaches the queue before the
        // scheduler thread is back at it, which is a race (one was seen in every run, in the
        // stop-all mode), so the split is bounded, not exact: at most 2 of the 10 takes ready.
        assertTrue(b.c("SCHED_BLOCKED_TAKES") >= 8, "blocked takes\n" + b.log);
        b.eq(2, "ITER_STARTED");
        b.eq(1, "ITER_REEXEC");
        b.eq(10, "ENABLES");
        b.eq(2, "ENABLES_PAUSE");
        b.eq(4, "ENABLES_FIRST");
        b.eq(4, "ENABLES_END");
        b.eq(10, "SCHED_WAKEUPS");
        b.eq(9, "DECISIONS");
        b.eq(1, "SCHED_IDLE");
        assertEquals(1, b.kind("SCHED_IDLE:end"), b.log);
        b.eq(3, "D_ITER");
        assertEquals(1, b.kind("DECISIONS:D_ITER/end/other"), b.log);
        b.eq(1, "DECISIONS_NULL_RECORD");
        b.eq(3, "D_FIRST_SELF");
        b.eq(1, "D_BLOCK");
        b.eq(2, "D_STOP");
        b.eq(1, "D_BLOCK_SELF");
        b.eq(0, "D_STOP_SELF");
        b.eq(6, "DECISIONS_SAME");
        b.eq(8, "DECISION_RELEASES");
        b.eq(1, "DECISION_NOT_RELEASED");
        assertEquals(1, b.kind("DECISION_NOT_RELEASED:D_STOP/end/other"), b.log);
        assertEquals(1, b.kind("DECISION_RELEASES:D_STOP/end/other"), b.log);
        assertEquals(1, b.kind("DECISION_RELEASES:D_BLOCK/first/self"), b.log);
        b.eq(8, "RESUMES");
        b.eq(8, "BLOCKED_WAITS");
        b.eq(2, "RESUMES_EXCEPTIONAL");
        b.eq(8, "PARKS");
        b.eq(2, "WAITS_SAME");
        b.eq(4, "WAITS_FIRST_SELF");
        b.eq(4, "THREAD_STARTS");
        b.eq(6, "TASKS");
        assertEquals(17, b.entries("R-strat:next"), b.log);
        assertEquals(10, b.entries("R-sched:sleep"), b.log);
        assertEquals(0, b.meta("decisions_open"), b.log);
        zero(b, "D_SAME", "D_CHANGE", "D_END", "D_FIRST_OTHER", "DECISION_THREW", "TAKES_UNDECIDED",
                "WAITS_NO_FUTURE", "RESET_RELEASES", "TERMINATE_RELEASES", "OFFPATH_THREADS", "MARK_CONFLICTS",
                "WAITS_SEQ_ONLY", "WAITS_RECORD_ONLY", "TAKES_WITHOUT_RECORD");
    }

    /**
     * A child parked at the reset; a thread start pending at the reset; a termination of a pending
     * future. Two iterations, script 1 1 each:
     *
     * <pre>
     *   e1 pause(1) D1 -> 1 D_ITER self (same)
     *   e2 first(2) D2 -> 1 D_FIRST_OTHER: main resumes; the child stays parked on its first wait
     *   main sleeps, then pause(1) (arms a start that no child takes) and terminate(1) (completes
     *   that future: one termination release, its mark never read)
     *   reset: the start is pending; the child's future is completed by the reset (one reset
     *   release), its blocked wait ends with the reset's mark and it goes off the progress path
     * </pre>
     */
    @Test
    public void resetCrossingCountsByHand() throws Exception {
        Block b = run("resetCrossing");
        identities(b, true);
        b.eq(2, "ITER_STARTED");
        b.eq(4, "ENABLES");
        b.eq(4, "DECISIONS");
        b.eq(2, "D_ITER");
        b.eq(2, "D_FIRST_OTHER");
        b.eq(4, "RESUMES");
        b.eq(4, "BLOCKED_WAITS");
        b.eq(6, "PARKS");
        b.eq(2, "WAITS_SAME");
        b.eq(2, "RESET_RELEASES");
        b.eq(2, "RESET_ENDED_WAITS");
        b.eq(2, "RESET_BLOCKED_WAITS");
        b.eq(2, "OFFPATH_THREADS");
        b.eq(2, "STARTS_PENDING_AT_RESET");
        b.eq(2, "TERMINATE_RELEASES");
        assertEquals(2, b.meta("marks_left_terminate"), b.log);
        assertEquals(0, b.meta("marks_left_reset"), b.log);
        zero(b, "TERMINATE_ENDED_WAITS", "WAITS_UNATTRIBUTED", "MARK_CONFLICTS", "CROSSED_UNPARKED",
                "WAITS_NO_FUTURE");
    }

    /**
     * A wait that finds its future complete, an idle take, and the sleep between tries. Two
     * iterations, script 1 1 2 1 IDLE 3 4 1 each:
     *
     * <pre>
     *   e1 pause(1) D1 -> 1 D_ITER self (same)
     *   main: pause(1), starts plain thread 2, sleeps
     *   e2 first(2) D2 -> 1 D_FIRST_OTHER: completes main's future while main sleeps; main's
     *      wait then finds it complete (not blocked)
     *   e3 pause(1) D3 -> 2 D_CHANGE | e4 end(2) D4 -> 1 D_END
     *   main: pause(1), starts plain threads 3 and 4 (4 after a delay), waits
     *   e5 first(3): its take gets no task in 10 tries (an idle take of a first-yield record,
     *      10 tries and 10 sleeps)
     *   e6 first(4) D6 -> 3 D_FIRST_OTHER | e7 end(3) D7 -> 4 D_END | e8 end(4) D8 -> 1 D_END
     * </pre>
     *
     * Per iteration 8 enables and wake-ups (2 pausing, 3 first-yield, 3 end), 7 decisions, 7
     * resumes of which 6 blocked; the old rule: D1 same only.
     */
    @Test
    public void earlyAndIdleCountsByHand() throws Exception {
        Block b = run("early");
        identities(b, true);
        b.eq(2, "ITER_STARTED");
        b.eq(16, "ENABLES");
        b.eq(4, "ENABLES_PAUSE");
        b.eq(6, "ENABLES_FIRST");
        b.eq(6, "ENABLES_END");
        b.eq(16, "SCHED_WAKEUPS");
        b.eq(14, "DECISIONS");
        b.eq(2, "SCHED_IDLE");
        assertEquals(2, b.kind("SCHED_IDLE:first"), b.log);
        b.eq(2, "D_ITER");
        b.eq(4, "D_FIRST_OTHER");
        b.eq(2, "D_CHANGE");
        b.eq(6, "D_END");
        b.eq(14, "RESUMES");
        b.eq(12, "BLOCKED_WAITS");
        b.eq(2, "WAITS_SAME");
        b.eq(8, "TASKS");
        b.eq(6, "THREAD_STARTS");
        b.eq(2, "DECISIONS_SAME");
        assertTrue(b.c("SCHED_READY_TAKES") >= 2, "the take after each idle take finds an enable\n" + b.log);
        assertEquals(34, b.entries("R-strat:next"), b.log);
        assertEquals(20, b.entries("R-sched:sleep"), b.log);
        zero(b, "TAKES_WITHOUT_RECORD", "WAITS_SEQ_ONLY", "WAITS_RECORD_ONLY", "MARK_CONFLICTS",
                "DECISION_NOT_RELEASED", "DECISIONS_NULL_RECORD");
    }

    /**
     * The scheduler thread's loop ends by an exception of the strategy at the take of main's
     * second enable (script 1 THROW): one take without a decision, main's wait stays open.
     */
    @Test
    public void loopExitWithoutDecision() throws Exception {
        Block b = run("loopThrow");
        identities(b, false);
        b.eq(1, "ITER_STARTED");
        b.eq(2, "ENABLES");
        b.eq(2, "SCHED_WAKEUPS");
        b.eq(1, "DECISIONS");
        b.eq(1, "TAKES_UNDECIDED");
        assertEquals(1, b.kind("TAKES_UNDECIDED:pause"), b.log);
        b.eq(1, "SCHED_LOOP_EXITS");
        b.eq(0, "DECISION_THREW");
        b.eq(2, "PARKS");
        b.eq(1, "RESUMES");
        assertEquals(1, b.meta("waits_open"), b.log);
        assertEquals(0, b.meta("takes_open"), b.log);
    }

    /**
     * The loop ends by an exception inside a decision: script 1 99 chooses a task that does not
     * exist; the decision (a pausing record of task 1, another task chosen: D_CHANGE) throws before
     * any completion.
     */
    @Test
    public void loopExitInsideDecision() throws Exception {
        Block b = run("loopBogus");
        identities(b, false);
        b.eq(2, "DECISIONS");
        b.eq(1, "D_ITER");
        b.eq(1, "D_CHANGE");
        b.eq(1, "DECISION_THREW");
        assertEquals(1, b.kind("DECISION_THREW:D_CHANGE/pause/other"), b.log);
        b.eq(1, "DECISION_RELEASES");
        b.eq(1, "SCHED_LOOP_EXITS");
        b.eq(0, "TAKES_UNDECIDED");
        assertEquals(1, b.meta("waits_open"), b.log);
        assertEquals(0, b.meta("decisions_open"), b.log);
    }

    /**
     * Leftovers of an iteration. Two iterations, script 1 each:
     *
     * <pre>
     *   iteration 0: e1 pause(1) D1 -> 1 D_ITER; main adds task 2 and pauses it (a future for 2,
     *     and a thread start armed), starts the carrier and returns
     *   reset: the start is pending (STARTS_PENDING_AT_RESET); 2's future is completed by the reset
     *     (one reset release) and no thread waits on it, so its mark is left (marks_left_reset)
     *   iteration 1: e1 pause(1) D1 -> 1 D_ITER; main sleeps 2 * LATE_MS
     *   the carrier wakes after LATE_MS, in iteration 1: its first runtime entry finds it left
     *     over (CROSSED_UNPARKED) and takes it off the progress path; its second entry is only
     *     stamped (off-path time &gt; 0); both calls exit
     * </pre>
     *
     * 2 enables, 2 decisions (both D_ITER), 3 tasks (main in each iteration and task 2), one
     * off-path thread, by crossing unparked.
     */
    @Test
    public void leftoversCountByHand() throws Exception {
        Block b = run("leftovers");
        identities(b, true);
        b.eq(2, "ITER_STARTED");
        b.eq(2, "ENABLES");
        b.eq(2, "DECISIONS");
        b.eq(2, "D_ITER");
        b.eq(3, "TASKS");
        b.eq(1, "CROSSED_UNPARKED");
        b.eq(1, "OFFPATH_THREADS");
        b.eq(1, "RESET_RELEASES");
        b.eq(1, "STARTS_PENDING_AT_RESET");
        assertEquals(1, b.meta("marks_left_reset"), b.log);
        assertTrue(b.meta("offpath_ns") > 0, "off-path time\n" + b.log);
        zero(b, "RESET_ENDED_WAITS", "TERMINATE_RELEASES", "WAITS_NO_FUTURE", "MARK_CONFLICTS",
                "DECISION_NOT_RELEASED", "DECISION_THREW");
    }

    /**
     * A Must-style program with one receive: main spawns a receiver whose one blocking receive
     * takes main's one message, and awaits it. Per iteration the enables are: main's pause at the
     * iteration's start, the receiver's first yield, its receive request (pause), main's send
     * (pause), main's join request and join completion (pause), the receiver's end: 7, of which 5
     * pausing, 1 first-yield, 1 end; one decision per enable; one thread start; two tasks.
     */
    @Test
    public void mustOneReceiveCountsByHand() throws Exception {
        Block b = run("must");
        identities(b, true);
        Matcher it = Pattern.compile("PROGRAM iterations=(\\d+) complete=(\\d+) blocked=(\\d+)").matcher(b.log);
        assertTrue(it.find(), b.log);
        long n = Long.parseLong(it.group(1));
        assertEquals(1, Long.parseLong(it.group(2)), "one complete graph\n" + b.log);
        assertTrue(n >= 1, b.log);
        b.eq(n, "ITER_STARTED");
        b.eq(7 * n, "ENABLES");
        b.eq(5 * n, "ENABLES_PAUSE");
        b.eq(n, "ENABLES_FIRST");
        b.eq(n, "ENABLES_END");
        b.eq(7 * n, "DECISIONS");
        b.eq(7 * n, "DECISION_RELEASES");
        b.eq(7 * n, "RESUMES");
        b.eq(n, "THREAD_STARTS");
        b.eq(2 * n, "TASKS");
        b.eq(n, "D_ITER");
        b.eq(n, "ITER_UNREPORTED");
        zero(b, "DECISIONS_INTERFERED", "TAKES_WITHOUT_RECORD", "WAITS_SEQ_ONLY", "WAITS_RECORD_ONLY",
                "SAME_RULE_OLD_ONLY", "SAME_RULE_RECORD_ONLY", "MARK_CONFLICTS", "WAITS_NO_FUTURE");
    }
}
