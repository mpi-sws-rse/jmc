package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.strategies.must.S5SolverSeam;

import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/** What must never be called proved, and orders of ids: S5-TESTS.md 8. */
class S5VerdictTest {
    /** The machines here count their calls, which the scan refuses; tested is what the runs detect. */
    @BeforeEach
    void withoutTheScan() {
        S5Support.scan = false;
    }

    @AfterEach
    void withTheScan() {
        S5Support.scan = true;
    }


    private static Cand idle4() {
        return requestReply().templates(T0);
    }

    /** 4.1 whose server computes the answer to a request by this function. */
    private static Cand onRequest(String name, Next f) {
        return cand(name, CLIENT, server(f)).templates(T0, T1, T2, T3);
    }

    @Test
    void r1_oneListenerCallSkipped() {
        Cand c = choice(false, 0, 1, 2);
        int[] needs = {1, 3, 3, 3, 3, 3};
        for (int skip = 0; skip < 4; skip++) {
            int s = skip;
            Report r = run(c.named("R1 " + skip), 5, o -> o.skipListenerCall = s);
            for (int i = 0; i <= 5; i++) {
                assertEquals(needs[i] > skip ? Answer.INTERNAL_ERROR : Answer.PROVED_UNDER_THE_ASSUMPTIONS,
                        r.result("T", i, 5 - i).answer(), "skipped " + skip + ": " + r);
            }
            assertEquals(skip < 3, r.answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
        }
        // The execution that is not looked at is the failing one, and a blocked one.
        Cand bad = requestReply().templates(T0.where(TRUE));
        for (int skip = 0; skip < 2; skip++) {
            int s = skip;
            Report r = run(bad.named("R1 failing " + skip), 4, o -> o.skipListenerCall = s);
            neverProved(r);
            assertTrue(r.result("T0", 3, 1).answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
        }
    }

    @Test
    void r2_iterationLimit() {
        Cand c = choice(false, 0, 1, 2);
        for (int limit = 1; limit <= 2; limit++) {
            int n = limit;
            Report r = run(c.named("R2 " + limit), 5, o -> o.iterationLimit(n));
            assertEquals(Answer.UNKNOWN, r.answer(), r.toString());
            assertEquals(Answer.UNKNOWN, r.result("T", 3, 2).answer());
        }
        Answer exact = run(c.named("R2 3"), 5, o -> o.iterationLimit(3)).answer();
        assertEquals(Answer.UNKNOWN, exact, "the reading that is built: a limit that is reached");
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, run(c.named("R2 4"), 5, o -> o.iterationLimit(4)).answer());
    }

    @Test
    void r3_timeLimit() {
        assertEquals(Answer.UNKNOWN, run(idle4().named("R3 at once"), 4, o -> o.timeLimit(Duration.ofNanos(1))).answer());
        Cand slow = cand("R3 slow", proc("P", st("p"), s -> COIN, (s, a) -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return st("p");
        })).templates(tmpl("a", st("p")));
        Report r = run(slow, 4, o -> o.timeLimit(Duration.ofMillis(600)));
        assertEquals(Answer.UNKNOWN, r.answer(), r.toString());
        assertTrue(r.executions() < 16, r.toString());
    }

    @Test
    void r4_unknownInTheEngine() {
        // Questions: one for the start, and two for each condition that is met. By budget (4,0) .. (0,4).
        int[] questions = {1, 3, 5, 3, 1};
        for (int skip = 0; skip <= 5; skip++) {
            int s = skip;
            Report r = run(idle4().named("R4 " + skip), 4, o -> o.onStrategy = m -> S5SolverSeam.unknownAt(m, s));
            for (int i = 0; i < 5; i++) {
                assertEquals(skip < questions[i] ? Answer.UNKNOWN : Answer.PROVED_UNDER_THE_ASSUMPTIONS,
                        r.result("T0", 4 - i, i).answer(), "question " + skip + ": " + r);
            }
            assertEquals(skip < 5 ? Answer.UNKNOWN : Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer());
        }
    }

    private static int unknownInTheLayer(Cand c, int k) {
        for (int skip = 0; skip < 60; skip++) {
            int s = skip;
            Report r = run(c.named(c.name() + " layer " + skip), k, o -> o.newSolver = () -> S5SolverSeam.unknownAt(s));
            if (r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS) {
                return skip;
            }
            assertTrue(r.answer() == Answer.UNKNOWN || r.answer() == Answer.FAILED, r.toString());
        }
        return 60;
    }

    @Test
    void r4_unknownInTheLayer() {
        int n = unknownInTheLayer(idle4(), 4);
        assertTrue(n >= 2 && n < 60, "T0 has at least two questions, not empty and entailed; the first proved: " + n);
        assertEquals(60, unknownInTheLayer(requestReply().with(0, T0.where(TRUE)), 1), "a wrong PROVED");
        Report r = run(idle4().templates(T0.where(L.lt(X).and(X.lt(L)))), 4,
                o -> o.newSolver = () -> S5SolverSeam.unknownAt(0));
        neverProved(r);
        assertTrue(r.emptyTemplates().isEmpty(), "unknown is not empty: " + r);
    }

    @Test
    void r5_solverDoesNotStart() {
        List<Supplier<RuntimeException>> faults = List.of(() -> new IllegalStateException("s5"),
                () -> S5VerdictTest.<RuntimeException>sneaky(new NoClassDefFoundError("s5")));
        for (Supplier<RuntimeException> f : faults) {
            Report r = null;
            try {
                r = run(idle4().named("R5 layer"), 4, o -> o.newSolver = () -> {
                    throw f.get();
                });
            } catch (IllegalStateException | NoClassDefFoundError e) {
                assertEquals("s5", e.getMessage());
            }
            if (r != null) {
                neverProved(r);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> RuntimeException sneaky(Throwable t) throws T {
        throw (T) t;
    }

    private static int deep(int n) {
        return deep(n + 1) + 1;
    }

    /** Throws one of several things from a transition. */
    private static State fault(int i) {
        switch (i) {
            case 0 -> throw new IllegalStateException("s5");
            case 1 -> S5VerdictTest.<RuntimeException>sneaky(new java.io.IOException("s5"));
            case 2 -> deep(0);
            case 3 -> throw new OutOfMemoryError("s5");
            case 4 -> S5VerdictTest.<RuntimeException>sneaky(new InterruptedException("s5"));
            case 5 -> throw HaltCheckerException.ok();
            case 6 -> throw HaltCheckerException.timeout();
            case 7 -> throw HaltExecutionException.ok();
            case 8 -> throw HaltExecutionException.reexecutionNeeded();
            case 9 -> throw HaltExecutionException.error("s5");
            case 10 -> throw HaltTaskException.blocked(3L);
            case 11 -> throw new HaltTaskException(3L, HaltTaskException.Type.values()[0]);
            default -> {
                return null;
            }
        }
        throw new AssertionError("not reached");
    }

    @Test
    void r6_exceptionInATransition() {
        for (int i = 0; i <= 12; i++) {
            int n = i;
            Report r = run(onRequest("R6 always " + i, (s, a) -> fault(n)), 1);
            neverProved(r);
            assertTrue(r.result("T1", 0, 1).answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, "fault " + i + ": " + r);
            if (i <= 4 || i == 12) {
                assertEquals(Answer.UNSUPPORTED, r.result("T1", 0, 1).answer(), "fault " + i + ": " + r);
            }
            // With K = 4: length 2 at (3, 1), while the client waits.
            Cand c = onRequest("R6 K=4 " + i, (s, a) -> fault(n)).templates(T0);
            r = run(c, 4);
            for (int sv = 1; sv <= 3; sv++) {
                assertTrue(r.result("T0", 4 - sv, sv).answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, "fault " + i + ": " + r);
            }
        }
    }

    @Test
    void r6_exceptionInOneBranch() {
        for (int i = 0; i <= 12; i++) {
            int n = i;
            Cand c = onRequest("R6 branch " + i, (s, a) -> eval(a.get(0).gt(s.get(0))) ? st("A", a.get(0)) : fault(n));
            assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, run(c, 1).answer(), "the branch is impossible");
            Report r = run(c.with(0, T0.where(TRUE)).with(1, T1.where(TRUE)), 1);
            assertTrue(r.result("T1", 0, 1).answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, "fault " + i + ": " + r);
            neverProved(r);
        }
    }

    @Test
    void r7_assertionsInATransition() {
        for (int i = 0; i < 3; i++) {
            int n = i;
            Cand c = onRequest("R7 " + i, (s, a) -> {
                if (n == 0) {
                    check(a.get(0).gt(s.get(0)));
                } else if (!eval(a.get(0).gt(s.get(0)))) {
                    if (n == 1) {
                        throw new AssertionError("s5 own");
                    }
                    return st("err");
                }
                return st("A", a.get(0));
            });
            proved(c, 1, 8, 8, 4, 4);
            Report r = run(c.with(0, T0.where(TRUE)).with(1, T1.where(TRUE)), 1);
            neverProved(r);
            assertEquals(Answer.FAILED, r.result("T1", 0, 1).answer(), r.toString());
            assertEquals(Counterexample.Kind.ERROR_STATE, ce(r, "T1", 0, 1).kind());
        }
    }

    @Test
    void r8_swallowedUnknown() {
        for (boolean guess : new boolean[] {true, false}) {
            Cand c = onRequest("R8 " + guess, (s, a) -> {
                boolean b;
                try {
                    b = eval(a.get(0).gt(s.get(0)));
                } catch (Throwable t) {
                    b = guess;
                }
                return b ? st("A", a.get(0)) : State.ERR;
            });
            assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, run(c, 1).answer());
            for (int skip = 1; skip <= 2; skip++) {
                int s = skip;
                Report r = run(c, 1, o -> o.onStrategy = m -> S5SolverSeam.unknownAt(m, s));
                neverProved(r);
                assertEquals(Answer.UNKNOWN, r.result("T1", 0, 1).answer(), r.toString());
            }
        }
        // The end of the check itself is thrown after the unknown answer has been swallowed.
        Cand ok = onRequest("R8 ok", (s, a) -> {
            try {
                eval(a.get(0).gt(s.get(0)));
            } catch (Throwable t) {
                throw HaltCheckerException.ok();
            }
            return st("A", a.get(0));
        });
        neverProved(run(ok, 1, o -> o.onStrategy = m -> S5SolverSeam.unknownAt(m, 1)));
    }

    @Test
    void r9_extraEventsInATransition() {
        for (int i = 0; i < 3; i++) {
            int n = i;
            Next f = (s, a) -> {
                if (n == 0) {
                    Nondet.chooseIndex(2);
                } else if (n == 1) {
                    Channel.tryRecv(CommunicationModel.ASYN, m -> false);
                } else {
                    try {
                        Nondet.chooseIndex(2);
                    } catch (Throwable t) {
                        return st("A", a.get(0));
                    }
                }
                return st("A", a.get(0));
            };
            Report r = run(onRequest("R9 " + i, f), 1);
            neverProved(r);
            assertTrue(r.result("T1", 0, 1).answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
            // At (3, 1) the extra event makes the length 3, still less than K: only the comparison of the events with the
            // operations can tell.
            r = run(onRequest("R9 K=4 " + i, f).templates(T0), 4);
            neverProved(r);
            assertTrue(r.result("T0", 3, 1).answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
        }
    }

    @Test
    void r10_operationFails() {
        for (int i = 0; i <= 13; i++) {
            int n = i;
            Cand c = cand("R10 " + i, proc("P", st("p"), s -> {
                if (n == 13) {
                    throw new AssertionError("s5");
                }
                fault(n);
                return null;
            }, (s, a) -> st("p"))).templates(tmpl("a", st("p")));
            Report r = run(c, 1);
            neverProved(r);
        }
        // Sends to nobody.
        neverProved(run(cand("R10 nobody", proc("P", st("p"), s -> Operation.send("nobody", val("v")),
                (s, a) -> st("p"))).templates(tmpl("a", st("p"))), 1));
    }

    @Test
    void r11_choicesThatAreNoChoice() {
        neverProved(run(cand("R11 none", proc("P", st("p"), s -> Operation.choose(), (s, a) -> st("p")))
                .templates(tmpl("a", st("p"))), 1));
        // In the second and third step.
        for (int k = 2; k <= 3; k++) {
            int last = k - 1;
            Cand c = cand("R11 step " + k, proc("P", st("p0"), s -> s.control().equals("p" + last)
                    ? Operation.choose(val("i", c(0))) : COIN, (s, a) -> st("p" + (s.control().charAt(1) - '0' + 1)
                    % (last + 1)))).templates(tmpl("a", st("p0")));
            assertEquals(Answer.UNSUPPORTED, run(c, k).answer());
        }
        // The same value twice; a value that is no constant.
        neverProved(run(cand("R11 twice", proc("P", st("p"), s -> Operation.choose(val("i", c(0)), val("i", c(0))),
                (s, a) -> st("p"))).templates(tmpl("a", st("p"))), 1));
        neverProved(run(cand("R11 symbol", proc("P", st("p", c(0)), s -> Operation.choose(val("i", s.get(0)),
                val("i", s.get(0).plus(1))), (s, a) -> st("p", a.get(0)))).templates(tmpl("a", st("p", X))), 1));
    }

    @Test
    void r12_assumeInATransition() {
        for (boolean swallow : new boolean[] {false, true}) {
            Cand c = onRequest("R12 " + swallow, (s, a) -> {
                try {
                    Symbolic.assume(a.get(0).gt(s.get(0)));
                } catch (Throwable t) {
                    if (!swallow) {
                        throw t;
                    }
                }
                return st("A", a.get(0));
            }).with(0, T0.where(TRUE)).with(1, T1.where(TRUE));
            Report r = run(c, 1);
            neverProved(r);
            // The reading that is built; S5-TESTS.md 11, question 1.
            assertEquals(swallow ? Answer.INTERNAL_ERROR : Answer.UNSUPPORTED, r.result("T1", 0, 1).answer());
            neverProved(run(c.templates(T0.where(TRUE)), 4));
        }
    }

    @Test
    void r13_oneAfterTheOther() {
        Cand good = requestReply();
        Cand bad = good.with(0, T0.where(TRUE));
        assertEquals(Answer.FAILED, run(bad, 1).answer());
        proved(good, 1, 8, 8, 4, 4);
        run(good, 1, o -> o.onStrategy = m -> S5SolverSeam.unknownAt(m, 0));
        proved(good, 1, 8, 8, 4, 4);
        neverProved(run(onRequest("R13", (s, a) -> fault(0)), 1));
        proved(good, 1, 8, 8, 4, 4);
        // One program and one list of templates for two runners.
        StateMachineProgram p = good.program();
        List<Template> t = good.built();
        for (int i = 0; i < 2; i++) {
            Report r = new ObligationRunner(p, 1, t).run();
            assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer());
            assertEquals(8, r.executions());
        }
        assertEquals(Answer.FAILED, run(bad, 1).answer());
    }

    @Test
    void r14_otherOrdersOfTheIds() {
        proved(requestReply().order(1, 0), 1, 8, 8, 4, 4);
        proved(requestReply().templates(T0).order(1, 0), 4, 5, 5, 1, 1, 1, 1, 1);
        proved(twoClients(ALL_PHASES).order(2, 0, 1), 1, 45, 46, 18, 28);
        proved(twoClients("II", "QQ", "DD", "QD", "DQ", "IA", "AI").order(2, 0, 1), 2, 42, 45, 9, 18, 18);
        proved(twoClients("II", "QD", "DQ").order(1, 0, 2), 4, 45, 54, 3, 6, 15, 18, 12);
    }

    @Test
    void r15_evidence() {
        SymRange range = new SymRange();
        Cand c = requestReply().templates(T0.where(range.where)).named("R15");
        Report r = failed(c, 4, "T0[2, 2]");
        Counterexample e = ce(r, "T0", 2, 2);
        assertEquals(4, e.length());
        // The numbers of the events are those of the operations; conditions are not counted.
        String steps = String.valueOf(e.fragment().stream().map(x -> x.process() + x.index() + x.kind()
                + (x.kind() == Step.Kind.RECEIVE ? "<-" + x.partner() + x.partnerIndex() : "")).sorted().toList());
        assertEquals("[Cl0SEND, Cl1RECEIVE<-Sv1, Sv0RECEIVE<-Cl0, Sv1SEND]", steps);
        assertTrue(e.toString().contains("unreachable"), e.toString());
        String err = ce(run(requestReply().templates(T0.where(TRUE)), 4), "T0", 3, 1).toString();
        assertTrue(err.contains("unreachable"), err);
    }

    private static final class SymRange {
        final org.mpi_sws.jmc.mp.symbolic.SymBool where = L.lt(X).and(X.le(100));
    }

    @Test
    void p1_eachPairHasItsOwnAnswer() {
        Cand c = cand("P1 unsupported", proc("Cl", st("S", c(1)), s -> clientOp("Sv", "req", s), (s, a) -> {
            if (s.control().equals("R")) {
                throw new IllegalStateException("s5");
            }
            return clientNext(s, a);
        }), server(FRESH)).templates(T0.where(TRUE), T1.where(TRUE), T2, T3);
        Report r = run(c, 1);
        neverProved(r);
        assertEquals(Answer.UNSUPPORTED, r.result("T3", 1, 0).answer(), r.toString());
        assertEquals(Answer.FAILED, r.result("T1", 0, 1).answer(), r.toString());
        assertNotNull(r.result("T1", 0, 1).counterexample());
        assertFalse(r.result("T1", 0, 1).counterexample().values().isEmpty());
        // T0 (1, 0) meets no condition, so its failure is found; T1 (0, 1) and T3 (1, 0) have no answer.
        r = run(requestReply().with(0, T0.where(TRUE)).named("P1 unknown"), 1,
                o -> o.onStrategy = m -> S5SolverSeam.unknownAt(m, 1));
        neverProved(r);
        assertEquals(Answer.FAILED, r.result("T0", 1, 0).answer(), r.toString());
        assertNotNull(r.result("T0", 1, 0).counterexample());
        assertEquals(Answer.UNKNOWN, r.result("T1", 0, 1).answer(), r.toString());
        assertEquals(Answer.UNKNOWN, r.result("T3", 1, 0).answer(), r.toString());
    }

    @Test
    void k_isAtLeastOne() {
        for (int k : new int[] {0, -1}) {
            try {
                neverProved(run(idle4(), k));
            } catch (IllegalArgumentException e) {
                assertNotNull(e.getMessage());
            }
        }
    }
}
