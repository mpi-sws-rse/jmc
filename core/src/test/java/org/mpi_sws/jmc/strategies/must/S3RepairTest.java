package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.failed;
import static org.mpi_sws.jmc.strategies.must.S3Support.field;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;
import static org.mpi_sws.jmc.strategies.must.S3Support.unknown;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The repairs after the review: a failure between the solver and the graph, or at the start of the solver, and what
 * {@code exhausted()} says after a fault. S3-TESTS, section 14, change 6.
 */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3RepairTest {

    private static final List<Supplier<Throwable>> THROWN = List.of(() -> new IllegalStateException("injected"),
            HaltCheckerException::ok, () -> new StackOverflowError("injected"), () -> new OutOfMemoryError("injected"));
    private static final List<MustStrategy.SolverStep> STEPS = List.of(MustStrategy.SolverStep.ANSWERED,
            MustStrategy.SolverStep.KEPT, MustStrategy.SolverStep.APPENDED);

    /** What the process does when a condition throws, and at its end. */
    private enum Program { CATCHES, LETS_THROUGH, CATCHES_AND_SAYS_OK }

    private static final class Watch {
        MustStrategy s;
        PathSolver solver;
        List<Object> before;
        List<Object> after;
        boolean answered;
        int thrownAt;
        final List<String> seen = new ArrayList<>();
    }

    /** One condition of the program; {@code null} if it threw. */
    private static Boolean eval(S3Support.Ctx c, Watch w, SymBool f, boolean catches) {
        List<Object> before = S3StateTest.state(w.s, w.solver);
        try {
            boolean b = c.eval(f);
            w.seen.add("" + b);
            return b;
        } catch (Throwable t) {
            w.seen.add("E");
            if (w.after == null) {
                w.before = before;
                w.after = S3StateTest.state(w.s, w.solver);
                w.answered = !((Map<?, ?>) field(MustStrategy.class, w.s, "answers")).isEmpty();
            }
            if (!catches) {
                throw t;
            }
            return null;
        }
    }

    private static S3Support.Run twoConditions(Program how, Watch w, MustStrategy.SolverStep step, int occurrence,
            Supplier<Throwable> thrown) {
        int[] n = new int[1];
        boolean catches = how != Program.LETS_THROUGH;
        return run(prog("W/" + how + "/" + step + "/" + occurrence, c -> {
            w.seen.clear();
            eval(c, w, X.gt(0), catches);
            Boolean second = eval(c, w, X.le(0), catches);
            c.choose(2);
            JmcAssert.check(second == null || !second, "missed");
            if (how == Program.CATCHES_AND_SAYS_OK && second == null) {
                throw HaltCheckerException.ok();
            }
        }), new S3Support.Setup().solverMaker(() -> w.solver = new PathSolver(JmcRefusal::ownThread)).configure(s -> {
            w.s = s;
            s.mayDisagree = true;
            s.solverHook = at -> {
                if (at == step && ++n[0] == occurrence) {
                    w.thrownAt = s.iterations();
                    S3Support.<RuntimeException>sneak(thrown.get());
                }
            };
        }));
    }

    @Test
    void w1b_withoutAFault() {
        S3Support.Run r = twoConditions(Program.CATCHES, new Watch(), STEPS.get(0), 99, THROWN.get(0));
        failed(r, "missed");
        assertEquals(3, r.started, r.text());
    }

    private static void atEveryStep(Program how) {
        for (MustStrategy.SolverStep step : STEPS) {
            for (int k = 1; k <= 3; k++) {
                for (int t = 0; t < THROWN.size(); t++) {
                    Watch w = new Watch();
                    S3Support.Run r = twoConditions(how, w, step, k, THROWN.get(t));
                    unknown(r);
                    if (t != 1) {
                        assertTrue(r.s.unknown().contains("injected"), r.text());
                    }
                    assertEquals(k == 3 ? 2 : 0, r.s.distinctCompleteGraphs(), r.text());
                    assertEquals(k == 3 ? 2 : 0, w.thrownAt, r.text());
                    List<String> seen = k == 1 ? List.of("E", "E") : k == 2 ? List.of("true", "E")
                            : List.of("false", "E");
                    assertEquals(how == Program.LETS_THROUGH && k == 1 ? List.of("E") : seen, w.seen, r.text());
                    state(w, step, r);
                }
            }
        }
    }

    /** What was done stays; an item and an answer were not made. */
    private static void state(Watch w, MustStrategy.SolverStep step, S3Support.Run r) {
        assertEquals(size(w.before, 0) + (step == MustStrategy.SolverStep.APPENDED ? 1 : 0), size(w.after, 0),
                "the graph: " + r.text());
        assertEquals(w.before.get(1), w.after.get(1), "the stack: " + r.text());
        assertEquals(size(w.before, 2) + (step == MustStrategy.SolverStep.ANSWERED ? 0 : 1), size(w.after, 2),
                "the solver: " + r.text());
        assertFalse(w.answered, r.text());
    }

    private static int size(List<Object> state, int i) {
        return ((List<?>) state.get(i)).size();
    }

    @Test
    void w1_theProgramCatchesIt() {
        atEveryStep(Program.CATCHES);
    }

    @Test
    void w2_theProgramLetsItThrough() {
        atEveryStep(Program.LETS_THROUGH);
    }

    @Test
    void w3_theProgramCatchesItAndEndsTheCheck() {
        atEveryStep(Program.CATCHES_AND_SAYS_OK);
    }

    /** Asked for its text, it looks whether the verdict is recorded already. */
    private static final class Looks extends Error {
        private static final long serialVersionUID = 1L;
        private final transient Supplier<MustStrategy> strategy;
        private final transient List<Boolean> recorded;

        Looks(Supplier<MustStrategy> strategy, List<Boolean> recorded) {
            this.strategy = strategy;
            this.recorded = recorded;
        }

        @Override
        public String toString() {
            recorded.add(strategy.get().unknown() != null);
            throw new StackOverflowError("no room for a text");
        }
    }

    @Test
    void w4_recordedBeforeTheText() {
        for (MustStrategy.SolverStep step : STEPS) {
            Watch w = new Watch();
            List<Boolean> recorded = new ArrayList<>();
            unknown(twoConditions(Program.CATCHES, w, step, 1, () -> new Looks(() -> w.s, recorded)));
            assertTrue(!recorded.isEmpty() && recorded.get(0), step + " " + recorded);
        }
    }

    // ---- F3

    private static final S3Support.Prog R2 = prog("W5", c -> {
        c.eval(X.gt(0));
        c.eval(X.gt(1));
    });

    @Test
    void w5_theStartOfTheSolver() {
        List<Supplier<Throwable>> thrown = List.of(THROWN.get(0), () -> new NoClassDefFoundError("injected"),
                THROWN.get(3));
        for (Supplier<Throwable> t : thrown) {
            for (SymBool base : new SymBool[] {null, X.lt(9)}) {
                noStart(run(R2, new S3Support.Setup().base(base).solverMaker(() -> {
                    S3Support.<RuntimeException>sneak(t.get());
                    return null;
                })), 0);
                for (int k = 1; k <= 3; k++) {
                    int number = k;
                    int[] n = new int[1];
                    noStart(run(R2, new S3Support.Setup().base(base).configure(s -> s.solverHook = at -> {
                        if (at == MustStrategy.SolverStep.RESET && ++n[0] == number) {
                            s.mayDisagree = true;
                            S3Support.<RuntimeException>sneak(t.get());
                        }
                    })), k - 1);
                }
            }
        }
    }

    private static void noStart(S3Support.Run r, int before) {
        unknown(r);
        assertTrue(r.s.unknown().contains("injected"), r.text());
        assertEquals(before, r.started, r.text());
        assertEquals(before, r.s.distinctCompleteGraphs(), r.text());
        if (before == 2) {
            assertTrue(stackIsEmpty(r), "the last item was taken: " + r.text());
        }
    }

    // ---- F2

    private static boolean stackIsEmpty(S3Support.Run r) {
        return ((Collection<?>) field(MustStrategy.class, r.s, "stack")).isEmpty();
    }

    /** Runs with the body of the first process, once with nothing left and once with a choice left. */
    private static void fault(String name, boolean symbolic, Consumer<S3Support.Setup> setup, String text,
            CommunicationModel model, S3Support.Proc... procs) {
        for (boolean left : new boolean[] {false, true}) {
            S3Support.Proc[] all = procs.clone();
            all[0] = c -> {
                if (left) {
                    c.choose(2);
                }
                procs[0].run(c);
            };
            S3Support.Setup u = new S3Support.Setup();
            setup.accept(u);
            check(run(new S3Support.Prog("X/" + name, model, -1, List.of(all)), u), symbolic, text, left);
        }
    }

    private static void check(S3Support.Run r, boolean symbolic, String text, boolean left) {
        failed(r, text);
        assertNull(r.s.unknown(), r.text());
        assertEquals(left, !stackIsEmpty(r), "work is left: " + r.text());
        assertEquals(!symbolic && !left, r.s.exhausted(), r.text());
    }

    private static void symbolic(String name, Consumer<S3Support.Setup> setup, String text, S3Support.Proc... procs) {
        fault(name, true, setup, text, CommunicationModel.ASYN, procs);
    }

    private static final S3Support.Proc CONDITION = c -> c.eval(X.gt(0));

    /** The process waits for ever, so nobody asks for the condition: one blocked graph for each choice. */
    @Test
    void x1_afterABlock() {
        for (String solver : new String[] {"off", null}) {
            S3Support.Run r = run(prog("X/no solver", c -> {
                try {
                    c.recv();
                } finally {
                    c.eval(X.gt(0));
                }
            }), new S3Support.Setup().solver(solver));
            assertNull(r.thrown, r.text());
            assertEquals("(0,1)", r.counts(), r.text());
        }
        for (boolean left : new boolean[] {false, true}) {
            S3Support.Run r = run(prog("X/after a block", c -> {
                if (left) {
                    c.choose(2);
                }
                try {
                    c.recv();
                } finally {
                    c.eval(X.gt(0));
                }
            }), new S3Support.Setup());
            assertNull(r.thrown, r.text());
            assertEquals(left ? "(0,2)" : "(0,1)", r.counts(), r.text());
            assertTrue(r.s.exhausted(), r.text());
        }
    }

    @Test
    void x1_refusals() {
        symbolic("no solver", u -> u.solver("off"), "without a path solver", CONDITION);
        symbolic("export", u -> u.roles("p0"), "in an export", CONDITION);
        symbolic("guard", u -> { }, "inside a receive guard", c -> c.send(1, X),
                c -> c.recv(m -> Symbolic.eval(X.gt(0))));
        symbolic("after a failed assertion", u -> u.configure(s -> s.setAssertionsAsErr(true)),
                "after its failed assertion", c -> {
                    try {
                        JmcAssert.check(false, "failed");
                    } finally {
                        c.eval(X.gt(0));
                    }
                });
        symbolic("legacy", u -> { }, "the legacy symbolic event",
                c -> JmcRuntime.updateEventAndYield(S1RefusalTest.event("SYMBOLIC_EVENT", true)));
        for (boolean left : new boolean[] {false, true}) {
            check(run(prog("X/main", c -> { }), new S3Support.Setup().main(() -> {
                if (left) {
                    Nondet.chooseIndex(2);
                }
                Symbolic.eval(X.gt(0));
            })), true, "evaluated by main", left);
        }
        S3Support.Run base = failed(run(prog("X/base", CONDITION), new S3Support.Setup().solver("off").base(X.gt(0))),
                "a base constraint");
        assertFalse(base.s.exhausted(), base.text());
    }

    private static final S3Support.Proc RECEIVER = c -> {
        c.tryRecv();
        c.eval(X.gt(0));
    };

    @Test
    void x2_revisitAndContradiction() {
        // A refusal up to C3. Since C4: 2 sources x the one outcome that the base leaves.
        S3Support.count(prog("X/revisit", RECEIVER, c -> c.send(0, SymInt.of(1))), new S3Support.Setup().base(X.gt(0)),
                2, 0);
        symbolic("both sides", u -> u.base(X.gt(0)).configure(s -> {
            s.mayDisagree = true;
            s.solverHook = at -> {
                if (at == MustStrategy.SolverStep.KEPT) {
                    long number = (Long) field(MustStrategy.class, s, "solverNumber");
                    ((PathSolver) field(MustStrategy.class, s, "solver")).assertBranch(number, X.gt(0), false);
                }
            };
        }), "no common solution", c -> {
            c.eval(X.gt(0));
            c.eval(X.gt(1));
        });
        S3Support.Run r = run(prog("X/swallowed", RECEIVER, c -> {
            try {
                c.send(0, SymInt.of(1));
            } catch (RuntimeException e) {
                throw HaltCheckerException.ok();
            }
        }), new S3Support.Setup().base(X.gt(0)).configure(s -> s.solverHook = at -> {
            if (at == MustStrategy.SolverStep.DELETED) {
                throw new IllegalStateException("injected");
            }
        }));
        unknown(r);
        assertTrue(r.s.unknown().contains("injected"), r.text());
        assertTrue(stackIsEmpty(r), r.text());
        assertFalse(r.s.exhausted(), r.text());
    }

    private static void drift(String name, boolean symbolic, S3Support.Proc first, S3Support.Proc second) {
        int[] n = new int[1];
        fault(name, symbolic, u -> n[0] = 0, "replay drift", CommunicationModel.ASYN,
                c -> (n[0]++ == 0 ? first : second).run(c));
    }

    @Test
    void x3_drifts() {
        S3Support.Proc choice = c -> c.choose(2);
        S3Support.Proc nothing = c -> { };
        drift("condition, condition", true, CONDITION, c -> c.eval(X.gt(1)));
        drift("condition, choice", true, CONDITION, choice);
        drift("choice, condition", true, choice, CONDITION);
        drift("condition, end", true, CONDITION, nothing);
        // The drift is swallowed and the expected condition follows, so the process ends as the guide says.
        drift("condition, swallowed choice", true, CONDITION, c -> {
            try {
                c.choose(2);
            } catch (RuntimeException e) {
                c.eval(X.gt(0));
            }
        });
        drift("choice, choice", false, choice, c -> c.choose(3));
        drift("choice, end", false, choice, nothing);
        for (boolean symbolic : new boolean[] {true, false}) {
            for (boolean left : new boolean[] {false, true}) {
                int[] n = new int[1];
                check(run(prog("X/no process"), new S3Support.Setup().main(() -> {
                    if (left) {
                        Nondet.chooseIndex(2);
                    }
                    if (n[0]++ == 0) {
                        MpProcess.spawn("q", () -> {
                            if (symbolic) {
                                Symbolic.eval(X.gt(0));
                            } else {
                                Nondet.chooseIndex(2);
                            }
                        }).await();
                    }
                })), symbolic, "replay drift", left);
            }
        }
    }

    /** Faults that concern no condition keep the meaning of main: no work was left. */
    @Test
    void x4_otherFaults() {
        for (String solver : new String[] {"z3", "off"}) {
            fault("MBOX", false, u -> u.solver(solver), "MBOX", CommunicationModel.MBOX, c -> c.send(1, X),
                    c -> { });
            fault("process", false, u -> u.solver(solver), "broken", CommunicationModel.ASYN, c -> {
                throw new IllegalStateException("broken");
            });
            fault("check", false, u -> u.solver(solver), "wrong", CommunicationModel.ASYN,
                    c -> JmcAssert.check(false, "wrong"));
        }
    }
}
