package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.strategies.mp.CheckpointAware;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The declarations of running programs, as {@code must} records them in its graph ({@link
 * MustStrategy#recordDeclarations}). {@code DESIGN-A.md} 2.2: the declaration made between event {@code e} of a
 * process and its next request, or its end, is stored at {@code e}, that made before its first request at {@code
 * initial}; the last one of a segment counts; a completed segment without one has <em>none</em>; a segment that did
 * not complete, or ended in a failure, stays <em>unknown</em>; a replay compares and a difference is drift. The
 * expected values follow from these rules.
 *
 * <p>In the comments, {@code [i; a, b]} is the initial value and the values after the first, second, ... event of a
 * process; {@code ?} is unknown and {@code -} is none. Tasks are numbered from 2 in the order of their creation. A
 * process without a message to read makes an event with one outcome by {@code tryRecv}.
 *
 * <p>Mutants killed: the call of {@code trackSegment} removed (every test of a program that expects a declaration);
 * the clearing at the reset removed ({@code abandonedDeclarationIsForgottenAtTheReset}); a consumed declaration kept
 * ({@code declarationsLandOnTheEventBefore}); {@code after} not reset by a revisit ({@code
 * backwardRevisitRecordsTheNewSegment}); drift not reported ({@code *IsDrift}); a failed end completes the segment
 * ({@code failedSegmentIsUnknown}); cleanup of a blocked process recorded ({@code
 * cleanupOfABlockedProcessIsNoSegment}); a failed assume is no request ({@code failedAssumeEndsTheSegment}).
 */
class RecordDeclarationsTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final Declaration NONE = Declaration.NONE;
    private static final Declaration UNKNOWN = Declaration.UNKNOWN;
    private static final String PATH = "build/test-results/record-declarations/";

    record V(int v) implements MpMessage {}

    /** {@code must} that receives checkpoints; it keeps a copy of the graph of every iteration that ran. */
    private static final class Declaring extends MustStrategy implements CheckpointAware {
        final List<Graph> graphs = new ArrayList<>();
        /** What the running segment of task 2 declared when each reset began. */
        final List<Declaration> atReset = new ArrayList<>();
        private volatile boolean running;

        Declaring(String name, boolean recording) {
            super(1L, PATH + name);
            if (recording) {
                recordDeclarations();
            }
        }

        @Override
        public boolean usesCheckpoints() {
            return running;
        }

        @Override
        public boolean refuseCallInEvaluation() {
            return false;
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            super.initIteration(iteration, report);
            running = true;
        }

        @Override
        public void resetIteration(int iteration) {
            Graph copy = graphOfThisIteration().copy();
            int before = iterations();
            if (segments() != null) {
                atReset.add(segments().running(2));
            }
            try {
                super.resetIteration(iteration);
            } finally {
                if (iterations() > before) {
                    graphs.add(copy);
                }
            }
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            running = false;
            super.teardown(report);
        }

        private Graph graphOfThisIteration() {
            return (Graph) field("graph");
        }

        /** {@code null} without recording. */
        SegmentDeclarations segments() {
            return (SegmentDeclarations) field("segments");
        }

        private Object field(String name) {
            try {
                Field f = MustStrategy.class.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(this);
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** A finished run and the text of its failure, {@code null} if it did not fail. */
    private record Result(Declaring s, String failure) {}

    private static Result run(String name, boolean recording, Runnable main) {
        Declaring s = new Declaring(name, recording);
        StringBuilder failure = new StringBuilder();
        try {
            JmcModelCheckerReport report = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                    .strategyType("must").strategyConstructor(c -> s).numIterations(1000).seed(1L)
                    .reportPath(PATH + name).build()).check(new JmcFunctionalTestTarget(name, main::run));
            if (report.getErrorMessage() != null) {
                failure.append(report.getErrorMessage());
            }
        } catch (Throwable t) {
            for (Throwable x = t; x != null; x = x.getCause()) {
                failure.append(" | ").append(x);
            }
        }
        return new Result(s, failure.isEmpty() ? null : failure.toString());
    }

    /** Runs a program that must not fail, with recording on, and checks the number of its iterations. */
    private static List<Graph> graphs(String name, int iterations, Runnable main) {
        Result r = run(name, true, main);
        assertNull(r.failure());
        assertTrue(r.s().exhausted());
        assertEquals(iterations, r.s().graphs.size());
        return r.s().graphs;
    }

    private static Declaration d(Object state) {
        return Declaration.of(ValueKey.of(state));
    }

    /** The value of the initial segment, then the values after each event. */
    private static List<Declaration> recorded(Graph g, long task) {
        List<Declaration> out = new ArrayList<>();
        out.add(g.initial(task));
        g.task(task).forEach(n -> out.add(n.after));
        return out;
    }

    private static void awaitAll(MpProcess.Handle... hs) {
        for (MpProcess.Handle h : hs) {
            h.await();
        }
    }

    // ---- where a declaration goes

    /**
     * Task 2: w, receive, e: [w; e]. Task 3: a, b, tryRecv, c, send, tryRecv, d: [b; c, -, d]. Task 4: only o, no
     * event: [o]. Task 5: nothing: [-]. Main declares too, and is not in the graph. Task 2 asks first and waits for
     * its message: its segment ends at the request.
     */
    @Test
    void declarationsLandOnTheEventBefore() {
        List<Graph> gs = graphs("land", 1, () -> {
            MpProcess.checkpoint("main");
            MpProcess.Handle q = MpProcess.spawn("q", () -> {
                MpProcess.checkpoint("w");
                Channel.recv(ASYN);
                MpProcess.checkpoint("e");
            });
            Tid to = q.tid();
            MpProcess.Handle p = MpProcess.spawn("p", () -> {
                MpProcess.checkpoint("a");
                MpProcess.checkpoint("b");
                Channel.tryRecv(ASYN);
                MpProcess.checkpoint("c");
                Channel.send(ASYN, to, new V(1));
                Channel.tryRecv(ASYN);
                MpProcess.checkpoint("d");
            });
            MpProcess.Handle o = MpProcess.spawn("o", () -> MpProcess.checkpoint("o"));
            MpProcess.Handle n = MpProcess.spawn("n", () -> { });
            MpProcess.checkpoint("main");
            awaitAll(q, p, o, n);
        });
        Graph g = gs.get(0);
        assertEquals(List.of(d("w"), d("e")), recorded(g, 2));
        assertEquals(List.of(d("b"), d("c"), NONE, d("d")), recorded(g, 3));
        assertEquals(List.of(d("o")), recorded(g, 4));
        assertEquals(List.of(NONE), recorded(g, 5));
        assertEquals(Set.of(2L, 3L, 4L, 5L), Set.copyOf(g.processes()));
    }

    /** {@code null} is a declared state, not none. */
    @Test
    void nullIsRecordedAsADeclaration() {
        List<Graph> gs = graphs("null", 1, () -> awaitAll(MpProcess.spawn("p", () -> MpProcess.checkpoint(null))));
        assertEquals(List.of(d(null)), recorded(gs.get(0), 2));
    }

    // ---- replay

    /** The receiver is task 2 and waits; the two sends are its two options: the second is a forward item. */
    @Test
    void forwardItemRecordsTheNewSegment() {
        List<Graph> gs = graphs("forward", 2, () -> {
            MpProcess.Handle r = MpProcess.spawn("r", () -> {
                MpProcess.checkpoint("r");
                V m = (V) Channel.recv(ASYN);
                MpProcess.checkpoint("got" + m.v());
            });
            Tid to = r.tid();
            awaitAll(r, sender(to, 1), sender(to, 2));
        });
        assertEquals(List.of(d("r"), d("got1")), recorded(gs.get(0), 2));
        assertEquals(List.of(d("r"), d("got2")), recorded(gs.get(1), 2));
        for (Graph g : gs) {
            assertEquals(List.of(d("s1"), NONE), recorded(g, 3));
            assertEquals(List.of(d("s2"), NONE), recorded(g, 4));
        }
    }

    private static MpProcess.Handle sender(Tid to, int v) {
        return MpProcess.spawn("s" + v, () -> {
            MpProcess.checkpoint("s" + v);
            Channel.send(ASYN, to, new V(v));
        });
    }

    /**
     * Sender 1 is task 2, the receiver task 3, sender 2 task 4. The receiver ends with got1 before sender 2 runs,
     * whose send then revisits the receive: its value got1 must be gone, or the replay would report drift.
     */
    @Test
    void backwardRevisitRecordsTheNewSegment() {
        List<Graph> gs = graphs("backward", 2, () -> {
            MpProcess.Pending s1 = MpProcess.create("s1");
            MpProcess.Pending r = MpProcess.create("r");
            Tid to = r.tid();
            MpProcess.Handle h1 = s1.start(() -> Channel.send(ASYN, to, new V(1)));
            MpProcess.Handle h2 = r.start(() -> {
                MpProcess.checkpoint("r");
                V m = (V) Channel.recv(ASYN);
                MpProcess.checkpoint("got" + m.v());
            });
            awaitAll(h1, h2, sender(to, 2));
        });
        assertEquals(List.of(d("r"), d("got1")), recorded(gs.get(0), 3));
        assertEquals(List.of(d("r"), d("got2")), recorded(gs.get(1), 3));
        assertEquals(List.of(d("s2"), NONE), recorded(gs.get(1), 4));
    }

    /**
     * Three senders, tasks 2, 4 and 5, and the receiver, task 3, that receives twice and declares the values it has
     * read. Six executions, one for each ordered pair of values. In every graph the receiver's declarations are those
     * of the messages it reads there.
     */
    private static Runnable twoOfThree() {
        return () -> {
            MpProcess.Pending s1 = MpProcess.create("s1");
            MpProcess.Pending r = MpProcess.create("r");
            Tid to = r.tid();
            MpProcess.Handle h1 = s1.start(() -> {
                MpProcess.checkpoint("s1");
                Channel.send(ASYN, to, new V(1));
            });
            MpProcess.Handle h2 = r.start(() -> {
                String read = "";
                for (int i = 0; i < 2; i++) {
                    MpProcess.checkpoint("read" + read);
                    read += ((V) Channel.recv(ASYN)).v();
                }
                MpProcess.checkpoint("read" + read);
            });
            awaitAll(h1, h2, sender(to, 2), sender(to, 3));
        };
    }

    /** The values the receiver of {@link #twoOfThree} reads: sender 1 is task 2, senders 2 and 3 are tasks 4 and 5. */
    private static String valuesRead(Graph g) {
        StringBuilder read = new StringBuilder();
        for (Graph.Node n : g.task(3)) {
            read.append(n.rf.tid() == 2 ? 1 : n.rf.tid() - 2);
        }
        return read.toString();
    }

    private static final Set<String> PAIRS = Set.of("12", "13", "21", "23", "31", "32");

    @Test
    void everyGraphHoldsTheDeclarationsOfItsOwnAnswers() {
        Set<String> words = new TreeSet<>();
        for (Graph g : graphs("pairs", 6, twoOfThree())) {
            String w = valuesRead(g);
            words.add(w);
            assertEquals(List.of(d("read"), d("read" + w.charAt(0)), d("read" + w)), recorded(g, 3));
            assertEquals(List.of(d("s1"), NONE), recorded(g, 2));
            assertEquals(List.of(d("s2"), NONE), recorded(g, 4));
            assertEquals(List.of(d("s3"), NONE), recorded(g, 5));
        }
        assertEquals(PAIRS, words);
    }

    /** Without recording: the same six executions, and nothing in the graph. */
    @Test
    void recordingOffRecordsNothing() {
        Result r = run("pairs-off", false, twoOfThree());
        assertNull(r.failure());
        assertTrue(r.s().exhausted());
        assertEquals(6, r.s().graphs.size());
        Set<String> words = new TreeSet<>();
        for (Graph g : r.s().graphs) {
            words.add(valuesRead(g));
            for (long task = 2; task <= 5; task++) {
                assertTrue(recorded(g, task).stream().allMatch(x -> x == UNKNOWN));
            }
        }
        assertEquals(PAIRS, words);
    }

    // ---- drift

    private static void assertDrift(String name, Runnable main) {
        Result r = run(name, true, main);
        assertTrue(r.failure() != null && r.failure().contains("replay drift"), "failure: " + r.failure());
        assertEquals(2, r.s().graphs.size(), "the second iteration replays the first segment and fails");
    }

    /** The initial segment declares 0 in the first iteration and 1 in the second. */
    @Test
    void anotherInitialDeclarationIsDrift() {
        AtomicInteger hidden = new AtomicInteger();
        assertDrift("drift-initial", () -> awaitAll(MpProcess.spawn("p", () -> {
            MpProcess.checkpoint(hidden.getAndIncrement());
            Nondet.chooseIndex(2);
        })));
    }

    @Test
    void anotherDeclarationAfterAnEventIsDrift() {
        AtomicInteger hidden = new AtomicInteger();
        assertDrift("drift-after", () -> awaitAll(MpProcess.spawn("p", () -> {
            Channel.tryRecv(ASYN);
            MpProcess.checkpoint(hidden.getAndIncrement());
            Nondet.chooseIndex(2);
        })));
    }

    /** Declared in the first iteration, none in the second. */
    @Test
    void missingDeclarationIsDrift() {
        AtomicInteger hidden = new AtomicInteger();
        assertDrift("drift-missing", () -> awaitAll(MpProcess.spawn("p", () -> {
            if (hidden.getAndIncrement() == 0) {
                MpProcess.checkpoint("x");
            }
            Nondet.chooseIndex(2);
        })));
    }

    /** The same program without recording is explored to the end: two choices. */
    @Test
    void recordingOffHasNoDrift() {
        AtomicInteger hidden = new AtomicInteger();
        Result r = run("drift-off", false, () -> awaitAll(MpProcess.spawn("p", () -> {
            MpProcess.checkpoint(hidden.getAndIncrement());
            Nondet.chooseIndex(2);
        })));
        assertNull(r.failure());
        assertTrue(r.s().exhausted());
        assertEquals(2, r.s().graphs.size());
    }

    // ---- segments that do not complete

    /** i, tryRecv, x, failure: [i; ?]. */
    @Test
    void failedSegmentIsUnknown() {
        Result r = run("failed", true, () -> awaitAll(MpProcess.spawn("p", () -> {
            MpProcess.checkpoint("i");
            Channel.tryRecv(ASYN);
            MpProcess.checkpoint("x");
            throw new AssertionError("the process fails");
        })));
        assertTrue(r.failure() != null && r.failure().contains("the process fails"), "failure: " + r.failure());
        assertEquals(1, r.s().graphs.size());
        assertEquals(List.of(d("i"), UNKNOWN), recorded(r.s().graphs.get(0), 2));
    }

    /**
     * i, tryRecv, m, a receive that nothing answers; the process is ended there and declares again in its cleanup.
     * The graph has a third node, the Block: [i; m, ?].
     */
    @Test
    void cleanupOfABlockedProcessIsNoSegment() {
        List<Graph> gs = graphs("blocked", 1, () -> awaitAll(MpProcess.spawn("p", () -> {
            MpProcess.checkpoint("i");
            Channel.tryRecv(ASYN);
            MpProcess.checkpoint("m");
            try {
                Channel.recv(ASYN);
            } finally {
                MpProcess.checkpoint("cleanup");
            }
        })));
        assertEquals(List.of(d("i"), d("m"), UNKNOWN), recorded(gs.get(0), 2));
    }

    /** i, choose q, c, assume(q == 0): [i; c0] for q = 0, and for q = 1, with the Block, [i; c1, ?]. */
    @Test
    void failedAssumeEndsTheSegment() {
        List<Graph> gs = graphs("assume", 2, () -> awaitAll(MpProcess.spawn("p", () -> {
            MpProcess.checkpoint("i");
            int q = Nondet.chooseIndex(2);
            MpProcess.checkpoint("c" + q);
            MpProcess.assume(q == 0);
        })));
        assertEquals(List.of(d("i"), d("c0")), recorded(gs.get(0), 2));
        assertEquals(List.of(d("i"), d("c1"), UNKNOWN), recorded(gs.get(1), 2));
    }

    /**
     * Task 2 makes an event, declares x and awaits task 3, which is no request. Task 3 chooses and ends; main, with
     * the least id, goes on first and returns, so task 2 is abandoned in the segment of x: [-; ?]. Must refuses such a
     * run, also when it records declarations, and the reset after it forgets x.
     */
    @Test
    void abandonedDeclarationIsForgottenAtTheReset() {
        Result r = run("abandoned", true, () -> {
            MpProcess.Pending p = MpProcess.create("p");
            MpProcess.Pending q = MpProcess.create("q");
            MpProcess.Handle hq = q.start(() -> Nondet.chooseIndex(2));
            p.start(() -> {
                Channel.tryRecv(ASYN);
                MpProcess.checkpoint("x");
                hq.await();
            });
            hq.await();
        });
        assertTrue(r.failure() != null && r.failure().contains("main returned while process(es) [m/0] had not ended"),
                "failure: " + r.failure());
        assertEquals(1, r.s().graphs.size());
        assertEquals(List.of(NONE, UNKNOWN), recorded(r.s().graphs.get(0), 2));
        assertEquals(List.of(NONE, NONE), recorded(r.s().graphs.get(0), 3));
        assertEquals(List.of(d("x")), r.s().atReset, "x is the declaration of task 2 when the reset begins");
        assertEquals(NONE, r.s().segments().running(2));
    }

    /** A state without equality by code: every key operation fails. */
    private static final class NoKey {
        @Override
        public boolean equals(Object o) {
            throw new IllegalStateException("no equality");
        }

        @Override
        public int hashCode() {
            throw new IllegalStateException("no hash code");
        }
    }

    /** The call returns to the program, the run does not end with success, and the segment stays unknown (D7). */
    @Test
    void stateWithoutAKeyFailsTheRunAndNotTheCall() {
        AtomicBoolean returned = new AtomicBoolean();
        Result r = run("no-key", true, () -> awaitAll(MpProcess.spawn("p", () -> {
            MpProcess.checkpoint(new NoKey());
            returned.set(true);
        })));
        assertTrue(returned.get());
        assertTrue(r.failure() != null, "the run must not succeed");
        assertEquals(List.of(UNKNOWN), recorded(r.s().graphs.get(0), 2));
    }

    // ---- shared memory

    /** With shared memory, reads and writes are events that end no segment here: recording is refused. */
    @Test
    void recordingIsRefusedWithSharedMemory() {
        String old = System.getProperty("jmc.must.memory");
        try {
            System.setProperty("jmc.must.memory", "true");
            MustStrategy memory = new MustStrategy(1L, PATH + "memory");
            assertThrows(IllegalStateException.class, memory::recordDeclarations);
            System.clearProperty("jmc.must.memory");
            assertFalse(Boolean.getBoolean("jmc.must.memory"));
            new MustStrategy(1L, PATH + "memory").recordDeclarations();
        } finally {
            if (old == null) {
                System.clearProperty("jmc.must.memory");
            } else {
                System.setProperty("jmc.must.memory", old);
            }
        }
    }
}
