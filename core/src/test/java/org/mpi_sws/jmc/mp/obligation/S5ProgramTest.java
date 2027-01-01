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

/** My programs, S5-TESTS.md 2. */
class S5ProgramTest {

    @Test
    void g1a_pairStrideOne() {
        compare(pair(), 1, -2, 2, true, proved(pair(), 1, 14, 15, 6, 9));
    }

    @Test
    void g1b_pairStrideSix() {
        Cand c = pair().templates(pair().templates().get(0));
        for (Cand x : new Cand[] {c, c.order(1, 0)}) {
            compare(x, 6, -2, 2, true, proved(x, 6, 7, 11, 1, 0, 2, 2, 2, 2, 2));
        }
    }

    private static void v3(Counterexample.Kind kind, Msg... pending) {
        Cand c = pair();
        Report r = both(c.with(3, c.templates().get(3).pending(pending)), 1, -2, 2, true);
        assertEquals(Answer.FAILED, r.result("V1", 1, 0).answer(), r.toString());
        assertEquals(kind, ce(r, "V1", 1, 0).kind());
        neverProved(r);
    }

    @Test
    void g1c_to_f_otherPendingMessages() {
        Msg v = msg("C", "v", X);
        v3(Counterexample.Kind.NOT_ENTAILED, v, v);
        v3(Counterexample.Kind.NOT_ENTAILED, v, msg("C", "v", X.plus(2)));
        v3(Counterexample.Kind.NO_SHAPE_MATCH, v, msg("C", "v", X.plus(1)), v);
        v3(Counterexample.Kind.NO_SHAPE_MATCH, v);
        v3(Counterexample.Kind.NO_SHAPE_MATCH);
    }

    @Test
    void g1g_h_remainingMessage() {
        Cand c = pair();
        Tmpl v4 = c.templates().get(4);
        failed(c.with(4, v4.where(M.eq(X).and(N.eq(X.plus(1))))), 1, "V3[0, 1]");
        Report r = failed(c.with(4, v4.where(TRUE)), 1, "V4[0, 1]");
        Counterexample e = ce(r, "V4", 0, 1);
        assertEquals(Counterexample.Kind.ERROR_STATE, e.kind());
        assertEquals(value(e, "m"), value(e, "n"));
    }

    @Test
    void g2_realBug() {
        Report r = failed(bug(TRUE), 4, "T0[3, 1]", "T0[2, 2]", "T0[1, 3]");
        assertTrue(value(ce(r, "T0", 3, 1), "x").longValueExact() >= 4);
        r = failed(bug(X.le(3)), 4, "T0[2, 2]");
        Counterexample e = ce(r, "T0", 2, 2);
        assertEquals(Counterexample.Kind.NOT_ENTAILED, e.kind());
        assertEquals(3, value(e, "x").longValueExact());
        both(bug(X.le(3)), 4, 0, 5, true);
    }

    @Test
    void g3_blockedEnd() {
        Cand c = blockedEnd();
        compare(c, 1, -2, 2, true, proved(c, 1, 6, 6, 4, 2));
        Cand two = c.without(1);
        compare(two, 2, -2, 2, true, proved(two, 2, 6, 6, 4, 1, 1));
        assertEquals(Counterexample.Kind.NO_SHAPE_MATCH, ce(failed(c.without(2), 1, "b[0, 1]"), "b", 0, 1).kind());
    }

    @Test
    void g4_choice() {
        compare(choice(false, 0, 1, 2), 5, -2, 2, true, proved(choice(false, 0, 1, 2), 5, 6, 16, 1, 3, 3, 3, 3, 3));
        for (Cand c : new Cand[] {choice(true, 0, 1, 2), choice(false, -1, 0)}) {
            Report r = failed(c, 5, "T[4, 1]", "T[3, 2]", "T[2, 3]");
            Counterexample e = ce(r, "T", 4, 1);
            assertEquals(Counterexample.Kind.ERROR_STATE, e.kind());
            assertEquals(3, e.length());
            assertEquals(value(e, "l"), value(e, "x"));
            compare(c, 5, -2, 2, true, r);
        }
    }

    @Test
    void g5a_pollingStrideOne() {
        compare(polling(false), 1, -2, 2, true, proved(polling(false), 1, 8, 9, 2, 7));
    }

    @Test
    void g5b_pollingLargerStride() {
        compare(polling(false), 2, -2, 2, true, proved(polling(false), 2, 12, 16, 2, 3, 11));
        compare(polling(false), 3, -2, 2, true, proved(polling(false), 3, 16, 26, 2, 3, 5, 16));
        compare(polling(false), 4, -2, 2, true, proved(polling(false), 4, 20, 40, 2, 3, 5, 7, 23));
    }

    @Test
    void g5c_d_pollingFails() {
        neverProved(both(polling(false).templates(T0), 4, -2, 2, true));
        Report r = failed(polling(true), 1, "T0[0, 1]", "T1[0, 1]", "T3[0, 1]");
        assertEquals(Counterexample.Kind.ERROR_STATE, ce(r, "T1", 0, 1).kind());
    }

    @Test
    void g6_clamp() {
        compare(clamp(0), 1, -2, 5, true, proved(clamp(0), 1, 1, 3, 0, 3));
        compare(clamp(0), 2, -2, 5, true, proved(clamp(0), 2, 1, 7, 0, 0, 7));
        compare(clamp(0), 3, -2, 5, true, proved(clamp(0), 3, 1, 16, 0, 0, 0, 16));
        Counterexample e = ce(failed(clamp(-1), 1, "C[1]"), "C", 1);
        assertEquals(0, value(e, "x").longValueExact());
    }

    @Test
    void g7_swap() {
        Counterexample e = ce(failed(swap(A.le(B)), 1, "S[1]"), "S", 1);
        assertTrue(value(e, "a").compareTo(value(e, "b")) < 0, e.toString());
        proved(swap(A.ne(B)), 1, 1, 2, 0, 2);
        proved(swap(TRUE), 1, 1, 2, 0, 2);
        proved(swap(A.le(B)), 2, 1, 4, 0, 0, 4);
    }

    @Test
    void g9_disjunctionOverBijections() {
        compare(theta(M.le(N)), 2, -2, 2, true, proved(theta(M.le(N)), 2, 6, 6, 4, 1, 1));
        Counterexample e = ce(failed(theta(M.lt(N)), 2, "Z0[2, 0]"), "Z0", 2, 0);
        assertEquals(value(e, "a"), value(e, "b"));
    }

    @Test
    void g10_disjunctionOverTemplates() {
        compare(union(1), 1, -2, 2, true, proved(union(1), 1, 6, 6, 5, 1));
        Counterexample e = ce(failed(union(2), 1, "a[1, 0]"), "a", 1, 0);
        assertEquals(1, value(e, "a").longValueExact());
    }
}
