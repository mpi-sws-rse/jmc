package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;
import static org.mpi_sws.jmc.strategies.must.S3Support.unknown;
import static org.mpi_sws.jmc.strategies.must.S4Support.exact;
import static org.mpi_sws.jmc.strategies.must.S4Support.listed;
import static org.mpi_sws.jmc.strategies.must.S4Support.orders;
import static org.mpi_sws.jmc.strategies.must.S4Support.prog;
import static org.mpi_sws.jmc.strategies.must.S4Support.role;
import static org.mpi_sws.jmc.strategies.must.S4Support.setup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.strategies.must.S4Support.Row;

import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** A question that is not decided, at every place, never gives a run that looks complete. S4-TESTS.md, section 9. */
@Timeout(value = 1200, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S4UnknownTest {

    /** The solver itself answers "unknown" at question k, from 1. */
    private static Consumer<S3Support.Recorder> undecided(int k) {
        return s -> {
            var inner = s.newSolver;
            s.newSolver = () -> {
                PathSolver p = inner.get();
                p.injectUnknown(k - 1);
                return p;
            };
        };
    }

    private static int stack(S3Support.Run r) {
        return ((Deque<?>) S3Support.field(MustStrategy.class, r.s, "stack")).size();
    }

    private static void everyQuestion(Row r, List<Integer> o) {
        int n = exact(r, o, setup(r)).questions;
        for (int k = 1; k <= n; k++) {
            S3Support.Run a = unknown(run(prog(r, o, null), setup(r).faultAt(k, new IllegalStateException("s4"))));
            S3Support.Run b = unknown(run(prog(r, o, null), setup(r).configure(undecided(k))));
            assertTrue(a.s.iterations() <= r.complete() + r.blocked(), a.text());
            assertEquals(a.counts(), b.counts(), b.text());
        }
        assertEquals(n, exact(r, o, setup(r).faultAt(n + 1, new IllegalStateException("s4"))).questions);
    }

    /** M: the questions at sends. The tool asks also for a condition that is true. */
    @Test
    void u1_t1() {
        Row r = S4Rows.t1();
        for (List<Integer> o : orders(r, 2)) {
            everyQuestion(r, o);
        }
        int[] complete = {0, 0, 0, 1, 1, 3};
        for (int k = 1; k <= 6; k++) {
            S3Support.Run x = unknown(run(prog(r, listed(r), null), setup(r).configure(undecided(k))));
            assertEquals(complete[k - 1], x.s.distinctCompleteGraphs(), x.text());
            if (k == 3) {
                assertEquals(1, stack(x), "only the other side of the condition: " + x.text());
                assertTrue(x.s.unknown().contains("deleted symbolic condition"), x.text());
            }
        }
    }

    @Test
    void u2_otherPrograms() {
        List<Row> rows = new ArrayList<>(S4Rows.t());
        rows.addAll(S4Rows.a());
        rows.addAll(S4Rows.b());
        rows.addAll(S4Rows.c());
        rows.addAll(S4Rows.d());
        rows.addAll(S4Rows.e());
        rows.addAll(S4Rows.k());
        rows.forEach(r -> everyQuestion(r, listed(r)));
    }

    @Test
    void u3_whatIsThrown() {
        Row r = S4Rows.t1();
        for (Throwable t : List.of(new PathSolver.Failure("s4", null), new RuntimeException("s4"),
                new AssertionError("s4"), new StackOverflowError("s4"), new OutOfMemoryError("s4"),
                HaltCheckerException.error("s4"), HaltCheckerException.ok())) {
            unknown(run(prog(r, listed(r), null), setup(r).faultAt(3, t)));
            unknown(run(prog(r, listed(r), null), setup(r).faultAt(6, t)));
            unknown(run(prog(r, listed(r), null), setup(r).configure(s -> s.solverHook = step -> {
                if (step == MustStrategy.SolverStep.DELETED) {
                    S3Support.<RuntimeException>sneak(t);
                }
            })));
            exact(r, listed(r), setup(r));
        }
    }

    /** The program catches what is thrown at its send. */
    @Test
    void u4_caught() {
        for (int how = 0; how < 4; how++) {
            int end = how;
            Row r = S4Support.row("T1", 4, 0, S4Rows.t1().roles().get(0), role("S", w -> {
                try {
                    w.send("R");
                } catch (Throwable t) {
                    if (end == 1) {
                        throw HaltCheckerException.ok();
                    } else if (end == 2) {
                        w.send("R");
                    } else if (end == 3) {
                        throw new IllegalStateException("of the program");
                    }
                }
            }));
            exact(r, listed(r), setup(r));
            for (int k : new int[] {3, 6}) {
                S3Support.Run x = run(prog(r, listed(r), null), setup(r).configure(undecided(k)));
                assertFalse(x.s.exhausted(), x.text());
                // Also if the program says that all is well: a failure of the strategy that it catches fails the check.
                assertNotNull(x.thrown, x.text());
                assertNotNull(x.s.unknown(), x.text());
                assertTrue(x.s.unknown().contains("deleted symbolic condition"), x.text());
                assertEquals(k == 3 ? 0 : 3, x.s.distinctCompleteGraphs(), x.text());
                S3Support.released(x);
            }
        }
    }

    @Test
    void u5_beforeTheViolation() {
        Row r = S4Rows.d5();
        S3Support.Run x = unknown(run(prog(r, listed(r), null), setup(r).configure(undecided(3))));
        assertFalse(S3Support.chain(x.thrown).contains("late"), x.text());
    }

    /** The first execution has two candidates; 2 + 2 questions for the conditions, then 2 + 1. */
    @Test
    void u6_theSecondCandidate() {
        Row r = S4Rows.u6();
        for (int k = 5; k <= 7; k++) {
            S3Support.Run x = unknown(run(prog(r, listed(r), null), setup(r).configure(undecided(k))));
            assertEquals(0, x.s.distinctCompleteGraphs(), x.text());
        }
        everyQuestion(r, listed(r));
    }

    @Test
    void u7_theTimeLimit() {
        Row r = S4Rows.t1();
        S3Support.Run x = unknown(run(prog(r, listed(r), null),
                setup(r).solverMaker(() -> new PathSolver(2_000, 20_000, JmcRefusal::ownThread)).configure(s -> {
                    var inner = s.newSolver;
                    int[] asked = new int[1];
                    s.newSolver = () -> {
                        PathSolver p = inner.get();
                        p.beforeQuery(() -> {
                            if (++asked[0] == 3) {
                                Thread.sleep(3_000);
                            }
                        });
                        return p;
                    };
                })));
        assertTrue(x.s.unknown().contains(X.gt(0).toString()), x.text());
        exact(r, listed(r), setup(r));
    }
}
