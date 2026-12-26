package org.mpi_sws.jmc.runtime;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.LockSupport;

/**
 * Wall-clock region timers and event counters of one model-checking run, for profiling where the
 * checker's time goes.
 *
 * <p><b>Switch.</b> The profiler is on only when the system property {@value #PROPERTY} is {@code
 * true} when this class is initialised. When it is off, {@link #ON} is a {@code false} compile-time
 * constant of the JIT: every public method returns before reading a clock, touching a thread-local
 * or allocating anything. The call sites still evaluate their arguments; all of them are getters.
 *
 * <p><b>Regions.</b> Every instant a thread of the run spends on the checker's progress path is
 * charged to exactly one {@link Region} of that thread: the innermost region the thread has
 * entered and not left (a region's time is its self time; nested regions subtract from their
 * parent), or, outside every region, the thread's residual region (program code by default). A
 * thread's clock is stopped while it is parked waiting for its turn, so parked time is not charged
 * to any region. The latency of a transfer of control between threads is charged to the hand-off
 * regions: from the scheduler's decision to the moment the chosen task returns from its wait, split
 * by the kind of the decision. The scheduling step runs on the thread that calls a scheduler site,
 * inside {@link Region#SCHED}; there is no scheduler thread, so the first hand-off half ({@link
 * Region#HANDOFF_YIELD}, from an enable to a scheduler thread's wake-up) has no source and stays 0.
 *
 * <p><b>Clock rules.</b> A thread's clock runs from its first runtime entry (a new thread) or from
 * {@link #begin()} (the checker thread); it stops when the thread takes a scheduling decision or
 * parks, and restarts when its wait returns. Entering a
 * region with a stopped clock restarts the clock and is counted ({@link Counter#ENTER_ON_STOPPED});
 * on the paths of the twin programs this does not happen.
 *
 * <p><b>Thread start.</b> A thread start is split between the starting thread (the parent) and the
 * new thread (the child). The parent owns the time from its pause before {@code Thread.start} to
 * its park after it, or to the child's first runtime entry if that comes first ({@link
 * Region#RESET_START_PARENT}); the child owns the time from the parent's park to its own first
 * runtime entry, during which no thread of the run is clocked ({@link Region#RESET_START_GAP}),
 * and its own time outside regions from that entry to its first resume ({@link
 * Region#RESET_START_CHILD}). When the child's first entry precedes the parent's park, both clocks
 * run in between; that interval is taken off the parent and counted ({@link
 * Counter#START_OVERLAPS}, {@link Counter#START_OVERLAP_NS}), so no instant is charged twice.
 *
 * <p><b>Accumulation.</b> Each thread accumulates into its own {@link ThreadState}, reached through
 * a thread-local; there is no lock on the hot path (the only lock is taken twice per thread start,
 * by the parent's park and the child's first entry). States of finished threads are recycled for
 * new threads through a lock-free pool, so their sums are kept. {@link #end(String)} adds up all
 * states and prints one machine-readable block.
 *
 * <p><b>Failures.</b> No method lets an exception reach the runtime: a hook that fails is counted
 * and its first message is kept, and both are rows of the result block; a failure while the block
 * is built is a row of the block too, and the run continues.
 *
 * <p>Callers close regions in {@code finally} blocks, because the checker's handlers leave by
 * exception. {@link #exit(Region)} names the region it closes; a mismatch is counted and repaired.
 *
 * <p><b>Decisions and waits.</b> Every call of a scheduler site leaves a record (the yielding
 * task, the kind of yield, a sequence number) when its scheduling step begins, under the scheduler
 * lock; the step's decision is classified by that record into exactly one {@link Kind}. A step that
 * the site skips leaves no record and is counted by the reason it was skipped. Counters of the
 * scheduler thread (its takes and wake-ups, the enables of it) have no source and stay 0. Every
 * completion of a task's future by a decision, by the iteration reset or by a termination marks the future with its
 * cause before it completes it; the wait that returns from that future reads the mark and is counted under that cause.
 * A wait ended by the reset stops its thread's clock for good: the thread is off the progress path, and only its later
 * runtime entries are stamped (the off-path row).
 */
public final class RegionProfiler {

    /** The system property that switches the profiler on. */
    public static final String PROPERTY = "jmc.regions";

    /** Optional system property: the file the result block is written to. */
    public static final String OUT_PROPERTY = "jmc.regions.out";

    /** Whether the profiler is on; fixed when the class is initialised. */
    public static final boolean ON = Boolean.getBoolean(PROPERTY);

    /** The regions of the checker's progress path. */
    public enum Region {
        /** Start of an execution: {@code JmcRuntime.initIteration}. */
        RESET_INIT("R-reset:init"),
        /** End of an execution: the checker's per-iteration reset, commit and periodic GC. */
        RESET_END("R-reset:end"),
        /** Thread start, parent side: from its pause before {@code Thread.start} to its park. */
        RESET_START_PARENT("R-reset:start-parent"),
        /** Thread start gap: from the parent's park to the child's first runtime entry. */
        RESET_START_GAP("R-reset:start-gap"),
        /** Thread start, child side: from its first runtime entry to its first resume. */
        RESET_START_CHILD("R-reset:start-child"),
        /** Thread join: from the joining thread's resume to its next runtime entry. */
        RESET_JOIN("R-reset:join"),
        /** Choosing the next revisit: worklist pop, restriction of the graph. */
        POP("R-pop"),
        /** Building the replay schedule from the consistency witness. */
        GUIDE("R-guide"),
        /** Handling an event while the execution is guided by the replay schedule. */
        REPLAY("R-replay"),
        /** Constructing and inserting a fresh event. */
        EVENT("R-event"),
        /** Enumerating read-from, coherence and backward-revisit candidates of fresh events. */
        CAND("R-cand"),
        /** Maximality checks of backward-revisit candidates. */
        MAX("R-max"),
        /** Consistency checks and what they build. */
        CONS("R-cons"),
        /** Graph copies and revisit pushes. */
        COPY("R-copy"),
        /** Scheduling decision and the runnable-task bookkeeping. */
        SCHED("R-sched"),
        /** Program code and instrumentation glue (the residual of program threads). */
        PROG("R-prog"),
        /** Rendering and logging that is built whatever the log level. */
        DIAG("R-diag"),
        /**
         * Hand-off from an enable of a scheduler thread to that thread running. Stays 0: the scheduling step runs on
         * the thread that calls a scheduler site, so there is no scheduler thread to enable and no such hand-off.
         */
        HANDOFF_YIELD("R-handoff:yield"),
        /** Hand-off: from a {@link Kind#D_SAME} decision to the chosen task running. */
        HANDOFF_SAME("R-handoff:resume-same"),
        /** Hand-off: from a {@link Kind#D_CHANGE} decision to the chosen task running. */
        HANDOFF_CHANGE("R-handoff:resume-change"),
        /** Hand-off: from a {@link Kind#D_END} decision to the chosen task running. */
        HANDOFF_END("R-handoff:resume-end"),
        /** Hand-off: from a {@link Kind#D_FIRST_SELF} decision to the chosen task running. */
        HANDOFF_FIRST_SELF("R-handoff:resume-first-self"),
        /** Hand-off: from a {@link Kind#D_FIRST_OTHER} decision to the chosen task running. */
        HANDOFF_FIRST_OTHER("R-handoff:resume-first-other"),
        /** Hand-off: from a {@code D_ITER}, {@code D_STOP} or {@code D_BLOCK} decision on. */
        HANDOFF_OTHER("R-handoff:resume-other"),
        /** The strategy's {@code initIteration}, called by the scheduler. */
        STRAT_INIT("R-strat:init"),
        /** The strategy's {@code updateEvent}, called by the scheduler. */
        STRAT_EVENT("R-strat:event"),
        /** The strategy's {@code nextTask}, called by a scheduling step. */
        STRAT_NEXT("R-strat:next"),
        /** The strategy's {@code resetIteration}, called by the scheduler. */
        STRAT_RESET("R-strat:reset"),
        /** A scheduling step's sleep between two tries of {@code nextTask}. */
        SCHED_SLEEP("R-sched:sleep"),
        /** Reset: {@code Generation.advance}. */
        RESET_ADVANCE("R-reset:advance"),
        /** Reset: the scheduler's {@code resetIteration}, without the strategy's own time. */
        RESET_STRATEGY("R-reset:strategy"),
        /** Reset: {@code TaskManager.reset}. */
        RESET_TASKS("R-reset:task-manager"),
        /** Reset: {@code JmcRuntimeUtils.clearSyncLocks}. */
        RESET_SYNC("R-reset:sync-locks"),
        /** Start of an execution: the re-initialisation of static state. */
        RESET_STATICS("R-reset:statics"),
        /** End of an execution: the periodic {@code System.gc()}. */
        RESET_GC("R-reset:gc");

        /** The region's name in the result block. */
        private final String label;

        Region(String label) {
            this.label = label;
        }

        /**
         * Returns the region's name in the result block.
         *
         * @return the name
         */
        public String label() {
            return label;
        }
    }

    /** The counters of the run. */
    public enum Counter {
        /** Iterations whose start the checker completed. */
        ITER_STARTED,
        /** Started iterations that ended with a complete graph. */
        ITER_COMPLETE,
        /** Started iterations that ended with a blocked graph. */
        ITER_BLOCKED,
        /** Started iterations whose end state no strategy reported. */
        ITER_UNREPORTED,
        /** Iterations ended by a re-execution request (not counted by the checker). */
        ITER_REEXEC,
        /** Iterations whose main task was halted. */
        ITER_MAIN_HALTED,
        /** Graph events retained at the start of started iterations (the replayed prefix). */
        EV_RETAINED,
        /** Graph events added (net) by fresh events during started iterations. */
        EV_FRESH_ADDED,
        /** Graph events of complete graphs at the end of their iteration. */
        EV_END_COMPLETE,
        /** Graph events of blocked graphs at the end of their iteration. */
        EV_END_BLOCKED,
        /** Runtime events passed to the strategy (counted by the scheduler, after its stop-all test). */
        RT_EVENTS,
        /** Strategy events handled while guided (per kind in the kind table). */
        EV_GUIDED,
        /** Strategy events handled fresh (per kind in the kind table). */
        EV_FRESH,
        /** Events inserted into a graph by {@code addEvent} (per kind in the kind table). */
        GRAPH_ADD,
        /** Revisit items pushed (per kind in the kind table). */
        PUSHED,
        /** Revisit items popped (per kind in the kind table). */
        POPPED,
        /** Popped forward items that gave a consistent graph (per kind in the kind table). */
        POPPED_VALID,
        /** Popped forward items that gave no consistent graph (per kind in the kind table). */
        POPPED_INVALID,
        /** Fresh plain or exclusive reads handled. */
        RF_READS,
        /** Read-from candidates of fresh reads (the coherence-maximal write included). */
        RF_CANDS,
        /** Fresh reads whose coherence-maximal write happens before them (one candidate). */
        RF_SHORTCUT,
        /** Fresh reads with exactly one candidate (shortcut or no alternative). */
        RF_CHOICE_FREE,
        /** Fresh plain writes handled. */
        CO_WRITES,
        /** Alternative coherence placings of fresh writes. */
        CO_CANDS,
        /** Backward-revisit candidates (potential reads) of fresh writes. */
        BWD_CANDS,
        /** Fresh writes with no alternative placing and no backward-revisit candidate. */
        WRITE_CHOICE_FREE,
        /** Fresh lock-acquire reads handled. */
        LOCK_READS,
        /** Lock-acquire reads that blocked their task. */
        LOCK_BLOCKED,
        /** Alternative lock writes of lock-acquire reads. */
        LOCK_RF_CANDS,
        /** Backward-revisit candidates of lock-acquire writes. */
        LOCK_BWD_CANDS,
        /** Lock backward revisits rejected by the exclusive-read check. */
        LOCK_RDX_REJECTED,
        /** Maximality checks. */
        MAX_CHECKS,
        /** Maximality checks passed. */
        MAX_PASS,
        /** Nodes examined by maximality checks (each builds two debug strings). */
        MAX_NODES,
        /** Execution-graph copies. */
        CLONES,
        /** Execution-graph copies made for a backward-revisit view. */
        CLONES_VIEW,
        /** Execution-graph copies made by a consistency check. */
        CLONES_CONS,
        /** Consistency checks (each one topological sort). */
        CONS_CHECKS,
        /** Consistency checks made when a revisit item is popped. */
        CONS_AT_POP,
        /** Consistency checks made when a backward-revisit item is pushed. */
        CONS_AT_PUSH,
        /** Replay schedules built. */
        GUIDES,
        /** Tasks created (the main task of each iteration included). */
        TASKS,
        /** Program threads that took their first turn. */
        THREAD_STARTS,
        /** Thread starts whose parent park and child entry were both seen (gap or overlap). */
        START_PAIRS,
        /** Thread starts in which the child's first runtime entry preceded the parent's park. */
        START_OVERLAPS,
        /** Nanoseconds of those overlaps, taken off the parent's start region. */
        START_OVERLAP_NS,
        /** Thread starts armed by a parent for which no child entry was seen. */
        START_UNPAIRED,
        /** First runtime entries of new threads with no thread start pending. */
        CHILD_UNPAIRED,
        /**
         * Enables of a scheduler thread. Reads 0: the scheduling step runs on the thread that calls a scheduler site,
         * so there is no scheduler thread to enable (see {@link #SITE_CALLS}).
         */
        ENABLES,
        /**
         * Wake-ups of a scheduler thread. Reads 0: the scheduling step runs on the thread that calls a scheduler site,
         * so there is no scheduler thread to wake (see {@link #STEPS}).
         */
        SCHED_WAKEUPS,
        /** Scheduling decisions (counted at the decision, not as the sum of the kinds). */
        DECISIONS,
        /** Decisions that chose the task of the last step's site call (the yielding task; the old rule). */
        DECISIONS_SAME,
        /** Decisions that chose another task than that of the last step's site call (the old rule). */
        DECISIONS_CHANGE,
        /** Scheduling steps that ended without a decision ({@code nextTask} gave no choice in all its tries). */
        SCHED_IDLE,
        /** Waits of a task on its future (every wait that found a future). */
        PARKS,
        /** Region exits that did not match the innermost open region. */
        MISMATCHES,
        /** Region entries with a stopped clock (the clock is restarted). */
        ENTER_ON_STOPPED,
        /** Decisions of kind {@link Kind#D_SAME}. */
        D_SAME,
        /** Decisions of kind {@link Kind#D_CHANGE}. */
        D_CHANGE,
        /** Decisions of kind {@link Kind#D_END}. */
        D_END,
        /** Decisions of kind {@link Kind#D_FIRST_SELF}. */
        D_FIRST_SELF,
        /** Decisions of kind {@link Kind#D_FIRST_OTHER}. */
        D_FIRST_OTHER,
        /** Decisions of kind {@link Kind#D_ITER}. */
        D_ITER,
        /** Decisions of kind {@link Kind#D_STOP}. */
        D_STOP,
        /** Decisions of kind {@link Kind#D_BLOCK}. */
        D_BLOCK,
        /** {@code D_ITER} decisions that chose the task of their step's record. */
        D_ITER_SELF,
        /** {@code D_END} decisions that chose the task of their step's record. */
        D_END_SELF,
        /** {@code D_STOP} decisions that chose the task of their step's record. */
        D_STOP_SELF,
        /** {@code D_BLOCK} decisions that chose the task of their step's record. */
        D_BLOCK_SELF,
        /**
         * Enables of a scheduler thread by a pausing yield. Reads 0: the scheduling step runs on the thread that calls
         * a scheduler site, so there is no scheduler thread (see {@link #SITE_CALLS_PAUSE}).
         */
        ENABLES_PAUSE,
        /**
         * Enables of a scheduler thread by a yield that does not pause. Reads 0: the scheduling step runs on the thread
         * that calls a scheduler site, so there is no scheduler thread (see {@link #SITE_CALLS_END}).
         */
        ENABLES_END,
        /**
         * Enables of a scheduler thread by a new task's first yield. Reads 0: the scheduling step runs on the thread
         * that calls a scheduler site, so there is no scheduler thread (see {@link #SITE_CALLS_FIRST}).
         */
        ENABLES_FIRST,
        /**
         * Enables made while an earlier enable's record was not yet taken. Reads 0: there is no queue of records; a
         * step takes its own site call's record under the scheduler lock.
         */
        ENABLE_BACKLOG,
        /**
         * Takes of a scheduler thread that found its queue empty. Reads 0: the scheduling step runs on the thread that
         * calls a scheduler site, so there is no scheduler thread and no queue.
         */
        SCHED_BLOCKED_TAKES,
        /**
         * Takes of a scheduler thread that found an item already queued. Reads 0: the scheduling step runs on the
         * thread that calls a scheduler site, so there is no scheduler thread and no queue.
         */
        SCHED_READY_TAKES,
        /** Takes that found no record of an enable. Reads 0: a step always has its own site call's record. */
        TAKES_WITHOUT_RECORD,
        /**
         * Takes of a scheduler thread that ended by an exception. Reads 0: the scheduling step runs on the thread that
         * calls a scheduler site, so there is no scheduler thread (see {@link #STEPS_UNDECIDED}).
         */
        TAKES_UNDECIDED,
        /**
         * Exits of a scheduler thread's loop by an exception. Reads 0: the scheduling step runs on the thread that
         * calls a scheduler site, so there is no scheduler thread and no loop (see {@link #STEPS_THREW}).
         */
        SCHED_LOOP_EXITS,
        /** Decisions after which the decision's own completion of a future returned true. */
        DECISION_RELEASES,
        /** Decisions that completed no future (none pending, or already complete). */
        DECISION_NOT_RELEASED,
        /** Decisions whose scheduling call ended by an exception before any completion. */
        DECISION_THREW,
        /** Decisions taken while the hand-off stamp of the previous one was not consumed. */
        DECISION_STAMPS_OVERWRITTEN,
        /** Futures that the iteration reset completed (its {@code complete} returned true). */
        RESET_RELEASES,
        /** Futures that a termination completed (its {@code complete} returned true). */
        TERMINATE_RELEASES,
        /** Completions that returned true although another completer held the future's mark. */
        MARK_CONFLICTS,
        /** Waits ended by a decision, normally or by an exception. */
        RESUMES,
        /** Those of {@link #RESUMES} whose future was not complete when the wait began. */
        BLOCKED_WAITS,
        /** Waits ended by the iteration reset. */
        RESET_ENDED_WAITS,
        /** Those of {@link #RESET_ENDED_WAITS} whose future was not complete when the wait began. */
        RESET_BLOCKED_WAITS,
        /** Waits ended by a termination. */
        TERMINATE_ENDED_WAITS,
        /** Those of {@link #TERMINATE_ENDED_WAITS} whose future was not complete at the start. */
        TERMINATE_BLOCKED_WAITS,
        /** Waits whose future was complete but carried no mark. */
        WAITS_UNATTRIBUTED,
        /** Waits that ended with their future not complete (an interrupt). */
        WAITS_INTERRUPTED,
        /** Waits that found no future of their task (nothing to wait on). */
        WAITS_NO_FUTURE,
        /**
         * Those of {@link #WAITS_NO_FUTURE} after a site call of the waiter not yet ended by a wait:
         * the reset removed the future between the yield and the wait.
         */
        WAITS_NO_FUTURE_AFTER_ENABLE,
        /** Decisions whose step's record is not the last record before the decision. */
        DECISIONS_INTERFERED,
        /** Decisions whose step's record names no yielding task ({@code D_ITER} by precedence). */
        DECISIONS_NULL_RECORD,
        /**
         * Decision-ended waits of a task whose pausing yield's site call was the last site call
         * before the decision (the waiter's side of the same-task count).
         */
        WAITS_SAME,
        /** Decision-ended waits of a new task whose first yield's site call was the last before the decision. */
        WAITS_FIRST_SELF,
        /** Decision-ended waits whose decision chose the task of a pausing record it took. */
        WAITS_MARK_SELF_PAUSE,
        /** Decision-ended waits whose decision chose the task of a first-yield record it took. */
        WAITS_MARK_SELF_FIRST,
        /** Waits counted in {@link #WAITS_SAME} or {@link #WAITS_FIRST_SELF} without the mark's flag. */
        WAITS_SEQ_ONLY,
        /** Waits with the mark's self flag not counted in {@link #WAITS_SAME} or {@link #WAITS_FIRST_SELF}. */
        WAITS_RECORD_ONLY,
        /** Those of {@link #RESUMES} whose future was completed exceptionally (a stop, a block). */
        RESUMES_EXCEPTIONAL,
        /** Decision-cause completions that returned true outside an open decision. */
        RELEASES_OUTSIDE_DECISION,
        /** Decisions "same" by the old rule (last site call) that did not choose their record's task. */
        SAME_RULE_OLD_ONLY,
        /** Decisions that chose their record's task but were not "same" by the old rule. */
        SAME_RULE_RECORD_ONLY,
        /** Threads whose wait the reset ended: off the progress path from then on. */
        OFFPATH_THREADS,
        /** New threads whose first runtime entry came after their iteration ended. */
        CROSSED_UNPARKED,
        /** Thread starts still pending when the iteration was reset. */
        STARTS_PENDING_AT_RESET,
        /** Windows from the end of {@code initIteration} to the first new task of the iteration. */
        FIRST_START_WINDOWS,
        /** Program self time of the main thread inside those windows, nanoseconds. */
        FIRST_START_PROG_NS,
        /** Wall time of those windows, nanoseconds. */
        FIRST_START_WALL_NS,
        /** Iterations whose window closed without a new task. */
        FIRST_START_UNCLOSED,
        /** Periodic {@code System.gc()} calls of the checker. */
        GC_CALLS,
        /** Nanoseconds of the second hand-off half of decisions that were "same" by the old rule. */
        HANDOFF_OLD_SAME_NS,
        /** Second hand-off halves of decisions that were "same" by the old rule. */
        HANDOFF_OLD_SAME_N,
        /** Nanoseconds of the second hand-off half of decisions that were "change" by the old rule. */
        HANDOFF_OLD_CHANGE_NS,
        /** Second hand-off halves of decisions that were "change" by the old rule. */
        HANDOFF_OLD_CHANGE_N,
        /** Calls of a scheduler site that reached the scheduling step's checks. */
        SITE_CALLS,
        /** Site calls by a pausing yield of the current task. */
        SITE_CALLS_PAUSE,
        /** Site calls by a yield that does not pause (the yielder ends). */
        SITE_CALLS_END,
        /** Site calls by a new task's first yield. */
        SITE_CALLS_FIRST,
        /** Scheduling steps begun (after the checks, under the scheduler lock). */
        STEPS,
        /** Site calls whose step was skipped (per reason in the kind table). */
        STEP_SKIPS,
        /** Steps that ended by an exception (kind table: failure, leftover exit). */
        STEPS_THREW,
        /** Of those, steps that ended before a decision or an idle end (per record type). */
        STEPS_UNDECIDED
    }

    /**
     * The kind of a scheduling decision. A decision takes the first kind that applies, in the order
     * {@code D_BLOCK}, {@code D_STOP}, {@code D_ITER}, {@code D_FIRST_*}, {@code D_END}, then
     * {@code D_SAME}/{@code D_CHANGE}, by the record of its step.
     */
    public enum Kind {
        /** After a pausing yield of a task, the decision chooses that task. */
        D_SAME(Counter.D_SAME, Region.HANDOFF_SAME),
        /** After a pausing yield of a task, the decision chooses another task. */
        D_CHANGE(Counter.D_CHANGE, Region.HANDOFF_CHANGE),
        /** After a yield that does not pause (the yielder ends). */
        D_END(Counter.D_END, Region.HANDOFF_END),
        /** After a new task's first yield, the decision chooses that task. */
        D_FIRST_SELF(Counter.D_FIRST_SELF, Region.HANDOFF_FIRST_SELF),
        /** After a new task's first yield, the decision chooses another task. */
        D_FIRST_OTHER(Counter.D_FIRST_OTHER, Region.HANDOFF_FIRST_OTHER),
        /** The first decision of an iteration, or a decision whose step has no record. */
        D_ITER(Counter.D_ITER, Region.HANDOFF_OTHER),
        /** A stop taken by a scheduling step in stop-all mode. */
        D_STOP(Counter.D_STOP, Region.HANDOFF_OTHER),
        /** A block-execution choice, with the stop it takes at once. */
        D_BLOCK(Counter.D_BLOCK, Region.HANDOFF_OTHER);

        /** The kind's counter. */
        final Counter counter;
        /** The region of the second hand-off half after a decision of this kind. */
        final Region handoff;

        Kind(Counter counter, Region handoff) {
            this.counter = counter;
            this.handoff = handoff;
        }
    }

    /** Record type: no record. */
    static final int Y_NONE = 0;
    /** Record type: a pausing yield of the current task. */
    static final int Y_PAUSE = 1;
    /** Record type: a yield that does not pause. */
    static final int Y_END = 2;
    /** Record type: a new task's first yield. */
    static final int Y_FIRST = 3;
    /** Names of the record types. */
    private static final String[] Y_NAMES = {"none", "pause", "end", "first"};

    /** Decision path: a choice that is neither a stop nor a block-execution choice. */
    static final int PATH_CHOICE = 0;
    /** Decision path: a stop taken by a scheduling step in stop-all mode. */
    static final int PATH_STOP = 1;
    /** Decision path: the stop of a block-execution choice. */
    static final int PATH_BLOCK = 2;

    /** Skip reason: the calling thread already runs a step. */
    public static final int SKIP_REENTRY = 0;
    /** Skip reason: the calling thread had a pending interrupt. */
    public static final int SKIP_INTERRUPT = 1;
    /** Skip reason: the calling thread is left over from an earlier iteration or check. */
    public static final int SKIP_LEFTOVER = 2;
    /** Skip reason: the scheduler was shut down. */
    public static final int SKIP_SHUTDOWN = 3;
    /** Skip reason: an earlier step failed. */
    public static final int SKIP_FAILED = 4;
    /** Names of the skip reasons. */
    private static final String[] SKIP_NAMES = {"reentry", "interrupt", "leftover", "shutdown", "failed"};

    /** Completion cause: a decision. */
    public static final int CAUSE_DECISION = 1;
    /** Completion cause: the iteration reset. */
    public static final int CAUSE_RESET = 2;
    /** Completion cause: a termination. */
    public static final int CAUSE_TERMINATE = 3;
    /** Mark flag: the decision chose the task of a pausing-yield record. */
    static final long MARK_SELF_PAUSE = 4;
    /** Mark flag: the decision chose the task of a first-yield record. */
    static final long MARK_SELF_FIRST = 8;
    /** Mark: the bits below the site-call sequence number at the decision. */
    static final int MARK_SHIFT = 4;

    /** The kind tables: counters split by an enum ordinal of the strategy. */
    private static final String[][] KIND_NAMES = new String[Counter.values().length][];

    private static final int NR = Region.values().length;
    private static final int NC = Counter.values().length;

    /** Marker of an absent clock stamp. */
    static final long NONE = Long.MIN_VALUE;

    /** Residual mode: program code. */
    static final int MODE_PROG = 0;
    /** Residual mode: start-up until the thread's next resume. */
    static final int MODE_UNTIL_RESUME = 1;
    /** Residual mode: teardown until the thread's next runtime entry. */
    static final int MODE_UNTIL_ENTRY = 2;

    /** The states of the run ({@code null} when off). */
    private static final Pool POOL = ON ? new Pool() : null;
    /** The current thread's state ({@code null} when off). */
    private static final ThreadLocal<ThreadState> LOCAL = ON ? new ThreadLocal<>() : null;
    /** The hand-off stamps ({@code null} when off). */
    private static final Handoff HANDOFF = ON ? new Handoff() : null;
    /** The pending thread start; also the lock of its two sides ({@code null} when off). */
    private static final StartPair START = ON ? new StartPair() : null;
    /** Completion marks of futures not yet read by their wait ({@code null} when off). */
    private static final Map<CompletableFuture<?>, Long> MARKS =
            ON ? new ConcurrentHashMap<>() : null;
    /**
     * Stamps {release, last runtime entry} of an off-path thread, whose state was given back at
     * its release ({@code null} when off).
     */
    private static final ThreadLocal<long[]> OFF = ON ? new ThreadLocal<>() : null;
    /** Nanoseconds from releases to the last runtime entries of off-path threads. */
    private static final LongAdder OFFPATH_NS = ON ? new LongAdder() : null;
    /** {@link #OFFPATH_NS} at the cut. */
    private static long offpathCut;
    /** Site calls by threads off the progress path (no record). */
    private static final LongAdder OFFPATH_ENABLES = ON ? new LongAdder() : null;
    /** Futures completed by threads off the progress path (their marks are kept, not counted). */
    private static final LongAdder OFFPATH_COMPLETIONS = ON ? new LongAdder() : null;
    /**
     * Futures that the resets of this run completed, less the waits on them that have been counted.
     * Every run has its own object, so that a late thread of an earlier run does not change it.
     */
    private static volatile AtomicLong resetUncounted = ON ? new AtomicLong() : null;
    /** How long the end of a run waits for the threads that a reset woke. */
    private static final long LAST_WAITS_NANOS = 2_000_000_000L;

    static {
        if (ON) {
            int nk = Kind.values().length;
            String[] names = new String[nk * 8];
            for (Kind k : Kind.values()) {
                for (int y = 0; y < 4; y++) {
                    for (int self = 0; self < 2; self++) {
                        names[k.ordinal() * 8 + y * 2 + self] =
                                k.name() + "/" + Y_NAMES[y] + "/" + (self == 1 ? "self" : "other");
                    }
                }
            }
            KIND_NAMES[Counter.DECISIONS.ordinal()] = names;
            KIND_NAMES[Counter.DECISION_RELEASES.ordinal()] = names;
            KIND_NAMES[Counter.DECISION_NOT_RELEASED.ordinal()] = names;
            KIND_NAMES[Counter.DECISION_THREW.ordinal()] = names;
            KIND_NAMES[Counter.TAKES_UNDECIDED.ordinal()] = Y_NAMES;
            KIND_NAMES[Counter.STEPS_UNDECIDED.ordinal()] = Y_NAMES;
            KIND_NAMES[Counter.STEP_SKIPS.ordinal()] = SKIP_NAMES;
            KIND_NAMES[Counter.STEPS_THREW.ordinal()] = new String[] {"failure", "leftover"};
            KIND_NAMES[Counter.SCHED_IDLE.ordinal()] = Y_NAMES;
            KIND_NAMES[Counter.WAITS_SEQ_ONLY.ordinal()] = Y_NAMES;
            KIND_NAMES[Counter.WAITS_RECORD_ONLY.ordinal()] = Y_NAMES;
            String[] kinds = new String[nk];
            for (Kind k : Kind.values()) {
                kinds[k.ordinal()] = k.name();
            }
            KIND_NAMES[Counter.DECISIONS_SAME.ordinal()] = kinds;
            KIND_NAMES[Counter.MARK_CONFLICTS.ordinal()] = new String[] {"none", "decision", "reset", "terminate"};
        }
    }

    /** Hook failures. */
    private static long hookErrors;
    /** The first hook failure, or {@code null}. */
    private static String firstHookError;

    /** Clock value at {@link #begin()}. */
    private static long beginNanos;
    /** Clock value when iteration 0 ended, or 0. */
    private static long cutNanos;
    /** Totals {self, entries, counts} at the end of iteration 0, or {@code null}. */
    private static long[][] cutTotals;
    /** Allocated bytes and GC count/time at begin. */
    private static long[] jvmBegin;
    /** Allocated bytes and GC count/time when iteration 0 ended. */
    private static long[] jvmCut;

    private RegionProfiler() {}

    /**
     * Per-thread accumulators and region stack. Times are passed in, so the bookkeeping can be
     * tested with a fake clock.
     */
    static final class ThreadState {
        /** Self time per region, nanoseconds. */
        final long[] self = new long[NR];
        /** Entries per region. */
        final long[] entries = new long[NR];
        /** Counter values. */
        final long[] counts = new long[NC];
        /** Kind tables, created on first use. */
        final long[][] kinds = new long[NC][];
        /** Open regions, innermost last. */
        int[] stack = new int[16];
        /** Number of open regions. */
        int depth;
        /** Clock value from which the running time is charged, or -1 when the clock is stopped. */
        long last = -1;
        /** Residual region of the thread. */
        int residual = Region.PROG.ordinal();
        /** Residual mode. */
        int mode = MODE_PROG;
        /** Whether the thread has not yet entered the runtime (a new thread). */
        boolean fresh;
        /** Whether the thread has armed a thread start and not yet parked. */
        boolean startParent;
        /** Whether a site call of the thread waits for its step to begin or to be skipped. */
        boolean sitePending;
        /** The yielding task of that site call, or {@code null}. */
        Long siteTask;
        /** The record type of that site call. */
        int siteType;
        /** The record of the thread's current step, or {@code null}. */
        Handoff.Record taken;
        /** Whether a step is open (no decision, idle end or exception yet). */
        boolean takeOpen;
        /** Whether the next stop is the stop of a block-execution choice. */
        boolean blockPath;
        /** The mark of the thread's last decision, 0 when no decision is open. */
        long decisionCode;
        /** Whether the open decision has completed a future. */
        boolean decisionReleased;
        /** The open decision's entry of the decision table. */
        int decisionIndex;
        /** Whether the thread's current wait found its future not complete. */
        boolean waitBlocked;
        /** Whether the thread is inside a wait on its future. */
        boolean waitOpen;
        /** Sequence number of the thread's last pausing or first-yield site call, or -1. */
        long waitSeq = -1;
        /** Record type of that site call. */
        int waitType;
        /** Start of the open first-start window, or {@link #NONE}. */
        long winStart = NONE;
        /** Program self time when that window opened. */
        long winProg;

        /**
         * Charges the time since the last stamp to the innermost open region (or the residual).
         *
         * @param now the clock value
         */
        void charge(long now) {
            if (last >= 0) {
                int r = depth > 0 ? stack[depth - 1] : residual;
                self[r] += now - last;
            }
        }

        /**
         * Opens a region. A stopped clock is restarted (and counted): the region's time from here
         * on is charged.
         *
         * @param r the region ordinal
         * @param now the clock value
         */
        void enter(int r, long now) {
            if (last < 0) {
                counts[Counter.ENTER_ON_STOPPED.ordinal()]++;
            }
            charge(now);
            if (depth == stack.length) {
                stack = Arrays.copyOf(stack, depth * 2);
            }
            stack[depth++] = r;
            entries[r]++;
            last = now;
        }

        /**
         * Closes a region. If it is not the innermost open region, the mismatch is counted and the
         * stack is cut back to below the innermost occurrence of the region (or left as it is if
         * the region is not open). A stopped clock stays stopped.
         *
         * @param r the region ordinal
         * @param now the clock value
         */
        void exit(int r, long now) {
            charge(now);
            if (depth > 0 && stack[depth - 1] == r) {
                depth--;
            } else {
                counts[Counter.MISMATCHES.ordinal()]++;
                for (int i = depth - 1; i >= 0; i--) {
                    if (stack[i] == r) {
                        depth = i;
                        break;
                    }
                }
            }
            if (last >= 0) {
                last = now;
            }
        }

        /**
         * Stops the clock, charging the running time first.
         *
         * @param now the clock value
         */
        void stop(long now) {
            charge(now);
            last = -1;
        }

        /**
         * Starts the clock if it is stopped.
         *
         * @param now the clock value
         */
        void start(long now) {
            if (last < 0) {
                last = now;
            }
        }

        /**
         * Changes the residual region, charging the running time to the old one first.
         *
         * @param r the new residual region ordinal
         * @param mode the residual mode
         * @param now the clock value
         */
        void residual(int r, int mode, long now) {
            charge(now);
            if (last >= 0) {
                last = now;
            }
            residual = r;
            this.mode = mode;
        }

        /**
         * Marks the thread's return from a wait: a start-up residual ends here.
         *
         * @param now the clock value
         */
        void resume(long now) {
            if (mode == MODE_UNTIL_RESUME) {
                residual = Region.PROG.ordinal();
                mode = MODE_PROG;
            }
            start(now);
        }

        /**
         * Adds to a counter.
         *
         * @param c the counter ordinal
         * @param n the amount
         */
        void add(int c, long n) {
            counts[c] += n;
        }

        /**
         * Adds to an entry of a kind table.
         *
         * @param c the counter ordinal
         * @param kind the kind ordinal
         * @param n the amount
         */
        void addKind(int c, int kind, long n) {
            long[] t = kinds[c];
            if (t == null || kind >= t.length) {
                t = t == null ? new long[Math.max(16, kind + 1)] : Arrays.copyOf(t, kind + 1);
                kinds[c] = t;
            }
            t[kind] += n;
        }

        /** Zeroes the accumulators (not the stack or the clock). */
        void clear() {
            Arrays.fill(self, 0);
            Arrays.fill(entries, 0);
            Arrays.fill(counts, 0);
            for (long[] t : kinds) {
                if (t != null) {
                    Arrays.fill(t, 0);
                }
            }
        }

        /**
         * Prepares a new or recycled state for a new thread: its clock is stopped until its first
         * runtime entry, and until its first resume its time outside regions is start-up. The sums
         * are kept.
         */
        void reuse() {
            depth = 0;
            last = -1;
            residual = Region.RESET_START_CHILD.ordinal();
            mode = MODE_UNTIL_RESUME;
            fresh = true;
            startParent = false;
            sitePending = false;
            siteTask = null;
            siteType = Y_NONE;
            taken = null;
            takeOpen = false;
            blockPath = false;
            decisionCode = 0;
            decisionReleased = false;
            decisionIndex = 0;
            waitBlocked = false;
            waitOpen = false;
            waitSeq = -1;
            waitType = Y_NONE;
            winStart = NONE;
            winProg = 0;
        }
    }

    /**
     * The states of a run: every state ever created, and the states of finished threads ready for
     * reuse. Both are lock-free queues.
     */
    static final class Pool {
        /** Every state ever created (never shrinks; states are recycled). */
        final ConcurrentLinkedQueue<ThreadState> all = new ConcurrentLinkedQueue<>();
        /** States of finished threads, ready for reuse. */
        final ConcurrentLinkedQueue<ThreadState> free = new ConcurrentLinkedQueue<>();

        /**
         * Returns a recycled state, or a new one, prepared for a new thread.
         *
         * @return the state
         */
        ThreadState acquire() {
            ThreadState s = free.poll();
            if (s == null) {
                s = new ThreadState();
                all.add(s);
            }
            s.reuse();
            return s;
        }

        /**
         * Returns a finished thread's state for reuse; its sums stay in the totals.
         *
         * @param s the state
         */
        void release(ThreadState s) {
            free.add(s);
        }

        /**
         * Adds up the region times, entries and counters of every state. The sums are exact only
         * when the other threads that wrote into their states since are parked or have ended
         * (their plain writes are then visible through the hand-off or the thread's end); the
         * checker calls it at the end of iteration 0 and after the run.
         *
         * @return {self, entries, counts}
         */
        long[][] totals() {
            long[] self = new long[NR];
            long[] entries = new long[NR];
            long[] counts = new long[NC];
            for (ThreadState s : all) {
                for (int i = 0; i < NR; i++) {
                    self[i] += s.self[i];
                    entries[i] += s.entries[i];
                }
                for (int i = 0; i < NC; i++) {
                    counts[i] += s.counts[i];
                }
            }
            return new long[][] {self, entries, counts};
        }

        /**
         * Adds up one kind table over every state.
         *
         * @param c the counter ordinal
         * @return the table, or {@code null} if no state has it
         */
        long[] kindTotals(int c) {
            long[] sum = null;
            for (ThreadState s : all) {
                long[] t = s.kinds[c];
                if (t == null) {
                    continue;
                }
                if (sum == null) {
                    sum = new long[t.length];
                } else if (sum.length < t.length) {
                    sum = Arrays.copyOf(sum, t.length);
                }
                for (int i = 0; i < t.length; i++) {
                    sum[i] += t[i];
                }
            }
            return sum;
        }
    }

    /**
     * The hand-off stamps and the decision classifier. Every site call notes its yielding task and
     * record type on the calling thread; when the call's scheduling step begins, under the
     * scheduler lock, the step takes a record of it with the next sequence number, and the step's
     * decision is classified by that record. The decision's stamp is published through volatile
     * fields and consumed by the wait that the decision ends.
     */
    static final class Handoff {
        /** One site call whose step began. */
        static final class Record {
            /** The yielding task, or {@code null}. */
            final Long task;
            /** The record type ({@link #Y_PAUSE}, {@link #Y_END} or {@link #Y_FIRST}). */
            final int type;
            /** Sequence number of the step. */
            final long seq;

            Record(Long task, int type, long seq) {
                this.task = task;
                this.type = type;
                this.seq = seq;
            }
        }

        /** Number of records so far. */
        final AtomicLong seq = new AtomicLong();
        /** Task of the last record, or {@code null} (the old "same" rule). */
        volatile Long yieldTask;
        /** Whether the next decision is the first of an iteration. */
        volatile boolean iterFirst;
        /** Clock value of the last decision not yet consumed by a resumed task, or NONE. */
        volatile long decisionStamp = NONE;
        /** The second-half region of that decision. */
        volatile int decisionRegion;
        /** Whether that decision was "same" by the old rule. */
        volatile boolean decisionOldSame;

        /** Forgets the stamps. */
        void reset() {
            yieldTask = null;
            iterFirst = false;
            decisionStamp = NONE;
        }

        /**
         * A thread calls a scheduler site: the call is counted, and its yielding task and record
         * type are noted for its step. The thread's clock keeps running.
         *
         * @param s the thread's state
         * @param task the yielding task, or {@code null}
         * @param type the record type
         */
        void site(ThreadState s, Long task, int type) {
            s.add(Counter.SITE_CALLS.ordinal(), 1);
            s.add(type == Y_PAUSE ? Counter.SITE_CALLS_PAUSE.ordinal()
                    : type == Y_END ? Counter.SITE_CALLS_END.ordinal()
                    : Counter.SITE_CALLS_FIRST.ordinal(), 1);
            s.sitePending = true;
            s.siteTask = task;
            s.siteType = type;
        }

        /**
         * The step of the thread's site call is skipped: counted by its reason; no record.
         *
         * @param s the thread's state
         * @param reason the skip reason
         */
        void skipped(ThreadState s, int reason) {
            s.add(Counter.STEP_SKIPS.ordinal(), 1);
            s.addKind(Counter.STEP_SKIPS.ordinal(), reason, 1);
            s.sitePending = false;
            s.siteTask = null;
        }

        /**
         * The step of the thread's site call begins, under the scheduler lock: the call's record
         * is taken with the next sequence number, and a pausing or first-yield record is the
         * thread's own for its next wait.
         *
         * @param s the thread's state
         */
        void stepBegin(ThreadState s) {
            s.add(Counter.STEPS.ordinal(), 1);
            Record r = null;
            if (s.sitePending) {
                long e;
                // One lock for the sequence number and the last yielding task.
                synchronized (this) {
                    e = seq.incrementAndGet();
                    yieldTask = s.siteTask;
                }
                r = new Record(s.siteTask, s.siteType, e);
                if (s.siteType == Y_PAUSE || s.siteType == Y_FIRST) {
                    s.waitSeq = e;
                    s.waitType = s.siteType;
                }
                s.sitePending = false;
                s.siteTask = null;
            }
            s.taken = r;
            s.takeOpen = true;
            s.blockPath = false;
            s.decisionCode = 0;
        }

        /**
         * Classifies a decision by the record of its step and the precedence of the kinds.
         *
         * @param r the record, or {@code null}
         * @param path the decision path
         * @param iter whether it is the first decision of the iteration
         * @param task the chosen task
         * @return the kind
         */
        static Kind classify(Record r, int path, boolean iter, Long task) {
            if (path == PATH_BLOCK) {
                return Kind.D_BLOCK;
            }
            if (path == PATH_STOP) {
                return Kind.D_STOP;
            }
            if (iter || r == null || r.task == null) {
                return Kind.D_ITER;
            }
            boolean self = task != null && task.equals(r.task);
            if (r.type == Y_FIRST) {
                return self ? Kind.D_FIRST_SELF : Kind.D_FIRST_OTHER;
            }
            if (r.type == Y_END) {
                return Kind.D_END;
            }
            return self ? Kind.D_SAME : Kind.D_CHANGE;
        }

        /**
         * A step decides: the deciding thread's clock stops, the decision is counted and
         * classified, and the second half starts.
         *
         * @param s the deciding thread's state
         * @param task the chosen task
         * @param path the decision path
         * @param now the clock value
         */
        void decided(ThreadState s, Long task, int path, long now) {
            s.stop(now);
            Record r = s.taken;
            s.taken = null;
            s.takeOpen = false;
            s.blockPath = false;
            boolean iter = iterFirst;
            iterFirst = false;
            Kind k = classify(r, path, iter, task);
            boolean self = r != null && task != null && task.equals(r.task);
            int y = r == null ? Y_NONE : r.type;
            int index = k.ordinal() * 8 + y * 2 + (self ? 1 : 0);
            s.add(Counter.DECISIONS.ordinal(), 1);
            s.add(k.counter.ordinal(), 1);
            s.addKind(Counter.DECISIONS.ordinal(), index, 1);
            s.decisionIndex = index;
            if (self) {
                if (k == Kind.D_ITER) {
                    s.add(Counter.D_ITER_SELF.ordinal(), 1);
                } else if (k == Kind.D_END) {
                    s.add(Counter.D_END_SELF.ordinal(), 1);
                } else if (k == Kind.D_STOP) {
                    s.add(Counter.D_STOP_SELF.ordinal(), 1);
                } else if (k == Kind.D_BLOCK) {
                    s.add(Counter.D_BLOCK_SELF.ordinal(), 1);
                }
            }
            boolean oldSame = task != null && task.equals(yieldTask);
            s.add(oldSame ? Counter.DECISIONS_SAME.ordinal() : Counter.DECISIONS_CHANGE.ordinal(), 1);
            if (oldSame) {
                s.addKind(Counter.DECISIONS_SAME.ordinal(), k.ordinal(), 1);
                if (!self) {
                    s.add(Counter.SAME_RULE_OLD_ONLY.ordinal(), 1);
                }
            } else if (self) {
                s.add(Counter.SAME_RULE_RECORD_ONLY.ordinal(), 1);
            }
            long code = CAUSE_DECISION;
            if (self && y == Y_PAUSE) {
                code |= MARK_SELF_PAUSE;
            } else if (self && y == Y_FIRST) {
                code |= MARK_SELF_FIRST;
            }
            long last = seq.get();
            if (r != null && r.seq != last) {
                s.add(Counter.DECISIONS_INTERFERED.ordinal(), 1);
            }
            if (r != null && r.task == null) {
                s.add(Counter.DECISIONS_NULL_RECORD.ordinal(), 1);
            }
            code |= last << MARK_SHIFT;
            s.decisionCode = code;
            s.decisionReleased = false;
            if (decisionStamp != NONE) {
                s.add(Counter.DECISION_STAMPS_OVERWRITTEN.ordinal(), 1);
            }
            decisionRegion = k.handoff.ordinal();
            decisionOldSame = oldSame;
            decisionStamp = now;
        }

        /**
         * A task's wait on its future returned (normally or by an exception): the wait is counted
         * under the cause its future was marked with. A decision-ended wait is charged the second
         * half, if its decision's stamp is pending, and its clock restarts; a wait ended by a
         * termination or with no mark restarts its clock too. A reset-ended wait is left to the
         * caller (the thread goes off the progress path).
         *
         * @param s the task's state
         * @param mark the future's mark, or {@code null}
         * @param done whether the future is complete
         * @param exceptional whether the future was completed exceptionally
         * @param now the clock value
         * @return whether the reset ended the wait
         */
        boolean waitEnded(ThreadState s, Long mark, boolean done, boolean exceptional, long now) {
            boolean blocked = s.waitBlocked;
            long ws = s.waitSeq;
            int wt = s.waitType;
            s.waitSeq = -1;
            s.waitBlocked = false;
            if (!done) {
                s.add(Counter.WAITS_INTERRUPTED.ordinal(), 1);
                s.resume(now);
                return false;
            }
            if (mark == null) {
                s.add(Counter.WAITS_UNATTRIBUTED.ordinal(), 1);
                s.resume(now);
                return false;
            }
            long code = mark;
            int cause = (int) (code & 3);
            if (cause == CAUSE_RESET) {
                s.add(Counter.RESET_ENDED_WAITS.ordinal(), 1);
                if (blocked) {
                    s.add(Counter.RESET_BLOCKED_WAITS.ordinal(), 1);
                }
                return true;
            }
            if (cause == CAUSE_TERMINATE) {
                s.add(Counter.TERMINATE_ENDED_WAITS.ordinal(), 1);
                if (blocked) {
                    s.add(Counter.TERMINATE_BLOCKED_WAITS.ordinal(), 1);
                }
                s.resume(now);
                return false;
            }
            s.add(Counter.RESUMES.ordinal(), 1);
            if (blocked) {
                s.add(Counter.BLOCKED_WAITS.ordinal(), 1);
            }
            if (exceptional) {
                s.add(Counter.RESUMES_EXCEPTIONAL.ordinal(), 1);
            }
            int flag = (code & MARK_SELF_PAUSE) != 0 ? Y_PAUSE
                    : (code & MARK_SELF_FIRST) != 0 ? Y_FIRST : Y_NONE;
            if (flag == Y_PAUSE) {
                s.add(Counter.WAITS_MARK_SELF_PAUSE.ordinal(), 1);
            } else if (flag == Y_FIRST) {
                s.add(Counter.WAITS_MARK_SELF_FIRST.ordinal(), 1);
            }
            int seqType = ws >= 0 && ws == code >>> MARK_SHIFT ? wt : Y_NONE;
            if (seqType == Y_PAUSE) {
                s.add(Counter.WAITS_SAME.ordinal(), 1);
            } else if (seqType == Y_FIRST) {
                s.add(Counter.WAITS_FIRST_SELF.ordinal(), 1);
            }
            if (seqType != flag) {
                if (seqType != Y_NONE) {
                    s.add(Counter.WAITS_SEQ_ONLY.ordinal(), 1);
                    s.addKind(Counter.WAITS_SEQ_ONLY.ordinal(), seqType, 1);
                }
                if (flag != Y_NONE) {
                    s.add(Counter.WAITS_RECORD_ONLY.ordinal(), 1);
                    s.addKind(Counter.WAITS_RECORD_ONLY.ordinal(), flag, 1);
                }
            }
            long d = decisionStamp;
            if (d != NONE) {
                int r = decisionRegion;
                boolean oldSame = decisionOldSame;
                decisionStamp = NONE;
                s.self[r] += now - d;
                s.entries[r]++;
                if (oldSame) {
                    s.add(Counter.HANDOFF_OLD_SAME_NS.ordinal(), now - d);
                    s.add(Counter.HANDOFF_OLD_SAME_N.ordinal(), 1);
                } else {
                    s.add(Counter.HANDOFF_OLD_CHANGE_NS.ordinal(), now - d);
                    s.add(Counter.HANDOFF_OLD_CHANGE_N.ordinal(), 1);
                }
            }
            s.resume(now);
            return false;
        }
    }

    /**
     * The pending thread start: the parent's park and the child's first runtime entry, whichever
     * comes second settles the start. Callers hold the object's monitor and read the clock inside
     * it, so the second caller's clock value is the larger one and each side writes only its own
     * state: the child its gap, the parent its overlap.
     */
    static final class StartPair {
        /** The parent of the pending start, or {@code null}. */
        ThreadState parent;
        /** Clock value of the parent's park, or {@link #NONE}. */
        long parkAt = NONE;
        /** Clock value of the child's first entry, or {@link #NONE}. */
        long entryAt = NONE;

        /**
         * A parent is about to start a thread.
         *
         * @param p the parent's state
         */
        void arm(ThreadState p) {
            if (parent != null) {
                parent.startParent = false;
                p.add(Counter.START_UNPAIRED.ordinal(), 1);
            }
            parent = p;
            parkAt = NONE;
            entryAt = NONE;
            p.startParent = true;
        }

        /**
         * The parent parks; its clock has been stopped at {@code now}. If the child entered
         * first, the overlap is taken off the parent's start region.
         *
         * @param p the parking thread's state
         * @param now the clock value
         */
        void parentParked(ThreadState p, long now) {
            p.startParent = false;
            if (parent != p) {
                return;
            }
            parkAt = now;
            if (entryAt != NONE) {
                long overlap = now - entryAt;
                p.self[Region.RESET_START_PARENT.ordinal()] -= overlap;
                p.add(Counter.START_OVERLAPS.ordinal(), 1);
                p.add(Counter.START_OVERLAP_NS.ordinal(), overlap);
                p.add(Counter.START_PAIRS.ordinal(), 1);
                parent = null;
            }
        }

        /**
         * A new thread enters the runtime for the first time: its clock starts. If the parent has
         * parked, the gap since then is charged to the child.
         *
         * @param c the new thread's state
         * @param now the clock value
         */
        void childEntered(ThreadState c, long now) {
            c.fresh = false;
            c.start(now);
            if (parent == null || entryAt != NONE) {
                c.add(Counter.CHILD_UNPAIRED.ordinal(), 1);
                return;
            }
            entryAt = now;
            if (parkAt != NONE) {
                c.self[Region.RESET_START_GAP.ordinal()] += now - parkAt;
                c.entries[Region.RESET_START_GAP.ordinal()]++;
                c.add(Counter.START_PAIRS.ordinal(), 1);
                parent = null;
            }
        }

        /** Forgets the pending start. */
        void reset() {
            if (parent != null) {
                parent.startParent = false;
            }
            parent = null;
            parkAt = NONE;
            entryAt = NONE;
        }
    }

    /**
     * Returns the current thread's state, taking a recycled one or creating one. Only called when
     * the profiler is on. A thread that went off the progress path at a reset has no state: its
     * runtime entry is stamped and {@code null} is returned, and the caller does nothing else.
     *
     * @return the state, or {@code null} for an off-path thread
     */
    private static ThreadState state() {
        ThreadState s = LOCAL.get();
        if (s == null) {
            long[] off = OFF.get();
            if (off != null) {
                long now = System.nanoTime();
                OFFPATH_NS.add(now - off[1]);
                off[1] = now;
                return null;
            }
            s = POOL.acquire();
            LOCAL.set(s);
        }
        return s;
    }

    /**
     * Takes the current thread off the progress path: its clock stops for good, its state is
     * given back (its sums stay in the totals), and its later runtime entries are only stamped.
     *
     * @param s the thread's state
     * @param now the clock value of the release
     * @param resetEnded whether the reset ended the thread's wait
     */
    private static void goOffPath(ThreadState s, long now, boolean resetEnded) {
        s.stop(now);
        s.add(Counter.OFFPATH_THREADS.ordinal(), 1);
        s.depth = 0;
        LOCAL.remove();
        POOL.release(s);
        OFF.set(new long[] {now, now});
        try {
            OffPathEvent event = new OffPathEvent();
            event.resetEnded = resetEnded;
            event.commit();
        } catch (Throwable e) {
            // a JVM without the jdk.jfr module: the event is lost, counted as a hook failure
            failed(e);
        }
    }

    /**
     * A thread leaves the progress path (a JFR event; recorded only when a recording enables it).
     * It names the thread in a recording, so that its later {@code jdk.ThreadEnd} gives its exit
     * time.
     */
    @jdk.jfr.Name("org.mpi_sws.jmc.OffPath")
    @jdk.jfr.Label("JMC thread off the progress path")
    @jdk.jfr.Enabled(false)
    @jdk.jfr.StackTrace(false)
    static final class OffPathEvent extends jdk.jfr.Event {
        /** Whether the reset ended the thread's wait (else a leftover thread's first entry). */
        @jdk.jfr.Label("Reset ended the wait")
        boolean resetEnded;
    }

    /**
     * Records a hook failure; never throws.
     *
     * @param e the failure
     */
    static synchronized void failed(Throwable e) {
        hookErrors++;
        if (firstHookError == null) {
            firstHookError = String.valueOf(e).replace('\t', ' ').replace('\n', ' ');
        }
    }

    /**
     * Names the kinds of a counter's kind table (for example the names of an enum).
     *
     * @param c the counter
     * @param names the kind names, by ordinal
     */
    public static void kindNames(Counter c, String[] names) {
        if (!ON) {
            return;
        }
        try {
            KIND_NAMES[c.ordinal()] = names;
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Opens a region on the current thread.
     *
     * @param r the region
     */
    public static void enter(Region r) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.enter(r.ordinal(), System.nanoTime());
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Closes a region on the current thread; call it in a {@code finally} block.
     *
     * @param r the region (the one opened by the matching {@link #enter(Region)})
     */
    public static void exit(Region r) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.exit(r.ordinal(), System.nanoTime());
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Increments a counter of the current thread.
     *
     * @param c the counter
     */
    public static void count(Counter c) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.add(c.ordinal(), 1);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Adds to a counter of the current thread.
     *
     * @param c the counter
     * @param n the amount
     */
    public static void add(Counter c, long n) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.add(c.ordinal(), n);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Increments a counter and the entry of its kind table.
     *
     * @param c the counter
     * @param kind the kind ordinal
     */
    public static void countKind(Counter c, int kind) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.add(c.ordinal(), 1);
                s.addKind(c.ordinal(), kind, 1);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks a call of a scheduler site by a pausing yield of the current task. Call it just before
     * the site's step and its checks.
     *
     * @param task the yielding task, or {@code null} if none is known
     */
    public static void sitePause(Long task) {
        site(task, Y_PAUSE);
    }

    /**
     * Marks a call of a scheduler site by a yield that does not pause the caller.
     *
     * @param task the yielding task, or {@code null} if none is known
     */
    public static void siteEnd(Long task) {
        site(task, Y_END);
    }

    /**
     * Marks a call of a scheduler site by a new task's first yield.
     *
     * @param task the new task
     */
    public static void siteFirst(Long task) {
        site(task, Y_FIRST);
    }

    /**
     * Marks a call of a scheduler site.
     *
     * @param task the yielding task, or {@code null}
     * @param type the record type
     */
    private static void site(Long task, int type) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                HANDOFF.site(s, task, type);
            } else {
                OFFPATH_ENABLES.increment();
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks that the step of the current thread's site call is skipped.
     *
     * @param reason {@link #SKIP_REENTRY}, {@link #SKIP_INTERRUPT}, {@link #SKIP_LEFTOVER}, {@link
     *     #SKIP_SHUTDOWN} or {@link #SKIP_FAILED}
     */
    public static void stepSkipped(int reason) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                HANDOFF.skipped(s, reason);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Marks the begin of the scheduling step of the current thread's site call, under the lock. */
    public static void stepBegin() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                HANDOFF.stepBegin(s);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks a scheduling decision of a step that is not a stop: stops the deciding thread's clock,
     * classifies the decision and starts the second half of a hand-off.
     *
     * @param task the chosen task
     */
    public static void decided(Long task) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                HANDOFF.decided(s, task, PATH_CHOICE, System.nanoTime());
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks, in a step, that the choice about to be applied is a block-execution choice: the stop
     * it takes at once is part of that decision.
     */
    public static void blockChoice() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.blockPath = true;
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks the decision of a stop in a step: the stop of a block-execution choice if {@link
     * #blockChoice()} was called in this step, else a stop of the step's stop-all branch.
     *
     * @param task the task to be stopped
     */
    public static void decidedStop(Long task) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                HANDOFF.decided(s, task, s.blockPath ? PATH_BLOCK : PATH_STOP, System.nanoTime());
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks the normal end of the scheduling call of a decision: a decision that completed no
     * future is counted.
     */
    public static void decisionDone() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null && s.decisionCode != 0) {
                if (!s.decisionReleased) {
                    s.add(Counter.DECISION_NOT_RELEASED.ordinal(), 1);
                    s.addKind(Counter.DECISION_NOT_RELEASED.ordinal(), s.decisionIndex, 1);
                }
                s.decisionCode = 0;
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks the end of a step by an exception: an open step without a decision, and an open
     * decision without a completion, are counted. The thread's clock is not changed.
     *
     * @param leftover whether the exception is the exit of a thread left over from an earlier
     *     iteration or check (not a failure of the scheduler)
     */
    public static void stepThrew(boolean leftover) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.add(Counter.STEPS_THREW.ordinal(), 1);
                s.addKind(Counter.STEPS_THREW.ordinal(), leftover ? 1 : 0, 1);
                if (s.takeOpen) {
                    s.add(Counter.STEPS_UNDECIDED.ordinal(), 1);
                    s.addKind(Counter.STEPS_UNDECIDED.ordinal(),
                            s.taken == null ? Y_NONE : s.taken.type, 1);
                    s.takeOpen = false;
                    s.taken = null;
                }
                if (s.decisionCode != 0) {
                    if (!s.decisionReleased) {
                        s.add(Counter.DECISION_THREW.ordinal(), 1);
                        s.addKind(Counter.DECISION_THREW.ordinal(), s.decisionIndex, 1);
                    }
                    s.decisionCode = 0;
                }
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks a step that ended without a decision ({@code nextTask} gave no choice in all its
     * tries). The thread's clock is not changed.
     */
    public static void stepIdle() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.add(Counter.SCHED_IDLE.ordinal(), 1);
                s.addKind(Counter.SCHED_IDLE.ordinal(), s.taken == null ? Y_NONE : s.taken.type, 1);
                s.takeOpen = false;
                s.taken = null;
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks a completer's intent to complete a task's future: the future is marked with the
     * cause (a decision's mark carries its classification), unless another completer marked it
     * first. Call it just before the completion, with the result passed to {@link
     * #released(CompletableFuture, int, boolean, boolean)}.
     *
     * @param future the future
     * @param cause {@link #CAUSE_DECISION}, {@link #CAUSE_RESET} or {@link #CAUSE_TERMINATE}
     * @return whether this completer holds the future's mark
     */
    public static boolean releasing(CompletableFuture<?> future, int cause) {
        if (!ON) {
            return false;
        }
        try {
            long code = cause;
            if (cause == CAUSE_DECISION) {
                ThreadState s = state();
                if (s != null && s.decisionCode != 0 && !s.decisionReleased) {
                    code = s.decisionCode;
                }
            }
            return MARKS.putIfAbsent(future, code) == null;
        } catch (RuntimeException e) {
            failed(e);
            return false;
        }
    }

    /**
     * Marks the end of a completion: a completion that returned true is counted under its cause;
     * a completer that held the mark but did not complete the future removes its mark.
     *
     * @param future the future
     * @param cause the cause given to {@link #releasing(CompletableFuture, int)}
     * @param own what {@link #releasing(CompletableFuture, int)} returned
     * @param done what the completion returned
     */
    public static void released(CompletableFuture<?> future, int cause, boolean own, boolean done) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (!done) {
                if (own) {
                    MARKS.remove(future);
                }
                return;
            }
            if (s == null) {
                OFFPATH_COMPLETIONS.increment();
                return;
            }
            if (!own) {
                s.add(Counter.MARK_CONFLICTS.ordinal(), 1);
                s.addKind(Counter.MARK_CONFLICTS.ordinal(), cause, 1);
            }
            if (cause == CAUSE_DECISION) {
                if (s.decisionCode == 0 || s.decisionReleased) {
                    s.add(Counter.RELEASES_OUTSIDE_DECISION.ordinal(), 1);
                } else {
                    s.decisionReleased = true;
                    s.add(Counter.DECISION_RELEASES.ordinal(), 1);
                    s.addKind(Counter.DECISION_RELEASES.ordinal(), s.decisionIndex, 1);
                }
            } else if (cause == CAUSE_RESET) {
                s.add(Counter.RESET_RELEASES.ordinal(), 1);
                resetUncounted.incrementAndGet();
            } else {
                s.add(Counter.TERMINATE_RELEASES.ordinal(), 1);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks the current task's wait on its future: stops its clock and notes whether the future
     * was complete. The wait of a parent that is starting a thread also settles or half-settles
     * the thread start.
     *
     * @param future the future the task waits on
     */
    public static void parkBegin(CompletableFuture<?> future) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null) {
                return;
            }
            s.waitBlocked = !future.isDone();
            s.waitOpen = true;
            if (s.startParent) {
                synchronized (START) {
                    long now = System.nanoTime();
                    s.stop(now);
                    START.parentParked(s, now);
                }
            } else {
                s.stop(System.nanoTime());
            }
            s.add(Counter.PARKS.ordinal(), 1);
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks the current task's return from its wait (normally or by an exception): counts the
     * wait under the cause its future was marked with, charges the second half of the hand-off
     * if a decision ended it, and restarts the task's clock; if the reset ended it, the thread
     * goes off the progress path.
     *
     * @param future the future the task waited on
     */
    public static void resumed(CompletableFuture<?> future) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null) {
                return;
            }
            long now = System.nanoTime();
            boolean done = future.isDone();
            // Read before the mark is taken: the next run clears the marks before it changes this.
            AtomicLong uncounted = resetUncounted;
            Long mark = done ? MARKS.remove(future) : null;
            boolean reset = HANDOFF.waitEnded(s, mark, done, done && future.isCompletedExceptionally(), now);
            s.waitOpen = false;
            if (reset) {
                goOffPath(s, now, true);
                uncounted.decrementAndGet();
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Marks a wait that found no future of its task. */
    public static void waitWithoutFuture() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null) {
                return;
            }
            s.add(Counter.WAITS_NO_FUTURE.ordinal(), 1);
            if (s.waitSeq >= 0) {
                s.add(Counter.WAITS_NO_FUTURE_AFTER_ENABLE.ordinal(), 1);
                s.waitSeq = -1;
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Charges the current thread's time outside regions to the parent side of a thread start
     * until its next resume, and arms the thread start (a parent about to start a thread).
     */
    public static void startupUntilResume() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null) {
                return;
            }
            synchronized (START) {
                s.residual(Region.RESET_START_PARENT.ordinal(), MODE_UNTIL_RESUME,
                        System.nanoTime());
                START.arm(s);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Charges the current thread's time outside regions to thread join until its next runtime
     * entry (a parent waiting for a thread to end).
     */
    public static void teardownUntilEntry() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                s.residual(Region.RESET_JOIN.ordinal(), MODE_UNTIL_ENTRY, System.nanoTime());
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks an entry of the current thread into the runtime from program code. A new thread's
     * first entry starts its clock and settles or half-settles the pending thread start, unless
     * its iteration is already over (then it is counted and goes off the progress path); a thread
     * that waited for a join goes back to program code.
     */
    public static void runtimeEntry() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null) {
                return;
            }
            if (s.fresh) {
                if (Generation.isLeftover()) {
                    long now = System.nanoTime();
                    s.fresh = false;
                    s.add(Counter.CROSSED_UNPARKED.ordinal(), 1);
                    goOffPath(s, now, false);
                    return;
                }
                synchronized (START) {
                    START.childEntered(s, System.nanoTime());
                }
            } else if (s.mode == MODE_UNTIL_ENTRY) {
                s.residual(Region.PROG.ordinal(), MODE_PROG, System.nanoTime());
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Marks a new task's first turn: the thread's start-up lasts until its next resume. */
    public static void threadStart() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null) {
                return;
            }
            s.add(Counter.THREAD_STARTS.ordinal(), 1);
            s.residual(Region.RESET_START_CHILD.ordinal(), MODE_UNTIL_RESUME, System.nanoTime());
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Marks the end of the current thread: its state is kept and recycled for a new thread. */
    public static void threadDone() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = LOCAL.get();
            if (s != null && s.depth == 0) {
                s.stop(System.nanoTime());
                LOCAL.remove();
                POOL.release(s);
            } else if (s == null && OFF.get() != null) {
                state();
                OFF.remove();
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Marks the start of an iteration: its first decision is of kind {@code D_ITER}. */
    public static void iterationBegin() {
        if (!ON) {
            return;
        }
        try {
            HANDOFF.iterFirst = true;
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Marks the reset of the task manager: a thread start still pending is counted and dropped. */
    public static void startsAtReset() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            synchronized (START) {
                if (START.parent != null) {
                    if (s != null) {
                        s.add(Counter.STARTS_PENDING_AT_RESET.ordinal(), 1);
                    }
                    START.reset();
                }
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Opens the current thread's first-start window: from the end of {@code initIteration} to the
     * first new task of the iteration.
     */
    public static void firstStartOpen() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null) {
                return;
            }
            long now = System.nanoTime();
            if (s.winStart != NONE) {
                s.add(Counter.FIRST_START_UNCLOSED.ordinal(), 1);
            }
            s.charge(now);
            if (s.last >= 0) {
                s.last = now;
            }
            s.winStart = now;
            s.winProg = s.self[Region.PROG.ordinal()];
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /** Closes the current thread's first-start window, if one is open, at a new task. */
    public static void firstStartClose() {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s == null || s.winStart == NONE) {
                return;
            }
            long now = System.nanoTime();
            s.charge(now);
            if (s.last >= 0) {
                s.last = now;
            }
            s.add(Counter.FIRST_START_WINDOWS.ordinal(), 1);
            s.add(Counter.FIRST_START_PROG_NS.ordinal(), s.self[Region.PROG.ordinal()] - s.winProg);
            s.add(Counter.FIRST_START_WALL_NS.ordinal(), now - s.winStart);
            s.winStart = NONE;
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Pending end state of the current iteration, set by the strategy on the checker thread and
     * committed by the checker if the iteration started. Held per thread.
     */
    private static final ThreadLocal<long[]> PENDING = ON ? new ThreadLocal<>() : null;

    /**
     * Records the graph size retained at the start of the current iteration.
     *
     * @param events the number of graph events
     */
    public static void iterationRetained(long events) {
        if (!ON) {
            return;
        }
        try {
            pending()[0] = events;
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Records the end state of the current iteration's graph.
     *
     * @param events the number of graph events at the end
     * @param blocked whether the graph is blocked
     */
    public static void iterationEnded(long events, boolean blocked) {
        if (!ON) {
            return;
        }
        try {
            long[] p = pending();
            p[1] = events;
            p[2] = blocked ? 2 : 1;
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Commits or discards the pending iteration state.
     *
     * @param started whether the iteration started
     */
    public static void iterationCommit(boolean started) {
        if (!ON) {
            return;
        }
        try {
            ThreadState s = state();
            if (s != null) {
                commit(s, pending(), started);
            }
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Commits a pending iteration state {retained, end events, end kind} into a state and clears
     * it.
     *
     * @param s the state
     * @param p the pending iteration state
     * @param started whether the iteration started
     */
    static void commit(ThreadState s, long[] p, boolean started) {
        if (started) {
            s.add(Counter.EV_RETAINED.ordinal(), p[0]);
            if (p[2] == 1) {
                s.add(Counter.ITER_COMPLETE.ordinal(), 1);
                s.add(Counter.EV_END_COMPLETE.ordinal(), p[1]);
            } else if (p[2] == 2) {
                s.add(Counter.ITER_BLOCKED.ordinal(), 1);
                s.add(Counter.EV_END_BLOCKED.ordinal(), p[1]);
            } else {
                s.add(Counter.ITER_UNREPORTED.ordinal(), 1);
            }
        }
        Arrays.fill(p, 0);
    }

    /**
     * Returns the current thread's pending iteration state.
     *
     * @return the array {retained, end events, end kind}
     */
    private static long[] pending() {
        long[] p = PENDING.get();
        if (p == null) {
            p = new long[3];
            PENDING.set(p);
        }
        return p;
    }

    /** Starts a run: zeroes every state and records the JVM's allocation and GC totals. */
    public static void begin() {
        if (!ON) {
            return;
        }
        try {
            for (ThreadState s : POOL.all) {
                s.clear();
            }
            cutNanos = 0;
            cutTotals = null;
            jvmBegin = jvmTotals();
            jvmCut = null;
            HANDOFF.reset();
            synchronized (START) {
                START.reset();
            }
            MARKS.clear();
            OFFPATH_NS.reset();
            OFFPATH_ENABLES.reset();
            OFFPATH_COMPLETIONS.reset();
            resetUncounted = new AtomicLong();
            offpathCut = 0;
            beginNanos = System.nanoTime();
            ThreadState s = state();
            s.residual = Region.PROG.ordinal();
            s.mode = MODE_PROG;
            s.fresh = false;
            s.last = beginNanos;
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Marks the end of iteration 0: the totals at this point are the start-up share (class loading
     * and instrumentation of the program happen in it), reported apart.
     */
    public static void cut() {
        if (!ON || cutTotals != null) {
            return;
        }
        try {
            long now = System.nanoTime();
            ThreadState s = state();
            s.charge(now);
            if (s.last >= 0) {
                s.last = now;
            }
            cutTotals = POOL.totals();
            offpathCut = OFFPATH_NS.sum();
            jvmCut = jvmTotals();
            cutNanos = now;
        } catch (RuntimeException e) {
            failed(e);
        }
    }

    /**
     * Waits until the threads that a reset woke have counted the end of their wait; those of the
     * last reset do it while the run ends, and the block would miss it. Not for ever: a completed
     * future need not have a waiter.
     *
     * @param start the clock value at the end of the run
     */
    private static void awaitLastWaits(long start) {
        while (resetUncounted.get() > 0 && System.nanoTime() - start < LAST_WAITS_NANOS) {
            LockSupport.parkNanos(100_000L);
        }
    }

    /**
     * Ends a run: stops the current thread's clock, adds up all states and prints the result block
     * to standard output and to a file ({@value #OUT_PROPERTY}, else {@code
     * <reportDir>/jmc-regions.tsv}). Never throws: a failure while the block is built is a row of
     * the block ({@code meta profiler_error}), and a failure to write it is printed to standard
     * error.
     *
     * @param reportDir the report directory of the run
     */
    public static void end(String reportDir) {
        if (!ON) {
            return;
        }
        List<String> lines = new ArrayList<>();
        lines.add("# jmc-regions begin");
        lines.add("# columns: kind, name, value of the whole run, value after iteration 0 (the cut)");
        long now = System.nanoTime();
        long[] offpathEnd = new long[1];
        long[][] jvmEnd = new long[1][];
        guarded(lines, () -> {
            // before the wait below, which is not part of the run
            state().stop(now);
            offpathEnd[0] = OFFPATH_NS.sum();
            jvmEnd[0] = jvmTotals();
        });
        guarded(lines, () -> {
            awaitLastWaits(now);
            long[][] t = POOL.totals();
            long cutAt = cutNanos != 0 ? cutNanos : beginNanos;
            long pending = START.parent != null ? 1 : 0;
            t[2][Counter.START_UNPAIRED.ordinal()] += pending;
            lines.addAll(coreRows(now - beginNanos, now - cutAt, t, cutTotals));
            for (Counter c : Counter.values()) {
                long[] k = POOL.kindTotals(c.ordinal());
                if (k == null) {
                    continue;
                }
                String[] names = KIND_NAMES[c.ordinal()];
                for (int j = 0; j < k.length; j++) {
                    if (k[j] != 0) {
                        String n = names != null && j < names.length ? names[j] : Integer.toString(j);
                        lines.add("kind\t" + c.name() + ":" + n + "\t" + k[j]);
                    }
                }
            }
        });
        guarded(lines, () -> {
            long off = offpathEnd[0];
            lines.add(row("meta", "offpath_ns", off, off - offpathCut));
            long[] left = new long[6];
            for (Long m : MARKS.values()) {
                left[(int) (m & 3)]++;
                if ((m & 3) == CAUSE_DECISION && (m & MARK_SELF_PAUSE) != 0) {
                    left[4]++;
                }
                if ((m & 3) == CAUSE_DECISION && (m & MARK_SELF_FIRST) != 0) {
                    left[5]++;
                }
            }
            lines.add(row("meta", "marks_left_decision", left[CAUSE_DECISION], left[CAUSE_DECISION]));
            lines.add(row("meta", "marks_left_decision_self_pause", left[4], left[4]));
            lines.add(row("meta", "marks_left_decision_self_first", left[5], left[5]));
            lines.add(row("meta", "marks_left_reset", left[CAUSE_RESET], left[CAUSE_RESET]));
            lines.add(row("meta", "marks_left_terminate", left[CAUSE_TERMINATE],
                    left[CAUSE_TERMINATE]));
            long dp = HANDOFF.decisionStamp != NONE ? 1 : 0;
            lines.add(row("meta", "decision_stamp_pending", dp, dp));
            long oe = OFFPATH_ENABLES.sum();
            lines.add(row("meta", "offpath_enables", oe, oe));
            long oc = OFFPATH_COMPLETIONS.sum();
            lines.add(row("meta", "offpath_completions", oc, oc));
            long open = 0;
            long steps = 0;
            long sites = 0;
            long waits = 0;
            for (ThreadState st : POOL.all) {
                open += st.decisionCode != 0 ? 1 : 0;
                steps += st.takeOpen ? 1 : 0;
                sites += st.sitePending ? 1 : 0;
                waits += st.waitOpen ? 1 : 0;
            }
            lines.add(row("meta", "waits_open", waits, waits));
            lines.add(row("meta", "decisions_open", open, open));
            lines.add(row("meta", "steps_open", steps, steps));
            lines.add(row("meta", "sites_open", sites, sites));
        });
        guarded(lines, () -> {
            String[] jvmNames = {"jvm_allocated_bytes", "jvm_gc_count", "jvm_gc_ms"};
            long[] jc = jvmCut != null ? jvmCut : jvmBegin;
            for (int i = 0; i < jvmNames.length; i++) {
                lines.add(row("meta", jvmNames[i], jvmEnd[0][i] - jvmBegin[i], jvmEnd[0][i] - jc[i]));
            }
        });
        guarded(lines, () -> {
            lines.add(row("meta", "thread_states", POOL.all.size(), POOL.all.size()));
            long[] cal = calibrate();
            lines.add(row("meta", "calib_enter_exit_pair_ns_x1000", cal[0], cal[0]));
            lines.add(row("meta", "calib_nanotime_ns_x1000", cal[1], cal[1]));
            lines.add(row("meta", "vm_hwm_kb", vmHwmKb(), vmHwmKb()));
        });
        guarded(lines, () -> lines.add("meta\tjvm_args\t" + String.join(" ",
                ManagementFactory.getRuntimeMXBean().getInputArguments()).replace('\t', ' ')));
        guarded(lines, () -> lines.add("meta\tlog_level\t" + rootLogLevel()));
        synchronized (RegionProfiler.class) {
            lines.add(row("meta", "profiler_hook_errors", hookErrors, hookErrors));
            if (firstHookError != null) {
                lines.add("meta\tprofiler_first_hook_error\t" + firstHookError);
            }
        }
        lines.add("# jmc-regions end");
        String block = String.join("\n", lines) + "\n";
        System.out.print(block);
        String err = writeBlock(block, reportDir, System.getProperty(OUT_PROPERTY));
        if (err != null) {
            System.err.println("jmc-regions: " + err);
        }
    }

    /**
     * Runs one part of the result block; a failure becomes a {@code meta profiler_error} row.
     *
     * @param lines the block's lines
     * @param part the part
     */
    static void guarded(List<String> lines, Runnable part) {
        try {
            part.run();
        } catch (RuntimeException | LinkageError e) {
            lines.add("meta\tprofiler_error\t"
                    + String.valueOf(e).replace('\t', ' ').replace('\n', ' '));
        }
    }

    /**
     * Writes the result block to the named file, else to {@code <reportDir>/jmc-regions.tsv}.
     * Never throws.
     *
     * @param block the block
     * @param reportDir the report directory, may be {@code null}
     * @param out the file name of {@value #OUT_PROPERTY}, may be {@code null}
     * @return {@code null} on success, else what went wrong
     */
    static String writeBlock(String block, String reportDir, String out) {
        Path file = null;
        try {
            file = out != null && !out.isBlank()
                    ? Paths.get(out) : Paths.get(reportDir, "jmc-regions.tsv");
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, block, StandardCharsets.UTF_8);
            return null;
        } catch (IOException | RuntimeException e) {
            return "cannot write " + file + ": " + e;
        }
    }

    /**
     * Builds the rows of the block that follow from the totals: wall, region sum and residual,
     * then per region its self time and entries, then the counters; each with the value of the
     * whole run and the value after the cut (totals minus the totals at the cut).
     *
     * @param wall the run's wall time
     * @param wallAfterCut the wall time after the cut
     * @param t the totals {self, entries, counts} at the end
     * @param cut the totals at the cut, or {@code null} if there was none (then nothing is
     *     subtracted)
     * @return the rows
     */
    static List<String> coreRows(long wall, long wallAfterCut, long[][] t, long[][] cut) {
        long[] cs = cut != null ? cut[0] : new long[NR];
        long[] ce = cut != null ? cut[1] : new long[NR];
        long[] cc = cut != null ? cut[2] : new long[NC];
        List<String> lines = new ArrayList<>();
        lines.add(row("meta", "wall_ns", wall, wallAfterCut));
        long sumAll = 0;
        long sumCut = 0;
        for (Region r : Region.values()) {
            sumAll += t[0][r.ordinal()];
            sumCut += t[0][r.ordinal()] - cs[r.ordinal()];
        }
        lines.add(row("meta", "regions_sum_ns", sumAll, sumCut));
        lines.add(row("meta", "R-other_ns", wall - sumAll, wallAfterCut - sumCut));
        for (Region r : Region.values()) {
            int i = r.ordinal();
            lines.add(row("region", r.label(), t[0][i], t[0][i] - cs[i]));
            lines.add(row("entries", r.label(), t[1][i], t[1][i] - ce[i]));
        }
        for (Counter c : Counter.values()) {
            int i = c.ordinal();
            lines.add(row("counter", c.name(), t[2][i], t[2][i] - cc[i]));
        }
        return lines;
    }

    /**
     * Formats one row of the result block.
     *
     * @param kind the row kind
     * @param name the row name
     * @param all the value of the whole run
     * @param afterCut the value after iteration 0
     * @return the row
     */
    private static String row(String kind, String name, long all, long afterCut) {
        return kind + "\t" + name + "\t" + all + "\t" + afterCut;
    }

    /**
     * Returns the number of states created so far (for tests).
     *
     * @return the number of states
     */
    static int stateCount() {
        return POOL == null ? 0 : POOL.all.size();
    }

    /**
     * Measures, on a state of its own, the cost of an enter/exit pair and of one clock read.
     *
     * @return {pair cost, clock cost}, in thousandths of a nanosecond
     */
    private static long[] calibrate() {
        ThreadState s = new ThreadState();
        s.last = System.nanoTime();
        int n = 1_000_000;
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            s.enter(Region.DIAG.ordinal(), System.nanoTime());
            s.exit(Region.DIAG.ordinal(), System.nanoTime());
        }
        long t1 = System.nanoTime();
        long acc = 0;
        for (int i = 0; i < n; i++) {
            acc += System.nanoTime();
        }
        long t2 = System.nanoTime();
        if (acc == 42) {
            System.out.print("");
        }
        return new long[] {(t1 - t0) * 1000 / n, (t2 - t1) * 1000 / n};
    }

    /**
     * Returns the JVM's allocated bytes (all threads, since start), GC count and GC time.
     *
     * @return {bytes or -1, count, milliseconds}
     */
    private static long[] jvmTotals() {
        long bytes = -1;
        java.lang.management.ThreadMXBean tb = ManagementFactory.getThreadMXBean();
        if (tb instanceof com.sun.management.ThreadMXBean) {
            try {
                bytes = ((com.sun.management.ThreadMXBean) tb).getTotalThreadAllocatedBytes();
            } catch (UnsupportedOperationException e) {
                bytes = -1;
            }
        }
        long count = 0;
        long ms = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans()) {
            count += Math.max(0, gc.getCollectionCount());
            ms += Math.max(0, gc.getCollectionTime());
        }
        return new long[] {bytes, count, ms};
    }

    /**
     * Returns the peak resident set size of the process from {@code /proc/self/status}.
     *
     * @return kilobytes, or -1 if unknown
     */
    private static long vmHwmKb() {
        try {
            for (String l : Files.readAllLines(Paths.get("/proc/self/status"))) {
                if (l.startsWith("VmHWM:")) {
                    return Long.parseLong(l.replaceAll("[^0-9]", ""));
                }
            }
        } catch (IOException | RuntimeException e) {
            return -1;
        }
        return -1;
    }

    /**
     * Returns the active root log level.
     *
     * @return the level's name
     */
    private static String rootLogLevel() {
        return String.valueOf(org.apache.logging.log4j.LogManager.getRootLogger().getLevel());
    }
}
