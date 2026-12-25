package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.RegionProfiler.Counter;
import org.mpi_sws.jmc.runtime.RegionProfiler.Handoff;
import org.mpi_sws.jmc.runtime.RegionProfiler.Kind;
import org.mpi_sws.jmc.runtime.RegionProfiler.Region;

/**
 * Tests of the bookkeeping of {@link RegionProfiler}: self time of nested regions, regions left by
 * exception, the stopped clock while parked, residual regions, the hand-off stamps, the two sides
 * of a thread start, the state pool, the cut, the result block's failure handling, and the
 * switched-off profiler. The bookkeeping is driven with explicit clock values.
 */
public class RegionProfilerTest {

    private static final int POP = Region.POP.ordinal();
    private static final int CONS = Region.CONS.ordinal();
    private static final int GUIDE = Region.GUIDE.ordinal();
    private static final int PROG = Region.PROG.ordinal();
    private static final int RESET = Region.RESET_END.ordinal();
    private static final int START_PARENT = Region.RESET_START_PARENT.ordinal();
    private static final int START_GAP = Region.RESET_START_GAP.ordinal();
    private static final int START_CHILD = Region.RESET_START_CHILD.ordinal();
    private static final int YIELD = Region.HANDOFF_YIELD.ordinal();
    private static final int SAME = Region.HANDOFF_SAME.ordinal();
    private static final int CHANGE = Region.HANDOFF_CHANGE.ordinal();

    /** A state as the checker thread has it: program code is the residual, clock running. */
    private static RegionProfiler.ThreadState running(long now) {
        RegionProfiler.ThreadState s = new RegionProfiler.ThreadState();
        s.residual = PROG;
        s.last = now;
        return s;
    }

    /** A nested region's time is subtracted from its parent. */
    @Test
    public void nestedRegionsChargeSelfTime() {
        RegionProfiler.ThreadState s = running(0);
        s.enter(POP, 10);
        s.enter(CONS, 15);
        s.exit(CONS, 45);
        s.enter(GUIDE, 50);
        s.exit(GUIDE, 52);
        s.exit(POP, 60);
        assertEquals(10, s.self[PROG]);
        assertEquals(5 + 5 + 8, s.self[POP]);
        assertEquals(30, s.self[CONS]);
        assertEquals(2, s.self[GUIDE]);
        assertEquals(0, s.depth);
        assertEquals(1, s.entries[POP]);
        assertEquals(1, s.entries[CONS]);
        assertEquals(0, s.counts[Counter.MISMATCHES.ordinal()]);
        // The sum of all regions is the elapsed time.
        long sum = 0;
        for (long v : s.self) {
            sum += v;
        }
        assertEquals(60, sum);
    }

    /** A region closed in a finally block while an exception unwinds is charged correctly. */
    @Test
    public void regionsLeftByExceptionAreClosed() {
        RegionProfiler.ThreadState s = running(0);
        long[] clock = {0};
        assertThrows(IllegalStateException.class, () -> {
            clock[0] = 5;
            s.enter(POP, clock[0]);
            try {
                clock[0] = 7;
                s.enter(CONS, clock[0]);
                try {
                    clock[0] = 20;
                    throw new IllegalStateException("handler left by exception");
                } finally {
                    s.exit(CONS, clock[0]);
                }
            } finally {
                clock[0] = 26;
                s.exit(POP, clock[0]);
            }
        });
        assertEquals(0, s.depth);
        assertEquals(0, s.counts[Counter.MISMATCHES.ordinal()]);
        assertEquals(13, s.self[CONS]);
        assertEquals(2 + 6, s.self[POP]);
        assertEquals(5, s.self[PROG]);
        s.charge(30);
        assertEquals(9, s.self[PROG]);
    }

    /** Closing an outer region while an inner one is open is counted and repairs the stack. */
    @Test
    public void mismatchedExitIsCountedAndRepaired() {
        RegionProfiler.ThreadState s = running(0);
        s.enter(POP, 0);
        s.enter(CONS, 4);
        s.exit(POP, 10);
        assertEquals(0, s.depth);
        assertEquals(1, s.counts[Counter.MISMATCHES.ordinal()]);
        assertEquals(6, s.self[CONS]);
        assertEquals(4, s.self[POP]);
        // An exit of a region that is not open changes nothing but the count.
        s.exit(GUIDE, 12);
        assertEquals(2, s.counts[Counter.MISMATCHES.ordinal()]);
        assertEquals(2, s.self[PROG]);
    }

    /** While the clock is stopped (parked) no region is charged, and the stack is kept. */
    @Test
    public void stoppedClockChargesNothing() {
        RegionProfiler.ThreadState s = running(0);
        s.enter(RESET, 1);
        s.stop(3);
        s.charge(100);
        s.start(100);
        s.start(150); // already running: ignored
        s.exit(RESET, 104);
        assertEquals(2 + 4, s.self[RESET]);
        assertEquals(1, s.self[PROG]);
        // Exiting with a stopped clock keeps it stopped.
        s.enter(POP, 110);
        s.stop(111);
        s.exit(POP, 200);
        assertEquals(1, s.self[POP]);
        assertEquals(-1, s.last);
        assertEquals(1 + 6, s.self[PROG]);
    }

    /** The residual region takes the time outside regions; changing it charges the old one. */
    @Test
    public void residualChangeChargesTheOldResidual() {
        RegionProfiler.ThreadState s = running(0);
        s.residual(RESET, 1, 10);
        s.enter(POP, 15);
        s.exit(POP, 18);
        s.residual(PROG, 0, 30);
        s.charge(31);
        assertEquals(10 + 1, s.self[PROG]);
        assertEquals(5 + 12, s.self[RESET]);
        assertEquals(3, s.self[POP]);
    }

    /** Kind tables grow as needed and the stack grows past its initial size. */
    @Test
    public void kindTablesAndDeepStacks() {
        RegionProfiler.ThreadState s = running(0);
        s.addKind(Counter.PUSHED.ordinal(), 3, 1);
        s.addKind(Counter.PUSHED.ordinal(), 40, 2);
        assertEquals(1, s.kinds[Counter.PUSHED.ordinal()][3]);
        assertEquals(2, s.kinds[Counter.PUSHED.ordinal()][40]);
        for (int i = 0; i < 40; i++) {
            s.enter(i % 2 == 0 ? POP : CONS, i);
        }
        for (int i = 39; i >= 0; i--) {
            s.exit(i % 2 == 0 ? POP : CONS, 40 + (39 - i));
        }
        assertEquals(0, s.depth);
        assertEquals(0, s.counts[Counter.MISMATCHES.ordinal()]);
        assertEquals(79, s.self[POP] + s.self[CONS]);
    }

    /** Off (the test JVM does not set the property): every entry point is a no-op. */
    @Test
    public void offIsNoOp() {
        assertFalse(RegionProfiler.ON);
        RegionProfiler.begin();
        RegionProfiler.enter(Region.POP);
        RegionProfiler.count(Counter.CLONES);
        RegionProfiler.countKind(Counter.PUSHED, 1);
        RegionProfiler.add(Counter.RF_CANDS, 5);
        RegionProfiler.sitePause(1L);
        RegionProfiler.siteEnd(1L);
        RegionProfiler.siteFirst(2L);
        RegionProfiler.stepSkipped(RegionProfiler.SKIP_REENTRY);
        RegionProfiler.stepBegin();
        RegionProfiler.decided(1L);
        RegionProfiler.blockChoice();
        RegionProfiler.decidedStop(1L);
        RegionProfiler.decisionDone();
        RegionProfiler.stepIdle();
        RegionProfiler.stepThrew(false);
        java.util.concurrent.CompletableFuture<Object> f = new java.util.concurrent.CompletableFuture<>();
        assertFalse(RegionProfiler.releasing(f, RegionProfiler.CAUSE_DECISION));
        RegionProfiler.released(f, RegionProfiler.CAUSE_DECISION, false, true);
        RegionProfiler.parkBegin(f);
        RegionProfiler.resumed(f);
        RegionProfiler.waitWithoutFuture();
        RegionProfiler.iterationBegin();
        RegionProfiler.startsAtReset();
        RegionProfiler.firstStartOpen();
        RegionProfiler.firstStartClose();
        RegionProfiler.startupUntilResume();
        RegionProfiler.teardownUntilEntry();
        RegionProfiler.runtimeEntry();
        RegionProfiler.threadStart();
        RegionProfiler.iterationRetained(3);
        RegionProfiler.iterationEnded(4, false);
        RegionProfiler.iterationCommit(true);
        RegionProfiler.exit(Region.POP);
        RegionProfiler.cut();
        RegionProfiler.threadDone();
        RegionProfiler.end("build/region-profiler-test");
        assertEquals(0, RegionProfiler.stateCount());
        assertFalse(java.nio.file.Files.exists(
                java.nio.file.Paths.get("build/region-profiler-test/jmc-regions.tsv")));
    }

    /** Entering a region with a stopped clock restarts the clock and is counted. */
    @Test
    public void enterOnStoppedClockRestartsAndCounts() {
        RegionProfiler.ThreadState s = new RegionProfiler.ThreadState();
        s.enter(POP, 10);
        s.exit(POP, 14);
        s.charge(20);
        assertEquals(4, s.self[POP]);
        assertEquals(6, s.self[PROG]);
        assertEquals(1, s.counts[Counter.ENTER_ON_STOPPED.ordinal()]);
        s.enter(POP, 25);
        assertEquals(1, s.counts[Counter.ENTER_ON_STOPPED.ordinal()]);
    }

    /**
     * The second hand-off half is charged once, to the thread whose wait the decision ends, and
     * its stamp is cleared. The decision stops the clock of the thread that runs the step; nothing
     * is charged to the first half.
     */
    @Test
    public void handoffHalvesAreChargedOnceAndCleared() {
        RegionProfiler.Handoff h = new RegionProfiler.Handoff();
        RegionProfiler.ThreadState task = running(0);
        h.site(task, 7L, RegionProfiler.Y_PAUSE);
        h.stepBegin(task);
        assertEquals(0, task.last);
        h.decided(task, 7L, RegionProfiler.PATH_CHOICE, 112);
        assertEquals(112, task.self[PROG]);
        assertEquals(-1, task.last);
        Long mark = task.decisionCode;
        h.waitEnded(task, mark, true, false, 120);
        assertEquals(8, task.self[SAME]);
        assertEquals(1, task.entries[SAME]);
        // A second resume without a new stamp charges nothing.
        h.waitEnded(task, mark, true, false, 140);
        assertEquals(8, task.self[SAME]);
        assertEquals(1, task.entries[SAME]);
        assertEquals(0, task.self[YIELD]);
        assertEquals(0, task.entries[YIELD]);
        assertEquals(1, task.counts[Counter.SITE_CALLS.ordinal()]);
        assertEquals(1, task.counts[Counter.SITE_CALLS_PAUSE.ordinal()]);
        assertEquals(1, task.counts[Counter.STEPS.ordinal()]);
        assertEquals(2, task.counts[Counter.RESUMES.ordinal()]);
        assertEquals(1, task.counts[Counter.WAITS_SAME.ordinal()]);
        assertEquals(0, task.counts[Counter.SCHED_WAKEUPS.ordinal()]);
        assertEquals(0, task.counts[Counter.ENABLES.ordinal()]);
    }

    /** A decision for the yielding task is "same", for another task "change". */
    @Test
    public void handoffSameAndChangeAreClassified() {
        RegionProfiler.Handoff h = new RegionProfiler.Handoff();
        RegionProfiler.ThreadState a = running(0);
        RegionProfiler.ThreadState b = new RegionProfiler.ThreadState();
        h.site(a, 1L, RegionProfiler.Y_PAUSE);
        h.stepBegin(a);
        h.decided(a, 1L, RegionProfiler.PATH_CHOICE, 13);
        h.waitEnded(a, a.decisionCode, true, false, 16);
        h.site(a, 1L, RegionProfiler.Y_PAUSE);
        h.stepBegin(a);
        h.decided(a, 2L, RegionProfiler.PATH_CHOICE, 25);
        h.waitEnded(b, a.decisionCode, true, false, 35);
        assertEquals(3, a.self[SAME]);
        assertEquals(0, a.self[CHANGE]);
        assertEquals(10, b.self[CHANGE]);
        assertEquals(0, b.self[SAME]);
        assertEquals(1, a.counts[Counter.DECISIONS_SAME.ordinal()]);
        assertEquals(1, a.counts[Counter.DECISIONS_CHANGE.ordinal()]);
        assertEquals(2, a.counts[Counter.DECISIONS.ordinal()]);
        assertEquals(1, a.counts[Counter.D_SAME.ordinal()]);
        assertEquals(1, a.counts[Counter.D_CHANGE.ordinal()]);
    }

    /**
     * A skipped step is counted by its reason and leaves no record: the next step of the same
     * thread takes the next sequence number, and the skipped call's task is not the last yielder.
     */
    @Test
    public void skippedStepLeavesNoRecord() {
        RegionProfiler.Handoff h = new RegionProfiler.Handoff();
        RegionProfiler.ThreadState a = running(0);
        RegionProfiler.ThreadState b = running(0);
        h.site(a, 1L, RegionProfiler.Y_PAUSE);
        h.skipped(a, RegionProfiler.SKIP_LEFTOVER);
        assertFalse(a.sitePending);
        assertEquals(0, h.seq.get());
        assertNull(h.yieldTask);
        assertEquals(-1, a.waitSeq);
        h.site(b, 2L, RegionProfiler.Y_FIRST);
        h.stepBegin(b);
        assertEquals(1, h.seq.get());
        assertEquals(Long.valueOf(2L), h.yieldTask);
        assertEquals(1, b.waitSeq);
        assertEquals(RegionProfiler.Y_FIRST, b.waitType);
        h.site(a, 1L, RegionProfiler.Y_END);
        h.skipped(a, RegionProfiler.SKIP_FAILED);
        assertEquals(2, a.counts[Counter.SITE_CALLS.ordinal()]);
        assertEquals(1, a.counts[Counter.SITE_CALLS_PAUSE.ordinal()]);
        assertEquals(1, a.counts[Counter.SITE_CALLS_END.ordinal()]);
        assertEquals(2, a.counts[Counter.STEP_SKIPS.ordinal()]);
        assertEquals(1, kind(a, Counter.STEP_SKIPS, RegionProfiler.SKIP_LEFTOVER));
        assertEquals(1, kind(a, Counter.STEP_SKIPS, RegionProfiler.SKIP_FAILED));
        assertEquals(0, a.counts[Counter.STEPS.ordinal()]);
        assertEquals(1, b.counts[Counter.SITE_CALLS_FIRST.ordinal()]);
        assertEquals(1, b.counts[Counter.STEPS.ordinal()]);
        // site calls = steps + skips.
        long sites = a.counts[Counter.SITE_CALLS.ordinal()] + b.counts[Counter.SITE_CALLS.ordinal()];
        long steps = a.counts[Counter.STEPS.ordinal()] + b.counts[Counter.STEPS.ordinal()];
        long skips = a.counts[Counter.STEP_SKIPS.ordinal()] + b.counts[Counter.STEP_SKIPS.ordinal()];
        assertEquals(sites, steps + skips);
    }

    /** Parent parks before the child's first entry: the gap is the child's, nothing overlaps. */
    @Test
    public void startGapIsChargedToTheChild() {
        RegionProfiler.StartPair p = new RegionProfiler.StartPair();
        RegionProfiler.ThreadState parent = running(0);
        parent.residual(START_PARENT, RegionProfiler.MODE_UNTIL_RESUME, 10);
        p.arm(parent);
        parent.stop(50);
        p.parentParked(parent, 50);
        RegionProfiler.ThreadState child = new RegionProfiler.ThreadState();
        child.reuse();
        p.childEntered(child, 80);
        child.charge(90);
        assertEquals(40, parent.self[START_PARENT]);
        assertEquals(30, child.self[START_GAP]);
        assertEquals(10, child.self[START_CHILD]);
        assertEquals(1, child.counts[Counter.START_PAIRS.ordinal()]);
        assertEquals(0, parent.counts[Counter.START_OVERLAPS.ordinal()]);
        assertFalse(child.fresh);
        assertFalse(parent.startParent);
        // Wall 0..90 = parent 0..50 + child 50..90, each instant once.
        assertEquals(90, parent.self[PROG] + parent.self[START_PARENT] + child.self[START_GAP]
                + child.self[START_CHILD]);
    }

    /** Child enters before the parent parks: the overlap is taken off the parent and counted. */
    @Test
    public void startOverlapIsTakenOffTheParent() {
        RegionProfiler.StartPair p = new RegionProfiler.StartPair();
        RegionProfiler.ThreadState parent = running(0);
        parent.residual(START_PARENT, RegionProfiler.MODE_UNTIL_RESUME, 10);
        p.arm(parent);
        RegionProfiler.ThreadState child = new RegionProfiler.ThreadState();
        child.reuse();
        p.childEntered(child, 30);
        parent.stop(45);
        p.parentParked(parent, 45);
        child.charge(60);
        assertEquals(20, parent.self[START_PARENT]);
        assertEquals(0, child.self[START_GAP]);
        assertEquals(30, child.self[START_CHILD]);
        assertEquals(1, parent.counts[Counter.START_OVERLAPS.ordinal()]);
        assertEquals(15, parent.counts[Counter.START_OVERLAP_NS.ordinal()]);
        assertEquals(1, parent.counts[Counter.START_PAIRS.ordinal()]);
        // Wall 0..60 is charged once: parent 0..30, child 30..60.
        assertEquals(60, parent.self[PROG] + parent.self[START_PARENT] + child.self[START_CHILD]);
        // A later entry of another new thread with no start pending is not paired.
        RegionProfiler.ThreadState other = new RegionProfiler.ThreadState();
        other.reuse();
        p.childEntered(other, 70);
        assertEquals(1, other.counts[Counter.CHILD_UNPAIRED.ordinal()]);
        assertEquals(0, other.self[START_GAP]);
    }

    /** A recycled state keeps its sums in the totals; only its stack and clock are reset. */
    @Test
    public void recycledStateKeepsItsSums() {
        RegionProfiler.Pool pool = new RegionProfiler.Pool();
        RegionProfiler.ThreadState s = pool.acquire();
        s.start(0);
        s.enter(POP, 0);
        s.exit(POP, 9);
        s.add(Counter.CLONES.ordinal(), 2);
        s.addKind(Counter.PUSHED.ordinal(), 1, 3);
        pool.release(s);
        RegionProfiler.ThreadState t = pool.acquire();
        assertSame(s, t);
        assertEquals(-1, t.last);
        assertEquals(0, t.depth);
        assertEquals(START_CHILD, t.residual);
        assertEquals(1, pool.all.size());
        RegionProfiler.ThreadState u = pool.acquire();
        u.start(0);
        u.enter(POP, 0);
        u.exit(POP, 5);
        long[][] tot = pool.totals();
        assertEquals(14, tot[0][POP]);
        assertEquals(2, tot[1][POP]);
        assertEquals(2, tot[2][Counter.CLONES.ordinal()]);
        assertEquals(3, pool.kindTotals(Counter.PUSHED.ordinal())[1]);
        assertEquals(2, pool.all.size());
    }

    /** The block's values after the cut are the totals minus the totals at the cut. */
    @Test
    public void cutIsSubtracted() {
        int nr = Region.values().length;
        int nc = Counter.values().length;
        long[][] end = {new long[nr], new long[nr], new long[nc]};
        long[][] cut = {new long[nr], new long[nr], new long[nc]};
        end[0][POP] = 100;
        cut[0][POP] = 30;
        end[1][POP] = 10;
        cut[1][POP] = 4;
        end[2][Counter.ITER_COMPLETE.ordinal()] = 50;
        cut[2][Counter.ITER_COMPLETE.ordinal()] = 1;
        List<String> rows = RegionProfiler.coreRows(1000, 800, end, cut);
        assertTrue(rows.contains("meta\twall_ns\t1000\t800"));
        assertTrue(rows.contains("meta\tregions_sum_ns\t100\t70"));
        assertTrue(rows.contains("meta\tR-other_ns\t900\t730"));
        assertTrue(rows.contains("region\tR-pop\t100\t70"));
        assertTrue(rows.contains("entries\tR-pop\t10\t6"));
        assertTrue(rows.contains("counter\tITER_COMPLETE\t50\t49"));
        // Without a cut nothing is subtracted.
        assertTrue(RegionProfiler.coreRows(1000, 1000, end, null)
                .contains("region\tR-pop\t100\t100"));
    }

    /** A committed iteration adds its counts; an iteration that did not start adds nothing. */
    @Test
    public void iterationCommitCountsStartedIterationsOnly() {
        RegionProfiler.ThreadState s = running(0);
        long[] p = {5, 9, 1};
        RegionProfiler.commit(s, p, true);
        assertEquals(1, s.counts[Counter.ITER_COMPLETE.ordinal()]);
        assertEquals(9, s.counts[Counter.EV_END_COMPLETE.ordinal()]);
        assertEquals(5, s.counts[Counter.EV_RETAINED.ordinal()]);
        assertEquals(0, p[0] + p[1] + p[2]);
        long[] q = {5, 9, 2};
        RegionProfiler.commit(s, q, false);
        assertEquals(0, s.counts[Counter.ITER_BLOCKED.ordinal()]);
        assertEquals(5, s.counts[Counter.EV_RETAINED.ordinal()]);
    }

    /** A failure while the block is built or written becomes a row or a message, never a throw. */
    @Test
    public void blockFailuresDoNotThrow() {
        List<String> lines = new ArrayList<>();
        RegionProfiler.guarded(lines, () -> {
            throw new IllegalStateException("boom");
        });
        RegionProfiler.guarded(lines, () -> {
            throw new NoClassDefFoundError("missing");
        });
        RegionProfiler.guarded(lines, () -> lines.add("ok"));
        assertEquals(3, lines.size());
        assertTrue(lines.get(0).startsWith("meta\tprofiler_error\tjava.lang.IllegalStateException"));
        assertTrue(lines.get(1).startsWith("meta\tprofiler_error\tjava.lang.NoClassDefFoundError"));
        assertEquals("ok", lines.get(2));
        // No report directory and no output property: Paths.get(null, ...) fails inside.
        String err = RegionProfiler.writeBlock("x\n", null, null);
        assertNotNull(err);
    }

    private static long c(RegionProfiler.ThreadState s, Counter k) {
        return s.counts[k.ordinal()];
    }

    private static long kind(RegionProfiler.ThreadState s, Counter k, int i) {
        long[] t = s.kinds[k.ordinal()];
        return t == null || i >= t.length ? 0 : t[i];
    }

    private static int index(Kind k, int y, boolean self) {
        return k.ordinal() * 8 + y * 2 + (self ? 1 : 0);
    }

    private static long sum(Counter k, RegionProfiler.ThreadState... states) {
        long n = 0;
        for (RegionProfiler.ThreadState s : states) {
            n += s.counts[k.ordinal()];
        }
        return n;
    }

    private static long kindSum(Counter k, int i, RegionProfiler.ThreadState... states) {
        long n = 0;
        for (RegionProfiler.ThreadState s : states) {
            n += kind(s, k, i);
        }
        return n;
    }

    /**
     * One hand-built step, run by the yielder's thread: the site call, the step's begin, the
     * decision at {@code t + 3}, and the chosen waiter's wait ended at {@code t + 3 + d}.
     */
    private static void step(Handoff h, RegionProfiler.ThreadState yielder,
            Long task, int type, Long chosen, int path, RegionProfiler.ThreadState waiter, long t, long d) {
        h.site(yielder, task, type);
        h.stepBegin(yielder);
        h.decided(yielder, chosen, path, t + 3);
        h.waitEnded(waiter, yielder.decisionCode, true, false, t + 3 + d);
    }

    /**
     * Each of the eight kinds once, with the second-half charge d = 1..8 of decision k; each
     * decision is taken by the thread of its site call:
     *
     * <pre>
     *  k  site (seq)     chosen  path    kind           waiter  old rule  waiter's seq test
     *  1  pause a (1)    1       choice  D_ITER  self   a       same      1 = last: same
     *  2  pause a (2)    1       choice  D_SAME         a       same      same
     *  3  pause a (3)    2       choice  D_CHANGE       b       change    b never paused
     *  4  end   b (4)    1       choice  D_END          a       change    a's 3 is not last
     *  5  first c (5)    3       choice  D_FIRST_SELF   c       same      first-self
     *  6  first c (6)    1       choice  D_FIRST_OTHER  a       change    a cleared at 4
     *  7  pause a (7)    1       stop    D_STOP  self   a       same      same
     *  8  pause a (8)    2       block   D_BLOCK        b       change    b's end sets none
     * </pre>
     */
    @Test
    public void eightKindsByHand() {
        Handoff h = new Handoff();
        RegionProfiler.ThreadState a = running(0);
        RegionProfiler.ThreadState b = new RegionProfiler.ThreadState();
        RegionProfiler.ThreadState cc = new RegionProfiler.ThreadState();
        RegionProfiler.ThreadState[] all = {a, b, cc};
        int pause = RegionProfiler.Y_PAUSE;
        int end = RegionProfiler.Y_END;
        int first = RegionProfiler.Y_FIRST;
        h.iterFirst = true;
        step(h, a, 1L, pause, 1L, RegionProfiler.PATH_CHOICE, a, 100, 1);
        step(h, a, 1L, pause, 1L, RegionProfiler.PATH_CHOICE, a, 200, 2);
        step(h, a, 1L, pause, 2L, RegionProfiler.PATH_CHOICE, b, 300, 3);
        step(h, b, 2L, end, 1L, RegionProfiler.PATH_CHOICE, a, 400, 4);
        step(h, cc, 3L, first, 3L, RegionProfiler.PATH_CHOICE, cc, 500, 5);
        step(h, cc, 3L, first, 1L, RegionProfiler.PATH_CHOICE, a, 600, 6);
        step(h, a, 1L, pause, 1L, RegionProfiler.PATH_STOP, a, 700, 7);
        step(h, a, 1L, pause, 2L, RegionProfiler.PATH_BLOCK, b, 800, 8);
        for (Counter k : new Counter[] {Counter.D_ITER, Counter.D_SAME, Counter.D_CHANGE, Counter.D_END,
                Counter.D_FIRST_SELF, Counter.D_FIRST_OTHER, Counter.D_STOP, Counter.D_BLOCK}) {
            assertEquals(1, sum(k, all), k.name());
        }
        // Decisions by the deciding thread: a 1, 2, 3, 7, 8; b 4; c 5, 6.
        assertEquals(5, c(a, Counter.DECISIONS));
        assertEquals(1, c(b, Counter.DECISIONS));
        assertEquals(2, c(cc, Counter.DECISIONS));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_ITER, pause, true), all));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_SAME, pause, true), all));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_CHANGE, pause, false), all));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_END, end, false), all));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_FIRST_SELF, first, true), all));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_FIRST_OTHER, first, false), all));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_STOP, pause, true), all));
        assertEquals(1, kindSum(Counter.DECISIONS, index(Kind.D_BLOCK, pause, false), all));
        assertEquals(1, sum(Counter.D_ITER_SELF, all));
        assertEquals(1, sum(Counter.D_STOP_SELF, all));
        assertEquals(0, sum(Counter.D_END_SELF, all));
        assertEquals(0, sum(Counter.D_BLOCK_SELF, all));
        // Old rule: 1, 2, 5, 7 same.
        assertEquals(4, sum(Counter.DECISIONS_SAME, all));
        assertEquals(4, sum(Counter.DECISIONS_CHANGE, all));
        assertEquals(1, kindSum(Counter.DECISIONS_SAME, Kind.D_ITER.ordinal(), all));
        assertEquals(1, kindSum(Counter.DECISIONS_SAME, Kind.D_SAME.ordinal(), all));
        assertEquals(1, kindSum(Counter.DECISIONS_SAME, Kind.D_FIRST_SELF.ordinal(), all));
        assertEquals(1, kindSum(Counter.DECISIONS_SAME, Kind.D_STOP.ordinal(), all));
        assertEquals(0, sum(Counter.SAME_RULE_OLD_ONLY, all) + sum(Counter.SAME_RULE_RECORD_ONLY, all));
        assertEquals(0, sum(Counter.DECISIONS_INTERFERED, all));
        assertEquals(0, sum(Counter.DECISION_STAMPS_OVERWRITTEN, all));
        // Waiter side.
        assertEquals(3, c(a, Counter.WAITS_SAME));
        assertEquals(3, c(a, Counter.WAITS_MARK_SELF_PAUSE));
        assertEquals(1, c(cc, Counter.WAITS_FIRST_SELF));
        assertEquals(1, c(cc, Counter.WAITS_MARK_SELF_FIRST));
        assertEquals(0, c(b, Counter.WAITS_SAME) + c(b, Counter.WAITS_FIRST_SELF));
        assertEquals(5, c(a, Counter.RESUMES));
        assertEquals(2, c(b, Counter.RESUMES));
        assertEquals(1, c(cc, Counter.RESUMES));
        for (RegionProfiler.ThreadState s : all) {
            assertEquals(0, c(s, Counter.WAITS_SEQ_ONLY) + c(s, Counter.WAITS_RECORD_ONLY));
            assertEquals(0, c(s, Counter.BLOCKED_WAITS));
        }
        // Site calls by type, one step each, one record each; no enable, take or first half.
        assertEquals(5, c(a, Counter.SITE_CALLS_PAUSE));
        assertEquals(1, c(b, Counter.SITE_CALLS_END));
        assertEquals(2, c(cc, Counter.SITE_CALLS_FIRST));
        assertEquals(8, sum(Counter.SITE_CALLS, all));
        assertEquals(8, sum(Counter.STEPS, all));
        assertEquals(8, h.seq.get());
        assertEquals(0, sum(Counter.ENABLES, all));
        assertEquals(0, sum(Counter.SCHED_WAKEUPS, all));
        assertEquals(0, sum(Counter.SCHED_BLOCKED_TAKES, all));
        for (RegionProfiler.ThreadState s : all) {
            assertEquals(0, s.self[YIELD]);
            assertEquals(0, s.entries[YIELD]);
        }
        // Second halves by kind, on the waiters.
        int other = Region.HANDOFF_OTHER.ordinal();
        assertEquals(1 + 7, a.self[other]);
        assertEquals(8, b.self[other]);
        assertEquals(2, a.self[SAME]);
        assertEquals(3, b.self[CHANGE]);
        assertEquals(4, a.self[Region.HANDOFF_END.ordinal()]);
        assertEquals(5, cc.self[Region.HANDOFF_FIRST_SELF.ordinal()]);
        assertEquals(6, a.self[Region.HANDOFF_FIRST_OTHER.ordinal()]);
        // The old rule's split: same 1, 2, 7 (a) and 5 (c); change 3, 8 (b) and 4, 6 (a).
        assertEquals(3, c(a, Counter.HANDOFF_OLD_SAME_N));
        assertEquals(1 + 2 + 7, c(a, Counter.HANDOFF_OLD_SAME_NS));
        assertEquals(5, c(cc, Counter.HANDOFF_OLD_SAME_NS));
        assertEquals(2, c(b, Counter.HANDOFF_OLD_CHANGE_N));
        assertEquals(3 + 8, c(b, Counter.HANDOFF_OLD_CHANGE_NS));
        assertEquals(4 + 6, c(a, Counter.HANDOFF_OLD_CHANGE_NS));
    }

    /** The precedence of the kinds: block, stop, iteration (first, no record, no task), then type. */
    @Test
    public void kindPrecedence() {
        Handoff.Record pause = new Handoff.Record(1L, RegionProfiler.Y_PAUSE, 1);
        Handoff.Record anon = new Handoff.Record(null, RegionProfiler.Y_PAUSE, 1);
        Handoff.Record end = new Handoff.Record(1L, RegionProfiler.Y_END, 1);
        Handoff.Record first = new Handoff.Record(1L, RegionProfiler.Y_FIRST, 1);
        assertSame(Kind.D_BLOCK, Handoff.classify(pause, RegionProfiler.PATH_BLOCK, true, 1L));
        assertSame(Kind.D_STOP, Handoff.classify(pause, RegionProfiler.PATH_STOP, true, 1L));
        assertSame(Kind.D_ITER, Handoff.classify(pause, RegionProfiler.PATH_CHOICE, true, 1L));
        assertSame(Kind.D_ITER, Handoff.classify(null, RegionProfiler.PATH_CHOICE, false, 1L));
        assertSame(Kind.D_ITER, Handoff.classify(anon, RegionProfiler.PATH_CHOICE, false, 1L));
        assertSame(Kind.D_FIRST_SELF, Handoff.classify(first, RegionProfiler.PATH_CHOICE, false, 1L));
        assertSame(Kind.D_FIRST_OTHER, Handoff.classify(first, RegionProfiler.PATH_CHOICE, false, 2L));
        assertSame(Kind.D_END, Handoff.classify(end, RegionProfiler.PATH_CHOICE, false, 1L));
        assertSame(Kind.D_SAME, Handoff.classify(pause, RegionProfiler.PATH_CHOICE, false, 1L));
        assertSame(Kind.D_CHANGE, Handoff.classify(pause, RegionProfiler.PATH_CHOICE, false, 2L));
    }

    /**
     * The correction counters and their bound I + N0 + Nn, each term reached once. Under the
     * scheduler lock no two steps overlap and every step has a record, so I = N0 = 0 in a run;
     * here the terms are built by hand:
     *
     * <pre>
     * (i)   steps of a (seq 1) and b (seq 2) begun before a's decision, which decides a
     *       (interfered, I = 1); a's wait: flag set, seq test fails: record-only. The old rule names
     *       b: record-only on the decision side. Then b's decision decides b: both rules agree.
     * (ii)  a's step (seq 3) decides b (change). A step of b without a site call (no record,
     *       N0 = 1) decides a: no flag, a's seq 3 is the last: seq-only. Old rule same, record
     *       not: old-only.
     * (iii) a pausing record without a task (Nn = 1) decides a: D_ITER, no flag; a's seq 4 is the
     *       last: seq-only.
     * </pre>
     */
    @Test
    public void correctionCountersReachTheirBound() {
        Handoff h = new Handoff();
        RegionProfiler.ThreadState a = running(0);
        RegionProfiler.ThreadState b = running(0);
        RegionProfiler.ThreadState[] all = {a, b};
        int pause = RegionProfiler.Y_PAUSE;
        int choice = RegionProfiler.PATH_CHOICE;
        // (i)
        h.site(a, 1L, pause);
        h.stepBegin(a);
        h.site(b, 2L, pause);
        h.stepBegin(b);
        h.decided(a, 1L, choice, 13);
        h.waitEnded(a, a.decisionCode, true, false, 14);
        h.decided(b, 2L, choice, 16);
        h.waitEnded(b, b.decisionCode, true, false, 17);
        assertEquals(1, c(a, Counter.DECISIONS_INTERFERED));
        assertEquals(0, c(b, Counter.DECISIONS_INTERFERED));
        assertEquals(1, c(a, Counter.SAME_RULE_RECORD_ONLY));
        assertEquals(1, c(a, Counter.WAITS_RECORD_ONLY));
        assertEquals(1, kind(a, Counter.WAITS_RECORD_ONLY, pause));
        assertEquals(0, c(a, Counter.WAITS_SAME));
        assertEquals(1, c(b, Counter.WAITS_SAME));
        assertEquals(2, sum(Counter.D_SAME, all));
        // (ii)
        h.site(a, 1L, pause);
        h.stepBegin(a);
        h.decided(a, 2L, choice, 22);
        h.waitEnded(b, a.decisionCode, true, false, 23);
        h.stepBegin(b);
        h.decided(b, 1L, choice, 25);
        h.waitEnded(a, b.decisionCode, true, false, 26);
        long n0 = sum(Counter.STEPS, all) - sum(Counter.SITE_CALLS, all);
        assertEquals(1, n0);
        assertEquals(1, kind(b, Counter.DECISIONS, index(Kind.D_ITER, RegionProfiler.Y_NONE, false)));
        assertEquals(1, c(b, Counter.SAME_RULE_OLD_ONLY));
        assertEquals(1, c(a, Counter.WAITS_SEQ_ONLY));
        assertEquals(1, c(a, Counter.WAITS_SAME));
        // (iii)
        h.site(a, null, pause);
        h.stepBegin(a);
        h.decided(a, 1L, choice, 32);
        h.waitEnded(a, a.decisionCode, true, false, 33);
        assertEquals(1, c(a, Counter.DECISIONS_NULL_RECORD));
        assertEquals(2, sum(Counter.D_ITER, all));
        assertEquals(2, c(a, Counter.WAITS_SEQ_ONLY));
        assertEquals(2, kind(a, Counter.WAITS_SEQ_ONLY, pause));
        assertEquals(2, c(a, Counter.WAITS_SAME));
        long i = sum(Counter.DECISIONS_INTERFERED, all);
        long nn = sum(Counter.DECISIONS_NULL_RECORD, all);
        long q1 = sum(Counter.WAITS_SEQ_ONLY, all) + sum(Counter.WAITS_RECORD_ONLY, all);
        long q2 = sum(Counter.SAME_RULE_OLD_ONLY, all) + sum(Counter.SAME_RULE_RECORD_ONLY, all);
        // The waiter-side bound reached; the decision side within it (a record without a task
        // names no task on either side).
        assertEquals(i + n0 + nn, q1);
        assertEquals(2, q2);
        assertTrue(q2 <= i + n0 + nn);
        // same waits = flag - record-only + seq-only.
        long same = sum(Counter.WAITS_SAME, all);
        long flag = sum(Counter.WAITS_MARK_SELF_PAUSE, all);
        assertEquals(3, same);
        assertEquals(2, flag);
        assertEquals(same, flag - kind(a, Counter.WAITS_RECORD_ONLY, pause) + kind(a, Counter.WAITS_SEQ_ONLY, pause));
    }

    /**
     * A wait's end by its cause: reset (off the path, its blocked flag counted apart), termination,
     * no mark, not done, a decision that completed it exceptionally, and a decision on a wait
     * that found its future complete. A decision's stamp is charged only by a decision-ended wait.
     */
    @Test
    public void waitEndsByCause() {
        Handoff h = new Handoff();
        RegionProfiler.ThreadState s = running(0);
        h.decisionStamp = 50;
        h.decisionRegion = SAME;
        s.waitBlocked = true;
        assertTrue(h.waitEnded(s, (long) RegionProfiler.CAUSE_RESET, true, false, 55));
        assertEquals(1, c(s, Counter.RESET_ENDED_WAITS));
        assertEquals(1, c(s, Counter.RESET_BLOCKED_WAITS));
        assertEquals(0, c(s, Counter.BLOCKED_WAITS));
        assertEquals(0, c(s, Counter.RESUMES));
        assertEquals(50, h.decisionStamp);
        s.waitBlocked = false;
        assertFalse(h.waitEnded(s, (long) RegionProfiler.CAUSE_TERMINATE, true, false, 56));
        assertEquals(1, c(s, Counter.TERMINATE_ENDED_WAITS));
        assertEquals(0, c(s, Counter.TERMINATE_BLOCKED_WAITS));
        assertFalse(h.waitEnded(s, null, true, false, 57));
        assertEquals(1, c(s, Counter.WAITS_UNATTRIBUTED));
        assertFalse(h.waitEnded(s, null, false, false, 58));
        assertEquals(1, c(s, Counter.WAITS_INTERRUPTED));
        assertEquals(50, h.decisionStamp);
        assertEquals(0, s.self[SAME]);
        s.waitBlocked = true;
        assertFalse(h.waitEnded(s, (long) RegionProfiler.CAUSE_DECISION, true, true, 60));
        assertEquals(1, c(s, Counter.RESUMES));
        assertEquals(1, c(s, Counter.BLOCKED_WAITS));
        assertEquals(1, c(s, Counter.RESUMES_EXCEPTIONAL));
        assertEquals(10, s.self[SAME]);
        assertEquals(RegionProfiler.NONE, h.decisionStamp);
        s.waitBlocked = false;
        assertFalse(h.waitEnded(s, (long) RegionProfiler.CAUSE_DECISION, true, false, 70));
        assertEquals(2, c(s, Counter.RESUMES));
        assertEquals(1, c(s, Counter.BLOCKED_WAITS));
        assertEquals(1, c(s, Counter.RESUMES_EXCEPTIONAL));
        assertEquals(0, c(s, Counter.WAITS_SAME));
    }

    /**
     * Off (the test JVM does not set the property): calling every entry allocates nothing on the
     * calling thread (the thread's allocated bytes through {@code ThreadMXBean}). A single batch is
     * not enough: when the compiled measuring loop of {@code offCalls} is deoptimized at its exit
     * test during the first measured batch, the thread is charged with small String and byte[]
     * allocations whose top frame is that loop header, with no profiler frame on the stack (seen
     * as 1176 bytes in a batch of 100000 rounds). So five batches are measured: at most one may
     * allocate anything, and that one at most {@link #ONE_OFF_BYTES} bytes. This is weaker than
     * requiring zero in every batch: an allocation in one batch only, below that cap, passes.
     */
    @Test
    public void offPathAllocatesNothing() {
        assertFalse(RegionProfiler.ON);
        com.sun.management.ThreadMXBean mx =
                (com.sun.management.ThreadMXBean) java.lang.management.ManagementFactory.getThreadMXBean();
        assertTrue(mx.isThreadAllocatedMemorySupported());
        mx.setThreadAllocatedMemoryEnabled(true);
        java.util.concurrent.CompletableFuture<Object> f = new java.util.concurrent.CompletableFuture<>();
        Long task = 7L;
        for (int r = 0; r < 5; r++) {
            offCalls(f, task, 10_000);
        }
        int rounds = 100_000;
        int nonZero = 0;
        StringBuilder all = new StringBuilder();
        for (int b = 0; b < 5; b++) {
            long a0 = mx.getCurrentThreadAllocatedBytes();
            long a1 = mx.getCurrentThreadAllocatedBytes();
            offCalls(f, task, rounds);
            long a2 = mx.getCurrentThreadAllocatedBytes();
            long bytes = (a2 - a1) - (a1 - a0);
            all.append(' ').append(bytes);
            assertTrue(bytes <= ONE_OFF_BYTES, "bytes allocated by " + rounds + " rounds of off-path calls:" + all);
            if (bytes != 0) {
                nonZero++;
            }
        }
        assertTrue(nonZero <= 1, "batches of " + rounds + " rounds of off-path calls that allocated:" + all);
    }

    /** The most bytes the one batch that allocates may show (the JVM's own one-off allocation). */
    private static final long ONE_OFF_BYTES = 4096;

    private static void offCalls(java.util.concurrent.CompletableFuture<Object> f, Long task, int n) {
        for (int i = 0; i < n; i++) {
            RegionProfiler.enter(Region.POP);
            RegionProfiler.exit(Region.POP);
            RegionProfiler.count(Counter.CLONES);
            RegionProfiler.countKind(Counter.PUSHED, 1);
            RegionProfiler.add(Counter.RF_CANDS, 5);
            RegionProfiler.sitePause(task);
            RegionProfiler.siteEnd(task);
            RegionProfiler.siteFirst(task);
            RegionProfiler.stepSkipped(RegionProfiler.SKIP_REENTRY);
            RegionProfiler.stepBegin();
            RegionProfiler.decided(task);
            RegionProfiler.blockChoice();
            RegionProfiler.decidedStop(task);
            RegionProfiler.decisionDone();
            RegionProfiler.stepIdle();
            RegionProfiler.stepThrew(false);
            boolean own = RegionProfiler.releasing(f, RegionProfiler.CAUSE_DECISION);
            RegionProfiler.released(f, RegionProfiler.CAUSE_DECISION, own, true);
            RegionProfiler.parkBegin(f);
            RegionProfiler.resumed(f);
            RegionProfiler.waitWithoutFuture();
            RegionProfiler.iterationBegin();
            RegionProfiler.startsAtReset();
            RegionProfiler.firstStartOpen();
            RegionProfiler.firstStartClose();
            RegionProfiler.startupUntilResume();
            RegionProfiler.teardownUntilEntry();
            RegionProfiler.runtimeEntry();
            RegionProfiler.threadStart();
            RegionProfiler.iterationRetained(3);
            RegionProfiler.iterationEnded(4, false);
            RegionProfiler.iterationCommit(true);
            RegionProfiler.threadDone();
        }
    }
}
