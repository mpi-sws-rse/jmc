package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.field;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.released;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;
import static org.mpi_sws.jmc.strategies.must.S3Support.unknown;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.cli.MpLauncher;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The graph, the stack and the solver after a condition that got no answer, and in every iteration; time limits; the
 * launcher. S3-TESTS, section 14, change 5.
 */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3StateTest {

    /** The labels of the graph, the items of the stack (the same objects), and what the solver keeps. */
    static List<Object> state(MustStrategy s, PathSolver p) {
        List<Object> labels = new ArrayList<>();
        for (Graph.Node n : ((Graph) field(MustStrategy.class, s, "graph")).nodesByStamp()) {
            labels.add(n.key + " " + n.label);
        }
        List<Object> items = new ArrayList<>();
        for (Object item : (Collection<?>) field(MustStrategy.class, s, "stack")) {
            items.add(System.identityHashCode(item));
        }
        return List.of(labels, items, List.copyOf(S3Support.kept(p)));
    }

    private interface Fault {
        /** Makes the solver fail at its question {@code k}. */
        void at(PathSolver p, int k);
    }

    private static void failing(PathSolver p, SolverService.Place place, int k, Throwable t) {
        int[] n = new int[1];
        p.before(place, () -> {
            if (++n[0] == k) {
                S3Support.<RuntimeException>sneak(t);
            }
        });
    }

    /** R2 has the questions 1 to 4 in its first iteration, none in the second (x > 1 false), 5 and 6 in the third. */
    @Test
    void s1_nothingIsLeftOfAConditionWithoutAnAnswer() {
        List<Fault> faults = List.of(
                (p, k) -> p.injectUnknown(k - 1),
                (p, k) -> failing(p, SolverService.Place.QUERY, k, new IllegalStateException("injected")),
                (p, k) -> failing(p, SolverService.Place.QUERY, k, new StackOverflowError("injected")),
                (p, k) -> failing(p, SolverService.Place.QUERY, k, new AssertionError("injected")));
        for (int f = 0; f < faults.size(); f++) {
            for (int k = 1; k <= 6; k++) {
                Fault fault = faults.get(f);
                int question = k;
                PathSolver[] solver = new PathSolver[1];
                MustStrategy[] s = new MustStrategy[1];
                List<List<Object>> seen = new ArrayList<>();
                S3Support.Run r = unknown(run(prog("S1/" + f + "/" + k, c -> {
                    for (SymBool b : List.of(X.gt(0), X.gt(1))) {
                        List<Object> before = state(s[0], solver[0]);
                        try {
                            c.eval(b);
                        } catch (Throwable t) {
                            seen.add(before);
                            seen.add(state(s[0], solver[0]));
                            throw t;
                        }
                    }
                }), new S3Support.Setup().solverMaker(
                        () -> solver[0] = new PathSolver(JmcRefusal::ownThread)).configure(x -> {
                    s[0] = x;
                    var inner = x.newSolver;
                    x.newSolver = () -> {
                        PathSolver p = inner.get();
                        fault.at(p, question);
                        return p;
                    };
                })));
                assertEquals(2, seen.size(), r.text());
                assertEquals(seen.get(0), seen.get(1), r.text());
                assertEquals(k <= 4 ? 0 : 2, r.s.distinctCompleteGraphs(), r.text());
            }
        }
    }

    /** The solver is closed when it has answered, before it is given the condition: that call throws. */
    @Test
    void s2_closedBetweenTheAnswersAndTheOutcome() {
        for (int k = 1; k <= 2; k++) {
            int step = k;
            PathSolver[] solver = new PathSolver[1];
            MustStrategy[] s = new MustStrategy[1];
            int[] answered = new int[1];
            List<List<Object>> seen = new ArrayList<>();
            S3Support.Run r = unknown(run(prog("S2/" + k, c -> {
                for (SymBool b : List.of(X.gt(0), X.gt(1))) {
                    List<Object> before = state(s[0], solver[0]);
                    try {
                        c.eval(b);
                    } catch (Throwable t) {
                        seen.add(before);
                        seen.add(state(s[0], solver[0]));
                        throw t;
                    }
                }
            }), new S3Support.Setup().solverMaker(
                        () -> solver[0] = new PathSolver(JmcRefusal::ownThread)).configure(x -> {
                s[0] = x;
                x.solverHook = at -> {
                    if (at == MustStrategy.SolverStep.ANSWERED && ++answered[0] == step) {
                        solver[0].close();
                    }
                };
            })));
            assertEquals(k, answered[0], r.text());
            assertEquals(2 * k, r.questions, "answered before the solver was closed: " + r.text());
            assertEquals(2, seen.size(), r.text());
            assertEquals(seen.get(0), seen.get(1), r.text());
        }
    }

    /**
     * Replay, a forced outcome (x > 0 after x > 1), the second branch, a choice before and after, and a base. {@code
     * S3Support} compares the solver with the graph at each question and at the start and end of each iteration, in
     * all tests; here it is also seen that it does.
     */
    @Test
    void s3_theSolverKeepsWhatTheGraphHas() {
        for (SymBool base : new SymBool[] {null, X.lt(9)}) {
            // x > 1: x > 0 is forced; else both. So 3 paths, times 2 choices, and x > 5 splits x > 1 once more: 4 * 2.
            S3Support.Run r = count(prog("S3", c -> {
                c.eval(X.gt(1));
                c.choose(2);
                c.eval(X.gt(0));
                c.eval(X.gt(5));
            }), new S3Support.Setup().base(base), 8, 0);
            assertTrue(r.s.comparisons.get() >= 16 + r.questions, "compared " + r.s.comparisons + ": " + r.text());
        }
    }

    /** The time-out of a check is no limit for a question: it is looked at when the iteration has ended. */
    @Test
    void t1_theTimeoutOfTheCheck() {
        S3Support.Setup u = new S3Support.Setup();
        u.timeout = Duration.ofSeconds(1);
        u.configure(s -> {
            var inner = s.newSolver;
            s.newSolver = () -> {
                PathSolver p = inner.get();
                failingSleep(p);
                return p;
            };
        });
        long from = System.nanoTime();
        S3Support.Run r = run(prog("T1", c -> {
            c.eval(X.gt(0));
            c.eval(X.gt(1));
        }), u);
        long ms = (System.nanoTime() - from) / 1_000_000;
        System.out.println("S3 T1: time-out 1000 ms, one question of 4000 ms, the check took " + ms + " ms, report "
                + (r.report == null ? null : r.report.getErrorMessage()));
        assertTrue(ms >= 4_000, "the question was cut short: " + ms);
        assertEquals(1, r.started, r.text());
        assertEquals(1, r.s.distinctCompleteGraphs(), r.text());
        assertNull(r.s.unknown(), r.text());
        assertFalse(r.s.exhausted(), r.text());
        assertTrue(r.report != null && r.report.getErrorMessage().contains("timeout"), r.text());
        released(r);
    }

    private static void failingSleep(PathSolver p) {
        int[] n = new int[1];
        p.beforeQuery(() -> {
            if (++n[0] == 1) {
                Thread.sleep(4_000);
            }
        });
    }

    @Test
    void t2_theLimitOfAQuestion() {
        assertEquals(60_000, PathSolver.DEFAULT_LIMIT_MILLIS);
    }

    /** One process with one symbolic condition. */
    public static final class Program implements MpProgram {

        @Override
        public void run() {
            MpProcess.spawn("p", () -> Symbolic.eval(X.gt(0))).await();
        }

        @Override
        public String programName() {
            return "s3-launcher";
        }

        @Override
        public String size() {
            return "1";
        }

        @Override
        public CommunicationModel model() {
            return CommunicationModel.P2P;
        }

        @Override
        public List<String> rolesInSpawnOrder() {
            return List.of("p");
        }
    }

    private static String launch(Path dir, String... more) throws Exception {
        List<String> cmd = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea", "-cp",
                System.getProperty("java.class.path"), MpLauncher.class.getName(), "count", "--program",
                Program.class.getName(), "--seed", "1", "--report-dir", dir.resolve("report").toString()));
        cmd.addAll(List.of(more));
        Path out = dir.resolve("out");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(100, TimeUnit.SECONDS), "the child does not end");
        } finally {
            p.destroyForcibly().waitFor();
        }
        String text = "exit " + p.exitValue() + "\n" + java.nio.file.Files.readString(out);
        System.out.println("S3 launcher " + List.of(more) + ": " + text);
        return text;
    }

    /** P10: the launcher has no option for the solver, so it refuses a condition, and does not count. */
    @Test
    void l1_theLauncher(@TempDir Path dir) throws Exception {
        String plain = launch(dir);
        assertTrue(plain.startsWith("exit 2\n"), plain);
        assertTrue(plain.contains("without a path solver"), plain);
        assertTrue(plain.replaceAll(" +", " ").contains("graphs: 0 distinct complete, 0 distinct blocked"), plain);
        String option = launch(dir, "--solver", "z3");
        assertTrue(option.startsWith("exit 2\n") && option.contains("--solver"), option);
        assertFalse(option.contains("distinct complete"), option);
    }
}
