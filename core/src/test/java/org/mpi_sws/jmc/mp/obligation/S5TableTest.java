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

/** The rows of the C5 table of DESIGN-P1 12, with the values of S5-TESTS.md 1. */
class S5TableTest {

    @Test
    void d1_requestReplyStrideOne() {
        Cand c = requestReply();
        Report r = proved(c, 1, 8, 8, 4, 4);
        for (String at : new String[] {"T0 1 0", "T1 0 1", "T2 0 1", "T3 1 0"}) {
            String[] w = at.split(" ");
            assertEquals(1, r.result(w[0], Integer.parseInt(w[1]), Integer.parseInt(w[2])).executionsOfLength(1), at);
        }
        compare(c, 1, -3, 3, true, r);
    }

    @Test
    void d2_requestReplyStrideFour() {
        Cand c = requestReply().templates(T0);
        Report r = proved(c, 4, 5, 5, 1, 1, 1, 1, 1);
        int[] length = {0, 3, 4, 2, 1};
        for (int i = 0; i <= 4; i++) {
            assertEquals(1, r.result("T0", i, 4 - i).executionsOfLength(length[i]), "client budget " + i);
        }
        compare(c, 4, -3, 3, true, r);
    }

    @Test
    void d3_twoClientsStrideOne() {
        Cand c = twoClients(ALL_PHASES);
        compare(c, 1, 0, 2, true, proved(c, 1, 45, 46, 18, 28));
    }

    @Test
    void d4_twoClientsStrideTwo() {
        Cand c = twoClients("II", "QQ", "DD", "QD", "DQ", "IA", "AI");
        compare(c, 2, 0, 2, true, proved(c, 2, 42, 45, 9, 18, 18));
    }

    @Test
    void d5_twoClientsStrideFour() {
        Cand c = twoClients("II", "QD", "DQ");
        compare(c, 4, 0, 2, true, proved(c, 4, 45, 54, 3, 6, 15, 18, 12));
    }

    @Test
    void d6_serverBeforeTheClients() {
        Report r = run(twoClients("II", "QD", "DQ").order(2, 0, 1), 4);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        Result x = r.result("DQ", 1, 2, 1);
        assertEquals(Answer.UNSUPPORTED, x.answer(), x.toString());
        assertTrue(x.reason().contains("deletes a symbolic condition"), x.reason());
    }

    @Test
    void d7_onlyIdle() {
        Cand c = twoClients("II");
        Report r = both(c, 4, 0, 2, true);
        assertEquals(Answer.FAILED, r.answer(), r.toString());
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.initial().answer());
        for (Result x : r.results()) {
            if (x.answer() == Answer.FAILED) {
                assertEquals(Counterexample.Kind.NO_SHAPE_MATCH, x.counterexample().kind(), x.toString());
                assertEquals(4, x.counterexample().length());
            }
        }
    }

    @Test
    void d8_tokenStrideOne() {
        Cand c = token();
        compare(c, 1, -3, 3, true, proved(c, 1, 8, 8, 4, 4));
    }

    @Test
    void d8_tokenStrideFour() {
        Cand c = token();
        c = c.templates(c.templates().get(0));
        compare(c, 4, -3, 3, true, proved(c, 4, 5, 5, 1, 1, 1, 1, 1));
    }

    @Test
    void d9a_d15_noConstraintInT0AndT1() {
        Cand c = requestReply().with(0, T0.where(TRUE)).with(1, T1.where(TRUE));
        Report r = failed(c, 1, "T1[0, 1]");
        Counterexample e = ce(r, "T1", 0, 1);
        assertEquals(Counterexample.Kind.ERROR_STATE, e.kind());
        assertEquals(1, e.length());
        assertTrue(value(e, "x").compareTo(value(e, "l")) <= 0, e.toString());
        compare(c, 1, -3, 3, true, r);
    }

    @Test
    void d9b_onlyShortFragmentsFail() {
        Cand c = requestReply().templates(T0.where(TRUE));
        Report r = failed(c, 4, "T0[3, 1]", "T0[2, 2]", "T0[1, 3]");
        for (int i = 1; i <= 3; i++) {
            Counterexample e = ce(r, "T0", i, 4 - i);
            assertEquals(Counterexample.Kind.ERROR_STATE, e.kind());
            assertEquals(2, e.length());
        }
        compare(c, 4, -3, 3, true, r);
    }

    @Test
    void d9c_entailment() {
        Cand c = requestReply().with(0, T0.where(TRUE));
        Report r = failed(c, 1, "T0[1, 0]");
        Counterexample e = ce(r, "T0", 1, 0);
        assertEquals(Counterexample.Kind.NOT_ENTAILED, e.kind());
        assertTrue(value(e, "x").compareTo(value(e, "l")) <= 0, e.toString());
        compare(c, 1, -3, 3, true, r);
    }

    private static Cand choose(int n) {
        SymInt[] v = {c(0), c(1)};
        return cand("10.2 with " + n,
                proc("P", st("s0"), s -> {
                    if (s.control().equals("s0")) {
                        return n == 1 ? Operation.choose(val("i", v[0]))
                                : Operation.choose(val("i", v[0]), val("i", v[1]));
                    }
                    return Operation.send("Z", val("u"));
                }, (s, a) -> s.control().equals("s0") ? st("s1") : State.ERR),
                proc("Z", st("z"), s -> Operation.stop(), (s, a) -> State.ERR)).templates(tmpl("s0", st("s0"), st("z")));
    }

    @Test
    void d12_oneElementChoice() {
        for (int k = 1; k <= 3; k++) {
            Report r = run(choose(1), k);
            assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
            assertEquals(Answer.UNSUPPORTED, r.result("s0", k, 0).answer());
        }
    }

    @Test
    void d13_twoElementChoice() {
        Counterexample e = ce(failed(choose(2), 1, "s0[1, 0]"), "s0", 1, 0);
        assertEquals(Counterexample.Kind.NO_SHAPE_MATCH, e.kind());
        assertEquals(1, e.length());
        assertEquals(Counterexample.Kind.ERROR_STATE, ce(failed(choose(2), 2, "s0[2, 0]"), "s0", 2, 0).kind());
    }
}
