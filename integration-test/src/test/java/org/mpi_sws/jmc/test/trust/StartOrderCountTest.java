package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;
import org.mpi_sws.jmc.test.trust.StartOrderCountProgram.Execution;

/**
 * Trust executes every execution of a program in which a thread starts another one and goes on with
 * an access to a location that the started thread or a third one also accesses. When such an
 * execution is replayed, the start of the thread must be replayed before the next event of its
 * starter, as the runtime reports them in this order; with the two swapped, the location of the
 * field is taken for the location of the thread events, and a later write of the field is not
 * ordered against the other writes of the field, so executions are missed without an error.
 *
 * <p>An execution is a choice of the write each read reads from and of the order of the writes of
 * each location, possible under sequential consistency; with a lock, also of the order of its
 * critical sections. The order in which threads are started is not part of it. The numbers and the
 * outcomes below are derived by hand. {@code W5} is the write of 5, {@code init} the initial value
 * 0. A final read after the joins has one possible source, the last write, and adds no execution.
 *
 * <p>Two executions can have the same outcome. Each execution therefore also has a signature, which
 * says exactly what the execution is: {@code a=W5; W5 W W6; main T} is the execution in which the
 * read of a reads W5, the writes of the location are ordered W5, W, W6, and the critical section of
 * main comes before that of T. A row requires every signature exactly once.
 *
 * <p>The rows pin the policy: which of the executions is reached by a replay that can go wrong
 * depends on it. Without a policy in the row it is FIFO. For the same reason the rows in which main
 * constructs several threads name the task ids, which the runtime gives at the construction of a
 * thread. FIFO runs the task that was started first; in these rows the threads that access {@code
 * x} are started in the order of their ids.
 *
 * <p>In the rows in which other threads than main construct threads, the runtime can give a thread
 * another id in the replay than in the run that led to it. A replay that takes one thread for
 * another can lose or repeat an execution, or not end; whether it does depends on the policy, so
 * these rows run under all three.
 *
 * <p>Each row prints what the checker did before it compares anything, on a line that starts with
 * {@code OBSERVED}.
 */
@JmcIgnoreInstrumentation
public class StartOrderCountTest {

    /** A number of iterations that the exploration of these programs never reaches. */
    private static final int CAP = 1000;

    /** The time after which a check that has not ended fails its row. */
    private static final Duration LIMIT = Duration.ofSeconds(120);

    /** The seed of the RANDOM policy; the other policies do not use it. */
    private static final long SEED = 1L;

    /** The executions of {@link #starterWritesTwice}. */
    private static final Execution[] SIX_OF_ONE_STARTER = {
        execution("0,6", "a=init; W W5 W6"),
        execution("0,6", "a=init; W5 W W6"),
        execution("0,10", "a=init; W5 W6 W"),
        execution("5,6", "a=W5; W5 W W6"),
        execution("5,15", "a=W5; W5 W6 W"),
        execution("6,16", "a=W6; W5 W6 W"),
    };

    /** The executions of {@link #starterReadsTwice}. */
    private static final Execution[] TWO_READS_TWO_WRITES = {
        execution("0,0", "a=init, b=init; W1 W2"),
        execution("0,1", "a=init, b=W1; W1 W2"),
        execution("0,2", "a=init, b=W2; W1 W2"),
        execution("1,1", "a=W1, b=W1; W1 W2"),
        execution("1,2", "a=W1, b=W2; W1 W2"),
        execution("2,2", "a=W2, b=W2; W1 W2"),
    };

    /** One read and one write that nothing orders: r reads init or W1. */
    private static final Execution[] ONE_READ_ONE_WRITE = {
        execution("0", "r=init; W1"),
        execution("1", "r=W1; W1"),
    };

    /** One read and two writes, all by different threads and unordered. */
    private static final Execution[] ONE_READ_TWO_WRITES = {
        execution("0,2", "a=init; W1 W2"),
        execution("1,2", "a=W1; W1 W2"),
        execution("2,2", "a=W2; W1 W2"),
        execution("0,1", "a=init; W2 W1"),
        execution("2,1", "a=W2; W2 W1"),
        execution("1,1", "a=W1; W2 W1"),
    };

    /** The executions of {@link #lockAfterStart}. */
    private static final Execution[] SECTION_AFTER_WRITE = {
        execution("0", "a=init; W1; main T"),
        execution("1", "a=W1; W1; main T"),
        execution("1", "a=W1; W1; T main"),
    };

    /** The executions of {@link #lockedWriteAfterStart}. */
    private static final Execution[] WRITE_IN_SECTION = {
        execution("0", "r=init; W1; A S"),
        execution("1", "r=W1; W1; S A"),
    };

    /** The executions of {@link #accessBetweenConstructionAndStartFifo}. */
    private static final Execution[] ACCESS_BEFORE_START = {
        execution("0,1,2", "a=init, b=W1; W1 W2"),
        execution("0,2,2", "a=init, b=W2; W1 W2"),
        execution("1,1,2", "a=W1, b=W1; W1 W2"),
        execution("1,2,2", "a=W1, b=W2; W1 W2"),
        execution("0,1,1", "a=init, b=W1; W2 W1"),
    };

    /** The executions of {@link #startedThreadStartsAnotherFifo}. */
    private static final Execution[] TWO_CHAINS = {
        execution("0,0,2", "a=init, b=init; W1 W2"),
        execution("0,1,2", "a=init, b=W1; W1 W2"),
        execution("1,0,2", "a=W1, b=init; W1 W2"),
        execution("1,1,2", "a=W1, b=W1; W1 W2"),
        execution("2,0,2", "a=W2, b=init; W1 W2"),
        execution("2,1,2", "a=W2, b=W1; W1 W2"),
        execution("0,0,1", "a=init, b=init; W2 W1"),
        execution("2,0,1", "a=W2, b=init; W2 W1"),
        execution("1,0,1", "a=W1, b=init; W2 W1"),
    };

    /** The executions of {@link #mainWritesAfterTwoStartsFifo}. */
    private static final Execution[] TWO_LOCATIONS = {
        execution("0,0", "a=init, b=init"),
        execution("0,1", "a=init, b=Wx"),
        execution("1,0", "a=Wy, b=init"),
        execution("1,1", "a=Wy, b=Wx"),
    };

    /** The executions of {@link #lockedBeforeTheOtherStartFifo}. */
    private static final Execution[] MAIN_OR_T1_FIRST = {
        execution("0", "a=init; W1; main T1"),
        execution("1", "a=W1; W1; T1 main"),
    };

    /** An expected execution. */
    private static Execution execution(String outcome, String signature) {
        return new Execution(outcome, signature);
    }

    /**
     * Checks the program with trust and compares its executions with the expected ones. A check
     * that ends with an error or does not end in time fails the row; the line printed then counts
     * the executions that had completed.
     *
     * <p>The set of signatures shows which execution is missing, and their list which one is
     * repeated; an execution repeated in place of a missing one fails both.
     *
     * @param name the row's name
     * @param program the program, returning its outcome and its signature
     * @param expected the executions, one entry for each
     */
    private static void check(
            String name,
            Function<StartOrderCountProgram, Execution> program,
            Execution... expected)
            throws Exception {
        check(name, TrustStrategy.SchedulingPolicy.FIFO, program, expected);
    }

    /**
     * As {@link #check(String, Function, Execution...)}, under the given policy.
     *
     * @param name the row's name
     * @param policy the policy that picks the next task when no replay decides it
     * @param program the program, returning its outcome and its signature
     * @param expected the executions, one entry for each
     */
    private static void check(
            String name,
            TrustStrategy.SchedulingPolicy policy,
            Function<StartOrderCountProgram, Execution> program,
            Execution... expected)
            throws Exception {
        List<Execution> executions = Collections.synchronizedList(new ArrayList<>());
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("trust")
                        .schedulingPolicy(policy)
                        .seed(SEED)
                        .numIterations(CAP)
                        .reportPath(Files.createTempDirectory("jmc-start-order").toString())
                        .debug(false)
                        .build();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        name, () -> executions.add(program.apply(new StartOrderCountProgram())));
        JmcModelCheckerReport completed = null;
        Throwable error = null;
        try {
            completed =
                    assertTimeoutPreemptively(
                            LIMIT,
                            () -> {
                                return new JmcModelChecker(config).check(target);
                            });
        } catch (Throwable e) {
            error = e;
        }
        List<Execution> completedRuns;
        synchronized (executions) {
            completedRuns = new ArrayList<>(executions);
        }
        List<Execution> wantedRuns = List.of(expected);
        List<String> wanted = sorted(wantedRuns, Execution::outcome);
        List<String> seen = sorted(completedRuns, Execution::outcome);
        List<String> wantedSignatures = sorted(wantedRuns, Execution::signature);
        List<String> signatures = sorted(completedRuns, Execution::signature);
        System.out.println(
                "OBSERVED "
                        + name
                        + ": executions="
                        + (completed == null ? seen.size() : completed.getTotalIterations())
                        + " outcomes="
                        + seen
                        + " signatures="
                        + signatures
                        + " error="
                        + (error == null ? "none" : error.toString().replace('\n', ' ')));
        if (error != null) {
            throw new AssertionError(name + ": the check did not complete: " + error, error);
        }
        JmcModelCheckerReport report = completed;
        assertAll(
                name,
                () -> assertEquals(new TreeSet<>(wanted), new TreeSet<>(seen), "outcomes"),
                () -> assertEquals(wanted, seen, "outcomes, one per execution"),
                () ->
                        assertEquals(
                                new TreeSet<>(wantedSignatures),
                                new TreeSet<>(signatures),
                                "signatures"),
                () -> assertEquals(wantedSignatures, signatures, "signatures, each exactly once"),
                () ->
                        assertEquals(
                                sorted(wantedRuns, Execution::toString),
                                sorted(completedRuns, Execution::toString),
                                "each signature with its outcome"),
                () -> assertEquals(expected.length, report.getTotalIterations(), "executions"),
                () -> assertEquals(0, report.getBlockedIterations(), "blocked executions"));
    }

    /** One property of every execution, sorted, with repetitions. */
    private static List<String> sorted(
            List<Execution> executions, Function<Execution, String> property) {
        List<String> values = new ArrayList<>();
        for (Execution e : executions) {
            values.add(property.apply(e));
        }
        Collections.sort(values);
        return values;
    }

    /**
     * Main: {@code W5; W6}. Started thread: {@code a = x; x = a + 10}, a read R and a write W. W5
     * is before W6, and W is after what R reads and after no write that R would have had to see.
     * Six executions, with the outcome (a, final x):
     *
     * <ol>
     *   <li>R reads init, W, W5, W6: (0, 6)
     *   <li>R reads init, W5, W, W6: (0, 6)
     *   <li>R reads init, W5, W6, W: (0, 10)
     *   <li>R reads W5, W5, W, W6: (5, 6)
     *   <li>R reads W5, W5, W6, W: (5, 15)
     *   <li>R reads W6, W5, W6, W: (6, 16)
     * </ol>
     *
     * <p>The first two have the same outcome and differ in the order of the writes. The outcome
     * (5, 6) belongs to one execution only; it is the one missed when the start is replayed after
     * W5.
     */
    @Test
    public void starterWritesTwice() throws Exception {
        check(
                "starterWritesTwice",
                StartOrderCountProgram::starterWritesTwice,
                SIX_OF_ONE_STARTER);
    }

    /**
     * Main: {@code a = x; b = x}. Started thread: {@code W1; W2}. The writes have one order, and
     * the second read does not read from an earlier write than the first: with the sources ordered
     * init, W1, W2, the pairs with a not after b, 3 + 2 + 1 = 6 executions, each with its own
     * outcome (a, b): (0, 0), (0, 1), (0, 2), (1, 1), (1, 2), (2, 2). The one missed when the
     * start is replayed after the first read is (0, 2). The outcome determines the execution.
     */
    @Test
    public void starterReadsTwice() throws Exception {
        check(
                "starterReadsTwice",
                StartOrderCountProgram::starterReadsTwice,
                TWO_READS_TWO_WRITES);
    }

    /**
     * The roles of {@link #starterReadsTwice} exchanged. Main: {@code W1; W2}. Started thread:
     * {@code a = x; b = x}. The same six executions and outcomes (a, b). The one missed when the
     * start is replayed after W1 is (1, 1). The outcome determines the execution.
     */
    @Test
    public void startedReadsTwice() throws Exception {
        check(
                "startedReadsTwice",
                StartOrderCountProgram::startedReadsTwice,
                TWO_READS_TWO_WRITES);
    }

    /**
     * Main starts T1 and joins it before it accesses {@code x}, so it adds no choice. T1 starts T2
     * and runs {@code W5; W6}, T2 runs {@code a = x; x = a + 10}: the six executions and outcomes
     * of {@link #starterWritesTwice}, here with a starter other than main. The one missed when
     * the start of T2 is replayed after W5 is (5, 6).
     */
    @Test
    public void nestedStart() throws Exception {
        check(
                "nestedStart",
                StartOrderCountProgram::nestedStart,
                SIX_OF_ONE_STARTER);
    }

    /**
     * X: {@code W1}, start T2. S: start T, {@code r = x}. T and T2 are idle, so the only choice is
     * the source of the one read. Two executions: r reads init (S runs before X writes): 0; r
     * reads W1: 1. The outcome determines the execution.
     *
     * <p>Task ids, by construction in main: T 1, T2 2, X 3, S 4. In the first run X runs before S,
     * so T2 is started before T. In the execution with r = 0 the read is before W1, W1 is before
     * the start of T2, and the start of T is before the read: T is started before T2.
     */
    @Test
    public void starterReadsAfterAnotherStart() throws Exception {
        check(
                "starterReadsAfterAnotherStart",
                StartOrderCountProgram::starterReadsAfterAnotherStart,
                ONE_READ_ONE_WRITE);
    }

    /**
     * The program of {@link #starterReadsAfterAnotherStart} with {@code W2} in S instead of the
     * read; the same task ids. The only choice is the order of the two writes. Two executions,
     * with the final x: W2, W1: 1; W1, W2: 2. In the first, T is started before T2. The
     * outcome determines the execution.
     */
    @Test
    public void starterWritesAfterAnotherStart() throws Exception {
        check(
                "starterWritesAfterAnotherStart",
                StartOrderCountProgram::starterWritesAfterAnotherStart,
                execution("1", "W2 W1"),
                execution("2", "W1 W2"));
    }

    /**
     * X: {@code W1}, start T2. Main: start X, start T, {@code r = x}. T and T2 are idle. Task ids:
     * T 1, T2 2, X 3. Two executions: r reads init: 0; r reads W1: 1. Main has the lowest id, so
     * in the first run it reads before X writes, and T is started before T2. The outcome determines
     * the execution.
     */
    @Test
    public void mainReadsAfterItsStart() throws Exception {
        check(
                "mainReadsAfterItsStart",
                StartOrderCountProgram::mainReadsAfterItsStart,
                ONE_READ_ONE_WRITE);
    }

    /**
     * The program of {@link #mainReadsAfterItsStart}, where main also starts and joins the idle P
     * after the start of X and before the start of T. Task ids: T 1, T2 2, X 3, P 4. P adds no
     * choice. The same two executions: r reads init: 0; r reads W1: 1. While main waits for P in
     * the first run, X writes and starts T2, so T2 is started before T; with r = 0 it is started
     * after T. The outcome determines the execution.
     */
    @Test
    public void mainReadsAfterAnotherStart() throws Exception {
        check(
                "mainReadsAfterAnotherStart",
                StartOrderCountProgram::mainReadsAfterAnotherStart,
                ONE_READ_ONE_WRITE);
    }

    /**
     * A: {@code r = x}. S: start T, {@code W1}. T is idle. Task ids: T 1, A 2, S 3. Two
     * executions: r reads init: 0; r reads W1: 1. In the first run A reads before S runs. In the
     * execution with r = 1 the write W1 is before the read, and the start of T, which nothing but
     * the program text of S orders before W1, must still be replayed before it. The outcome
     * determines the execution.
     */
    @Test
    public void readerBeforeStarterWrites() throws Exception {
        check(
                "readerBeforeStarterWrites",
                StartOrderCountProgram::readerBeforeStarterWrites,
                ONE_READ_ONE_WRITE);
    }

    /**
     * S1: start T1, {@code W1}. S2: start T2, {@code W2}. R: {@code a = x}. T1 and T2 are idle.
     * Task ids: T1 1, T2 2, S1 3, S2 4, R 5. The two writes have two orders, and for each of them
     * the read has three sources. Six executions, with the outcome (a, final x):
     *
     * <ol>
     *   <li>W1, W2, R reads init: (0, 2)
     *   <li>W1, W2, R reads W1: (1, 2)
     *   <li>W1, W2, R reads W2: (2, 2)
     *   <li>W2, W1, R reads init: (0, 1)
     *   <li>W2, W1, R reads W2: (2, 1)
     *   <li>W2, W1, R reads W1: (1, 1)
     * </ol>
     *
     * <p>The outcome determines the execution.
     */
    @Test
    public void twoStartersReaderLast() throws Exception {
        check(
                "twoStartersReaderLast",
                StartOrderCountProgram::twoStartersReaderLast,
                ONE_READ_TWO_WRITES);
    }

    /**
     * The program of {@link #twoStartersReaderLast} with R constructed and started before S1 and
     * S2. Task ids: T1 1, T2 2, R 3, S1 4, S2 5. The same six executions and outcomes (a, final
     * x): the order of the writes and the source of the read do not depend on who is started
     * first. In the first run the read comes before both writes. The outcome determines the
     * execution.
     */
    @Test
    public void twoStartersReaderFirst() throws Exception {
        check(
                "twoStartersReaderFirst",
                StartOrderCountProgram::twoStartersReaderFirst,
                ONE_READ_TWO_WRITES);
    }

    /**
     * Main: start T, lock, {@code a = x}, unlock. T: {@code W1}, lock, unlock. T is task 1. The
     * lock is a {@code ReentrantLock}. Three executions:
     *
     * <ol>
     *   <li>main's critical section first, a reads init: 0
     *   <li>main's critical section first, a reads W1: 1
     *   <li>T's critical section first; W1 is before it, so a reads W1: 1
     * </ol>
     *
     * <p>The last two have the same outcome and differ in the order of the critical sections.
     */
    @Test
    public void lockAfterStart() throws Exception {
        check(
                "lockAfterStart",
                StartOrderCountProgram::lockAfterStart,
                SECTION_AFTER_WRITE);
    }

    /**
     * The program of {@link #lockAfterStart} with {@code synchronized} blocks: the same three
     * executions.
     */
    @Test
    public void monitorAfterStart() throws Exception {
        check(
                "monitorAfterStart",
                StartOrderCountProgram::monitorAfterStart,
                SECTION_AFTER_WRITE);
    }

    /**
     * A: lock, {@code r = x}, unlock. S: start T, lock, {@code W1}, unlock. T is idle. The lock is
     * a {@code ReentrantLock}. Task ids: T 1, A 2, S 3. The order of the two critical sections
     * decides what the read reads. Two executions: A first: 0; S first: 1. The outcome determines
     * the execution.
     */
    @Test
    public void lockedWriteAfterStart() throws Exception {
        check(
                "lockedWriteAfterStart",
                StartOrderCountProgram::lockedWriteAfterStart,
                WRITE_IN_SECTION);
    }

    /**
     * The program of {@link #lockedWriteAfterStart} with {@code synchronized} blocks: the same two
     * executions.
     */
    @Test
    public void monitorWriteAfterStart() throws Exception {
        check(
                "monitorWriteAfterStart",
                StartOrderCountProgram::monitorWriteAfterStart,
                WRITE_IN_SECTION);
    }

    /**
     * X: {@code W1}, start T2. S: start T. T: {@code r = x}. T2 is idle. Task ids: T 1, T2 2, X 3,
     * S 4. The only choice is the source of the one read. Two executions: r reads init: 0; r reads
     * W1: 1. In the first run T2 is started before T. An order between these two starts would put
     * W1 before the read, and the execution with r = 0 would be missed. The outcome determines the
     * execution.
     */
    @Test
    public void startedReaderAndAnotherStart() throws Exception {
        check(
                "startedReaderAndAnotherStart",
                StartOrderCountProgram::startedReaderAndAnotherStart,
                ONE_READ_ONE_WRITE);
    }

    /**
     * The program of {@link #startedReaderAndAnotherStart} with T2 constructed by X and T by S. The
     * same two executions: r reads init: 0; r reads W1: 1. With r = 0 the read is before W1, and W1
     * is before the start of T2, so T is constructed before T2; with r = 1 it can be after it. The
     * outcome determines the execution.
     */
    @Test
    public void starterConstructsReaderFifo() throws Exception {
        check(
                "starterConstructsReaderFifo",
                TrustStrategy.SchedulingPolicy.FIFO,
                StartOrderCountProgram::starterConstructsReader,
                ONE_READ_ONE_WRITE);
    }

    /** The program and the executions of {@link #starterConstructsReaderFifo}, under LIFO. */
    @Test
    public void starterConstructsReaderLifo() throws Exception {
        check(
                "starterConstructsReaderLifo",
                TrustStrategy.SchedulingPolicy.LIFO,
                StartOrderCountProgram::starterConstructsReader,
                ONE_READ_ONE_WRITE);
    }

    /** The program and the executions of {@link #starterConstructsReaderFifo}, under RANDOM. */
    @Test
    public void starterConstructsReaderRandom() throws Exception {
        check(
                "starterConstructsReaderRandom",
                TrustStrategy.SchedulingPolicy.RANDOM,
                StartOrderCountProgram::starterConstructsReader,
                ONE_READ_ONE_WRITE);
    }

    /**
     * S1: start T1, {@code W1}. S2: start T2. T1: {@code a = x}. T2: {@code W2}. S1 constructs T1
     * and S2 constructs T2. Nothing orders W1, W2 and the read, so for each of the two orders of
     * the writes the read has three sources. Six executions, with the outcome (a, final x):
     *
     * <ul>
     *   <li>W1, W2: (0, 2), (1, 2), (2, 2)
     *   <li>W2, W1: (0, 1), (2, 1), (1, 1)
     * </ul>
     *
     * <p>The outcome determines the execution.
     */
    @Test
    public void startersConstructReaderAndWriterFifo() throws Exception {
        check(
                "startersConstructReaderAndWriterFifo",
                TrustStrategy.SchedulingPolicy.FIFO,
                StartOrderCountProgram::startersConstructReaderAndWriter,
                ONE_READ_TWO_WRITES);
    }

    /**
     * The program and the executions of {@link #startersConstructReaderAndWriterFifo}, under
     * LIFO.
     */
    @Test
    public void startersConstructReaderAndWriterLifo() throws Exception {
        check(
                "startersConstructReaderAndWriterLifo",
                TrustStrategy.SchedulingPolicy.LIFO,
                StartOrderCountProgram::startersConstructReaderAndWriter,
                ONE_READ_TWO_WRITES);
    }

    /**
     * The program and the executions of {@link #startersConstructReaderAndWriterFifo}, under
     * RANDOM.
     */
    @Test
    public void startersConstructReaderAndWriterRandom() throws Exception {
        check(
                "startersConstructReaderAndWriterRandom",
                TrustStrategy.SchedulingPolicy.RANDOM,
                StartOrderCountProgram::startersConstructReaderAndWriter,
                ONE_READ_TWO_WRITES);
    }

    /**
     * S1: construct T1, {@code W1}, start T1. S2: construct T2, {@code a = x}, start T2. T1: {@code
     * b = x}. T2: {@code W2}. So W1 is before the read b, and the read a is before W2. Five
     * executions, with the outcome (a, b, final x):
     *
     * <ol>
     *   <li>W1, W2, a reads init, b reads W1: (0, 1, 2)
     *   <li>W1, W2, a reads init, b reads W2: (0, 2, 2)
     *   <li>W1, W2, a reads W1, b reads W1: (1, 1, 2)
     *   <li>W1, W2, a reads W1, b reads W2: (1, 2, 2)
     *   <li>W2, W1: a is before W2 and reads init, b is after W1 and reads W1: (0, 1, 1)
     * </ol>
     *
     * <p>The outcome determines the execution.
     */
    @Test
    public void accessBetweenConstructionAndStartFifo() throws Exception {
        check(
                "accessBetweenConstructionAndStartFifo",
                TrustStrategy.SchedulingPolicy.FIFO,
                StartOrderCountProgram::accessBetweenConstructionAndStart,
                ACCESS_BEFORE_START);
    }

    /**
     * The program and the executions of {@link #accessBetweenConstructionAndStartFifo}, under
     * LIFO.
     */
    @Test
    public void accessBetweenConstructionAndStartLifo() throws Exception {
        check(
                "accessBetweenConstructionAndStartLifo",
                TrustStrategy.SchedulingPolicy.LIFO,
                StartOrderCountProgram::accessBetweenConstructionAndStart,
                ACCESS_BEFORE_START);
    }

    /**
     * The program and the executions of {@link #accessBetweenConstructionAndStartFifo}, under
     * RANDOM.
     */
    @Test
    public void accessBetweenConstructionAndStartRandom() throws Exception {
        check(
                "accessBetweenConstructionAndStartRandom",
                TrustStrategy.SchedulingPolicy.RANDOM,
                StartOrderCountProgram::accessBetweenConstructionAndStart,
                ACCESS_BEFORE_START);
    }

    /**
     * A starts C, C: start D, {@code W1}. D: {@code a = x}. B starts F, F: {@code b = x; W2}. Each
     * thread is constructed by the one that starts it. The read a is ordered with nothing; the read
     * b is before W2. Nine executions, with the outcome (a, b, final x):
     *
     * <ul>
     *   <li>W1, W2: a has the sources init, W1, W2 and b, before W2, has init and W1, in all
     *       combinations: (0, 0, 2), (0, 1, 2), (1, 0, 2), (1, 1, 2), (2, 0, 2), (2, 1, 2)
     *   <li>W2, W1: b reads init, a has three sources: (0, 0, 1), (2, 0, 1), (1, 0, 1)
     * </ul>
     *
     * <p>The outcome determines the execution.
     */
    @Test
    public void startedThreadStartsAnotherFifo() throws Exception {
        check(
                "startedThreadStartsAnotherFifo",
                TrustStrategy.SchedulingPolicy.FIFO,
                StartOrderCountProgram::startedThreadStartsAnother,
                TWO_CHAINS);
    }

    /** The program and the executions of {@link #startedThreadStartsAnotherFifo}, under LIFO. */
    @Test
    public void startedThreadStartsAnotherLifo() throws Exception {
        check(
                "startedThreadStartsAnotherLifo",
                TrustStrategy.SchedulingPolicy.LIFO,
                StartOrderCountProgram::startedThreadStartsAnother,
                TWO_CHAINS);
    }

    /** The program and the executions of {@link #startedThreadStartsAnotherFifo}, under RANDOM. */
    @Test
    public void startedThreadStartsAnotherRandom() throws Exception {
        check(
                "startedThreadStartsAnotherRandom",
                TrustStrategy.SchedulingPolicy.RANDOM,
                StartOrderCountProgram::startedThreadStartsAnother,
                TWO_CHAINS);
    }

    /**
     * Main: start T1, start T2, {@code x = 1}. T1: {@code a = y; b = x}. T2: {@code y = 1}. Each
     * location has one write, unordered with the read of it, so each read has two sources, in all
     * combinations. Four executions, with the outcome (a, b): (0, 0), (0, 1), (1, 0), (1, 1). The
     * outcome determines the execution.
     */
    @Test
    public void mainWritesAfterTwoStartsFifo() throws Exception {
        check(
                "mainWritesAfterTwoStartsFifo",
                TrustStrategy.SchedulingPolicy.FIFO,
                StartOrderCountProgram::mainWritesAfterTwoStarts,
                TWO_LOCATIONS);
    }

    /** The program and the executions of {@link #mainWritesAfterTwoStartsFifo}, under LIFO. */
    @Test
    public void mainWritesAfterTwoStartsLifo() throws Exception {
        check(
                "mainWritesAfterTwoStartsLifo",
                TrustStrategy.SchedulingPolicy.LIFO,
                StartOrderCountProgram::mainWritesAfterTwoStarts,
                TWO_LOCATIONS);
    }

    /** The program and the executions of {@link #mainWritesAfterTwoStartsFifo}, under RANDOM. */
    @Test
    public void mainWritesAfterTwoStartsRandom() throws Exception {
        check(
                "mainWritesAfterTwoStartsRandom",
                TrustStrategy.SchedulingPolicy.RANDOM,
                StartOrderCountProgram::mainWritesAfterTwoStarts,
                TWO_LOCATIONS);
    }

    /**
     * Main: start T1, start T2. T1: start T3. T2: {@code W1}. T3: {@code r = x}. T2 is constructed
     * by main after the start of T1, and T3 by T1, so either can be constructed first. Two
     * executions: r reads init: 0; r reads W1: 1. The outcome determines the execution.
     *
     * <p>This row and the next two are guards. The next step of a starter after a start is never an
     * access here, so a replay that swaps the two finds both executions as well. What the rows
     * guard is that the two threads whose ids can change, the writer and the reader, stay apart:
     * both executions are found, each once, whichever of the two is constructed first.
     */
    @Test
    public void nestedReaderAndLaterWriterFifo() throws Exception {
        check(
                "nestedReaderAndLaterWriterFifo",
                TrustStrategy.SchedulingPolicy.FIFO,
                StartOrderCountProgram::nestedReaderAndLaterWriter,
                ONE_READ_ONE_WRITE);
    }

    /**
     * The program and the executions of {@link #nestedReaderAndLaterWriterFifo}, under LIFO: the
     * same guard, with another choice of who runs first.
     */
    @Test
    public void nestedReaderAndLaterWriterLifo() throws Exception {
        check(
                "nestedReaderAndLaterWriterLifo",
                TrustStrategy.SchedulingPolicy.LIFO,
                StartOrderCountProgram::nestedReaderAndLaterWriter,
                ONE_READ_ONE_WRITE);
    }

    /**
     * The program and the executions of {@link #nestedReaderAndLaterWriterFifo}, under RANDOM: the
     * same guard, with another choice of who runs first.
     */
    @Test
    public void nestedReaderAndLaterWriterRandom() throws Exception {
        check(
                "nestedReaderAndLaterWriterRandom",
                TrustStrategy.SchedulingPolicy.RANDOM,
                StartOrderCountProgram::nestedReaderAndLaterWriter,
                ONE_READ_ONE_WRITE);
    }

    /**
     * Main: start T1, lock, {@code a = x}, unlock, start T2. T1: lock, {@code W1}, unlock. T2 is
     * idle. Task ids: T2 1, T1 2. The order of the two critical sections decides what the read
     * reads. Two executions: main first: 0; T1 first: 1. While T1 waits for the lock it must not be
     * run, whatever the ids of the threads that are not started yet. The outcome determines the
     * execution.
     */
    @Test
    public void lockedBeforeTheOtherStartFifo() throws Exception {
        check(
                "lockedBeforeTheOtherStartFifo",
                TrustStrategy.SchedulingPolicy.FIFO,
                StartOrderCountProgram::lockedBeforeTheOtherStart,
                MAIN_OR_T1_FIRST);
    }

    /** The program and the executions of {@link #lockedBeforeTheOtherStartFifo}, under LIFO. */
    @Test
    public void lockedBeforeTheOtherStartLifo() throws Exception {
        check(
                "lockedBeforeTheOtherStartLifo",
                TrustStrategy.SchedulingPolicy.LIFO,
                StartOrderCountProgram::lockedBeforeTheOtherStart,
                MAIN_OR_T1_FIRST);
    }

    /** The program and the executions of {@link #lockedBeforeTheOtherStartFifo}, under RANDOM. */
    @Test
    public void lockedBeforeTheOtherStartRandom() throws Exception {
        check(
                "lockedBeforeTheOtherStartRandom",
                TrustStrategy.SchedulingPolicy.RANDOM,
                StartOrderCountProgram::lockedBeforeTheOtherStart,
                MAIN_OR_T1_FIRST);
    }
}
