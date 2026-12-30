package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentSkipListSet;

/**
 * Shared memory under {@code must} through the real agent launch: plain Java field accesses, rewritten by the agent
 * with its {@code readValues} option (this class runs in the {@code testReadValues} task), become reads and writes of
 * the search, and every read takes the value of the write it reads. Expected numbers are derived by hand next to each
 * case. No static state is touched by the processes except where a test says so: a static field stays under the
 * ownership check in this stage.
 */
public class MpSharedMemoryAgentTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report";

    /** A shared cell; its initializer is a write by the creating process. */
    static final class Cell {
        int x = 0;
    }

    /** A cell whose field has no initializer: its constructor writes nothing. */
    static final class Plain {
        int x;
    }

    /** A base class declaring a field, and a subclass inheriting it. */
    static class Base {
        int x;
    }

    /** Inherits {@code x}. */
    static final class Child extends Base {
    }

    /** A class with a static field written by two processes. */
    static final class Shared {
        static int n;
    }

    private static MustStrategy run(String name, Runnable body) throws Exception {
        assertEquals("true", System.getProperty("jmc.agent.readValues"), "this class needs the agent's readValues");
        MustStrategy s = MustStrategy.create(1L, REPORT_PATH);
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> s)
                .numIterations(0).timeout(Duration.ofSeconds(120)).seed(1L).reportPath(REPORT_PATH).build())
                .check(new JmcFunctionalTestTarget(name, () -> MpProcess.runMain(body)));
        return s;
    }

    /** The options that the agent has set: the fields of these classes are looked at, other memory is not. */
    @Test
    void theResultSaysWhatIsNotLookedAt() throws Exception {
        assertEquals("processes are assumed to share no memory that the agent does not report, such as a collection"
                        + " of the JDK or an object of a class that is not instrumented; this is not checked",
                MustStrategy.create(1L, REPORT_PATH).premise());
    }

    /**
     * Main creates a cell ({@code x := 0}); process a writes {@code x := 1}; process b reads {@code x}. The read takes
     * main's write or a's (reading the initial value would put a from-read edge against the spawn edge from main's
     * write): 2 graphs, values 0 and 1, each graph once.
     */
    @Test
    void writeAndRead_twoGraphs_bothValuesRead() throws Exception {
        Set<Integer> seen = new ConcurrentSkipListSet<>();
        MustStrategy s = run("write-read", () -> {
            Cell c = new Cell();
            MpProcess.Handle a = MpProcess.spawn("a", () -> c.x = 1);
            MpProcess.Handle b = MpProcess.spawn("b", () -> seen.add(c.x));
            a.await();
            b.await();
        });
        assertTrue(s.exhausted());
        assertEquals(2, s.distinctCompleteGraphs());
        assertEquals(2, s.iterations());
        assertEquals(Set.of(0, 1), new TreeSet<>(seen));
    }

    /**
     * Two processes write {@code x := 1} and {@code x := 2}; main reads {@code x} after awaiting both. Two coherence
     * orders; main's read takes the last write in each: 2 graphs, values 1 and 2.
     */
    @Test
    void twoWritesThenReadAfterJoin_twoCoherenceOrders() throws Exception {
        Set<Integer> seen = new ConcurrentSkipListSet<>();
        MustStrategy s = run("write-write", () -> {
            Cell c = new Cell();
            MpProcess.Handle a = MpProcess.spawn("a", () -> c.x = 1);
            MpProcess.Handle b = MpProcess.spawn("b", () -> c.x = 2);
            a.await();
            b.await();
            seen.add(c.x);
        });
        assertTrue(s.exhausted());
        assertEquals(2, s.distinctCompleteGraphs());
        assertEquals(2, s.iterations());
        assertEquals(Set.of(1, 2), new TreeSet<>(seen));
    }

    /**
     * Store buffering on two cells: a writes {@code p.x := 1} then reads {@code q.x}; b writes {@code q.x := 1} then
     * reads {@code p.x}. Under sequential consistency not both reads see 0: of the four value pairs, three; and each
     * pair is one graph (main's initializing writes are fixed).
     */
    @Test
    void storeBuffering_noBothZero() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        MustStrategy s = run("store-buffering", () -> {
            Cell p = new Cell();
            Cell q = new Cell();
            int[] ra = new int[1];
            int[] rb = new int[1];
            MpProcess.Handle a = MpProcess.spawn("a", () -> {
                p.x = 1;
                ra[0] = q.x;
            });
            MpProcess.Handle b = MpProcess.spawn("b", () -> {
                q.x = 1;
                rb[0] = p.x;
            });
            a.await();
            b.await();
            seen.add(ra[0] + "" + rb[0]);
        });
        assertTrue(s.exhausted());
        assertEquals(Set.of("01", "10", "11"), new TreeSet<>(seen));
        assertEquals(3, s.distinctCompleteGraphs());
        assertEquals(3, s.iterations());
    }

    /**
     * Object names stable under revisits: main creates a flag ({@code v := 0}) and a cell with no initializer; T0
     * reads the flag, then the cell; T1 writes the cell, then the flag. Under SC: flag 1 forces cell 1; flag 0 allows
     * cell 0 or 1: three graphs, values 00, 01, 11. The revisit of T0's flag read by T1's flag write keeps T1's cell
     * write, which is the cell's first access when the revisited graph is replayed.
     */
    @Test
    void defaultInitializedField_revisitKeepsItsName() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        MustStrategy s = run("default-init", () -> {
            Cell flag = new Cell();
            Plain c = new Plain();
            MpProcess.Handle t0 = MpProcess.spawn("t0", () -> {
                int a = flag.x;
                int b = c.x;
                seen.add(a + "" + b);
            });
            MpProcess.Handle t1 = MpProcess.spawn("t1", () -> {
                c.x = 1;
                flag.x = 1;
            });
            t0.await();
            t1.await();
        });
        assertTrue(s.exhausted());
        assertEquals(Set.of("00", "01", "11"), new TreeSet<>(seen));
        assertEquals(3, s.distinctCompleteGraphs());
        assertEquals(3, s.iterations());
    }

    /**
     * Object names stable when a replaying process awaits another: processes A, B, C, D (created in that order, D
     * started first); A reads the flag ({@code v := 0} by main), B reads a cell with no initializer, C awaits D and
     * then writes the cell, then the flag; D returns. A and B are unordered: four graphs, value pairs 00, 01, 10, 11.
     * A revisit of A's read by C's flag write keeps C's cell write; on replay C waits for D, and D, not B, must run
     * before any free event, so that C's write names the cell as the guide does.
     */
    @Test
    void replayAwaitingAProcess_keepsObjectNames() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        MustStrategy s = run("await-replay", () -> {
            Cell flag = new Cell();
            Plain c = new Plain();
            int[] r = new int[2];
            MpProcess.Pending pa = MpProcess.create("a");
            MpProcess.Pending pb = MpProcess.create("b");
            MpProcess.Pending pc = MpProcess.create("c");
            MpProcess.Pending pd = MpProcess.create("d");
            MpProcess.Handle d = pd.start(() -> { });
            MpProcess.Handle a = pa.start(() -> r[0] = flag.x);
            MpProcess.Handle b = pb.start(() -> r[1] = c.x);
            MpProcess.Handle cc = pc.start(() -> {
                d.await();
                c.x = 1;
                flag.x = 1;
            });
            a.await();
            b.await();
            cc.await();
            d.await();
            seen.add(r[0] + "" + r[1]);
        });
        assertTrue(s.exhausted());
        assertEquals(Set.of("00", "01", "10", "11"), new TreeSet<>(seen));
        assertEquals(4, s.distinctCompleteGraphs());
        assertEquals(4, s.iterations());
    }

    /**
     * Object names stable when a replaying process is not started yet: processes A, B, C, D created in that order;
     * main starts D, A, B, awaits D, then starts C. A reads the flag ({@code v := 0} by main), B reads a cell with no
     * initializer, C writes the cell, then the flag; D returns. Four graphs, pairs 00, 01, 10, 11. On the replay of a
     * graph where C's writes are kept and B's read is deleted, B's free read must wait until C, started late, has
     * replayed its write.
     */
    @Test
    void replayOfALateStartedProcess_keepsObjectNames() throws Exception {
        Set<String> seen = new ConcurrentSkipListSet<>();
        MustStrategy s = run("late-start-replay", () -> {
            Cell flag = new Cell();
            Plain c = new Plain();
            int[] r = new int[2];
            MpProcess.Pending pa = MpProcess.create("a");
            MpProcess.Pending pb = MpProcess.create("b");
            MpProcess.Pending pc = MpProcess.create("c");
            MpProcess.Pending pd = MpProcess.create("d");
            MpProcess.Handle d = pd.start(() -> { });
            MpProcess.Handle a = pa.start(() -> r[0] = flag.x);
            MpProcess.Handle b = pb.start(() -> r[1] = c.x);
            d.await();
            MpProcess.Handle cc = pc.start(() -> {
                c.x = 1;
                flag.x = 1;
            });
            a.await();
            b.await();
            cc.await();
            seen.add(r[0] + "" + r[1]);
        });
        assertTrue(s.exhausted());
        assertEquals(Set.of("00", "01", "10", "11"), new TreeSet<>(seen));
        assertEquals(4, s.distinctCompleteGraphs());
        assertEquals(4, s.iterations());
    }

    /**
     * A field written through a reference of the declaring class and read through a reference of a subclass is one
     * location: one process writes {@code ((Base) c).x := 5} and reads {@code c.x} through {@code Child}: 5, one
     * graph.
     */
    @Test
    void inheritedField_isOneLocation() throws Exception {
        Set<Integer> seen = new ConcurrentSkipListSet<>();
        MustStrategy s = run("inherited", () -> {
            MpProcess.Handle t = MpProcess.spawn("t", () -> {
                Child c = new Child();
                Base b = c;
                b.x = 5;
                seen.add(c.x);
            });
            t.await();
        });
        assertTrue(s.exhausted());
        assertEquals(Set.of(5), new TreeSet<>(seen));
        assertEquals(1, s.distinctCompleteGraphs());
    }

    /** A static field written by two processes stays under the ownership check, which refuses it by name. */
    @Test
    void staticFieldOfTwoProcesses_refused() {
        Throwable thrown = null;
        try {
            run("static", () -> {
                MpProcess.Handle a = MpProcess.spawn("a", () -> Shared.n = 1);
                MpProcess.Handle b = MpProcess.spawn("b", () -> Shared.n = 2);
                a.await();
                b.await();
            });
        } catch (Throwable t) {
            thrown = t;
        }
        assertNotNull(thrown);
        StringBuilder all = new StringBuilder();
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            all.append(" | ").append(t.getMessage());
        }
        assertTrue(all.toString().contains("static field") && all.toString().contains("Shared.n"), all.toString());
    }
}
