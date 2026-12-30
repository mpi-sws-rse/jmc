package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Failing candidates in every position, each obligation alone, matching and budgets: S5-TESTS.md 3 to 5. */
class S5CandidateTest {

    @Test
    void f1_errorAtEachLength() {
        for (int j = 1; j <= 4; j++) {
            Counterexample e = ce(failed(errorAt(j), 4, "P[4]"), "P", 4);
            assertEquals(Counterexample.Kind.ERROR_STATE, e.kind());
            assertEquals(j, e.length());
        }
        proved(errorAt(5), 4, 1, 16, 0, 0, 0, 0, 16);
    }

    private static Report one(int i, Tmpl t, String at, Counterexample.Kind kind) {
        Cand c = requestReply().with(i, t).named("F2 " + t);
        Report r = failed(c, 1, at);
        assertEquals(kind, r.results().stream().filter(x -> x.counterexample() != null).findFirst().orElseThrow()
                .counterexample().kind());
        compare(c, 1, -3, 3, true, r);
        return r;
    }

    @Test
    void f2_oneConstraintChanged() {
        Counterexample.Kind no = Counterexample.Kind.NOT_ENTAILED;
        Counterexample.Kind err = Counterexample.Kind.ERROR_STATE;
        SymBool tight = L.plus(1).lt(X);
        Tmpl two = tmpl("T2", st("R", X), st("A", Y));
        Tmpl three = tmpl("T3", st("R", X), st("R", X)).pending(msg("Cl", "ack", Y));
        Counterexample e = ce(one(0, T0.where(L.le(X)), "T0[1, 0]", no), "T0", 1, 0);
        assertEquals(value(e, "l"), value(e, "x"));
        Report r = one(0, T0.where(tight), "T3[1, 0]", no);
        assertTrue(r.initial().answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
        e = ce(one(1, T1.where(L.le(X)), "T1[0, 1]", err), "T1", 0, 1);
        assertEquals(value(e, "l"), value(e, "x"));
        e = ce(one(1, T1.where(tight), "T0[1, 0]", no), "T0", 1, 0);
        assertEquals(value(e, "l").longValueExact() + 1, value(e, "x").longValueExact());
        one(2, two.where(Y.le(X)), "T2[0, 1]", no);
        one(2, two.where(Y.eq(X).and(X.ge(1))), "T1[0, 1]", no);
        one(3, three.where(Y.le(X)), "T3[1, 0]", err);
        one(3, three.where(Y.eq(X).and(X.ge(1))), "T2[0, 1]", no);
    }

    @Test
    void f3_oneTemplateMissing() {
        String[] at = {"T3[1, 0]", "T0[1, 0]", "T1[0, 1]", "T2[0, 1]"};
        for (int i = 0; i < 4; i++) {
            Cand c = requestReply().without(i).named("F3 without T" + i);
            Report r = failed(c, 1, at[i]);
            assertEquals(i == 0, r.initial().answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
            compare(c, 1, -3, 3, true, r);
        }
    }

    @Test
    void f4_otherStrides() {
        Cand c = requestReply().templates(T0);
        failed(c, 1, "T0[1, 0]");
        failed(c, 2, "T0[1, 1]");
        failed(c, 3, "T0[1, 2]");
        proved(c, 8, 9, 9, 1, 1, 1, 1, 1, 1, 1, 1, 1);
    }

    @Test
    void f5_f6_repeatedParameterAndConstant() {
        Cand c = cand("F5", CLIENT, server((s, a) -> eval(a.get(0).gt(s.get(0))) ? st("A", a.get(0).plus(1))
                : State.ERR)).templates(T0, T1, T2, T3);
        assertEquals(Counterexample.Kind.NOT_ENTAILED, ce(failed(c, 1, "T1[0, 1]"), "T1", 0, 1).kind());
        Report r = failed(requestReply().templates(tmpl("T0", st("S", c(1)), st("R", c(0)))), 4, "T0[2, 2]");
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.initial().answer());
    }

    @Test
    void f7_errInATemplate() {
        Cand c = requestReply().templates(T0.where(TRUE), T1.where(TRUE), T2, T3, tmpl("E", st("R", X), State.ERR));
        Report r = run(c, 1);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertEquals(0, r.executions());
    }

    @Test
    void f8_numbersOfData() {
        // A template with one component more, or less, for a state; the same for a message.
        neverProved(run(requestReply().with(0, tmpl("T0", st("S", X, Y), st("R", L)).where(L.lt(X))).init(st("S", c(1)),
                st("R", c(0))), 1));
        neverProved(run(requestReply().with(1, tmpl("T1", st("R", X), st("R", L))
                .pending(msg("Sv", "req", X, Y)).where(L.lt(X))), 1));
        // The program itself changes the number; the template has the smaller one, a prefix, or the larger one.
        Cand more = cand("F8 more", proc("P", st("s", c(0)), s -> COIN, (s, a) -> st("s", s.get(0), c(7))));
        neverProved(run(more.templates(tmpl("a", st("s", X))), 1));
        neverProved(run(more.templates(tmpl("a", st("s", X)), tmpl("b", st("s", X, Y))), 1));
        Cand less = cand("F8 less", proc("P", st("s", c(0), c(0)), s -> COIN, (s, a) -> st("s", s.get(0))));
        neverProved(run(less.templates(tmpl("a", st("s", X, Y))), 1));
        Cand sent = cand("F8 message", proc("P", st("s", c(0)), s -> s.control().equals("s")
                ? Operation.send("Q", val("v", s.get(0), c(7))) : Operation.stop(), (s, a) -> st("z")), idle("Q"));
        neverProved(run(sent.templates(tmpl("a", st("s", X), st("r")),
                tmpl("b", st("z"), st("r")).pending(msg("Q", "v", X))), 1));
    }

    @Test
    void f9_destinationsAndProcesses() {
        Proc p = proc("P", st("s", c(0)), s -> s.control().equals("s") ? Operation.send("Q", val("v", s.get(0)))
                : Operation.stop(), (s, a) -> st("z"));
        Cand c = cand("F9", p, idle("Q"), idle("R"));
        Tmpl a = tmpl("a", st("s", X), st("r"), st("r"));
        Tmpl b = tmpl("b", st("z"), st("r"), st("r"));
        proved(c.templates(a, b.pending(msg("Q", "v", X))), 1, 6, 6, 5, 1);
        assertEquals(Counterexample.Kind.NO_SHAPE_MATCH,
                ce(failed(c.templates(a, b.pending(msg("R", "v", X))), 1, "a[1, 0, 0]"), "a", 1, 0, 0).kind());
        assertEquals(Counterexample.Kind.NO_SHAPE_MATCH,
                ce(failed(c.templates(a, b.pending(msg("Q", "w", X))), 1, "a[1, 0, 0]"), "a", 1, 0, 0).kind());
        // Two processes of one kind, their states exchanged in the second template.
        Proc t = proc("T1", st("u"), s -> s.control().equals("u") ? COIN : Operation.stop(), (s, x) -> st("z"));
        Proc w = proc("T2", st("w"), s -> Operation.stop(), (s, x) -> State.ERR);
        Cand d = cand("F9 states", t, w);
        failed(d.templates(tmpl("a", st("u"), st("w")), tmpl("b", st("w"), st("z"))), 1, "a[1, 0]");
        proved(d.templates(tmpl("a", st("u"), st("w")), tmpl("b", st("z"), st("w"))), 1, 4, 5, 3, 2);
    }

    @Test
    void f10_multisets() {
        Proc p = proc("P", st("s", c(0)), s -> s.control().equals("z") ? Operation.stop()
                : Operation.send("Q", val("v", s.get(0))), (s, a) -> s.control().equals("s") ? st("s2", s.get(0))
                : st("z"));
        Cand c = cand("F10", p, idle("Q"));
        Tmpl a = tmpl("a", st("s", X), st("r"));
        Tmpl b = tmpl("b", st("z"), st("r"));
        proved(c.templates(a, b.pending(msg("Q", "v", X), msg("Q", "v", X))), 2, 6, 6, 4, 1, 1);
        proved(c.templates(a, b.pending(msg("Q", "v", M), msg("Q", "v", N))), 2, 6, 6, 4, 1, 1);
        assertEquals(Counterexample.Kind.NO_SHAPE_MATCH,
                ce(failed(c.templates(a, b.pending(msg("Q", "v", X))), 2, "a[2, 0]"), "a", 2, 0).kind());
        assertEquals(Counterexample.Kind.NOT_ENTAILED, ce(failed(c.templates(a,
                b.pending(msg("Q", "v", M), msg("Q", "v", N)).where(M.lt(N))), 2, "a[2, 0]"), "a", 2, 0).kind());
    }

    @Test
    void o1_alone() {
        Cand c = requestReply().templates(T0.where(L.lt(X).and(X.ge(2)))).named("O1 alone");
        Report r = run(c, 4);
        assertTrue(r.results().stream().allMatch(x -> x.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS), r.toString());
        assertEquals(5, r.executions());
        neverProved(r);
        assertTrue(r.initial().answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.toString());
        assertNull(r.initial().template());
        assertNotNull(r.initial().reason());
    }

    @Test
    void o1_shapesOfTheStart() {
        neverProved(run(requestReply().templates(T1), 1));
        neverProved(run(requestReply().templates(List.of()), 1));
        Cand c = blockedEnd();
        neverProved(run(c.templates(c.templates().get(2)), 1));
        // Right states, but a pending message in the only template of this shape.
        neverProved(run(cand("O1 pending", idle("Q")).templates(tmpl("a", st("r")).pending(msg("Q", "v", X))), 1));
    }

    @Test
    void m1_fiveMessagesReversed() {
        // Five sends of x, x+1, .., x+4; the template lists them in reverse.
        Proc p = proc("P", st("s0", c(0)), s -> s.control().equals("s5") ? Operation.stop()
                : Operation.send("Q", val("v", s.get(0).plus(s.control().charAt(1) - '0'))),
                (s, a) -> st("s" + (s.control().charAt(1) - '0' + 1), s.get(0)));
        Cand c = cand("M1", p, idle("Q"));
        List<Msg> m = new ArrayList<>();
        for (int i = 4; i >= 0; i--) {
            m.add(msg("Q", "v", X.plus(i)));
        }
        Tmpl a = tmpl("a", st("s0", X), st("r"));
        Tmpl b = tmpl("b", st("s5", X), st("r"));
        proved(c.templates(a, b.pending(m.toArray(Msg[]::new))), 5, 12, 12, 7, 1, 1, 1, 1, 1);
        m.set(2, msg("Q", "v", X.plus(3)));
        failed(c.templates(a, b.pending(m.toArray(Msg[]::new))).named("M2"), 5, "a[5, 0]");
    }

    @Test
    void m3_otherKindIsNotReceived() {
        Cand c = cand("M3", proc("P", st("t"), s -> COIN, (s, a) -> st("t")), idle("Q")).templates(
                tmpl("Z", st("t"), st("r")),
                tmpl("Y", st("t"), st("r")).pending(msg("Q", "v", A), msg("Q", "v", B)).where(A.le(B)));
        compare(c, 1, -2, 2, true, proved(c, 1, 4, 6, 2, 4));
    }

    @Test
    void m5_equalPendingMessages() {
        Cand c = cand("M5", proc("Q", st("r"), s -> s.control().equals("r") ? Operation.receive("v") : Operation.stop(),
                (s, a) -> st("q", a.get(0)))).templates(tmpl("0", st("r")),
                tmpl("a", st("r")).pending(msg("Q", "v", X), msg("Q", "v", X)),
                tmpl("b", st("q", X)).pending(msg("Q", "v", X)));
        Report r = proved(c, 1, 3, 4, 2, 2);
        assertEquals(2, r.result("a", 1).executions());
    }

    private static void budgetsOf(int n) {
        for (int k = 1; k <= 4; k++) {
            for (int[] b : budgets(n, k)) {
                Cand c = counted(b);
                Report r = failed(c, k, "start" + Arrays.toString(b));
                assertEquals(Counterexample.Kind.NO_SHAPE_MATCH, ce(r, "start", b).kind());
                assertEquals(k, ce(r, "start", b).length());
                State[] z = new State[n];
                Arrays.fill(z, st("p0"));
                r = run(c.templates(c.templates().get(0), tmpl("stopped", z)), k);
                assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
                assertEquals(1 << k, at(r, "start", b).executionsOfLength(k));
            }
        }
    }

    @Test
    void n1_n2_oneProcess() {
        budgetsOf(1);
    }

    @Test
    void n1_n2_twoProcesses() {
        budgetsOf(2);
    }

    @Test
    void n1_n2_threeProcesses() {
        budgetsOf(3);
    }
}
