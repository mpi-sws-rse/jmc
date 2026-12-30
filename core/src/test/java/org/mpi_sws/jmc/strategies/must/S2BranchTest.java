package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Validity.INVALID;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Validity.VALID;
import static org.mpi_sws.jmc.strategies.must.S2Support.TRUE;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.c;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.model;
import static org.mpi_sws.jmc.strategies.must.S2Support.only;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Answer;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;

import java.math.BigInteger;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** Tests 12 to 19 and 24: outcomes under kept conditions, canonical outcomes, entailment. */
@ExtendWith(S2Support.Clean.class)
class S2BranchTest {

    private static final SymInt X = v("x");
    private static final SymInt Y = v("y");
    private static final SymInt Z = v("z");

    private PathSolver p;

    @BeforeEach
    void open() {
        p = new PathSolver();
    }

    @AfterEach
    void close() {
        p.close();
    }

    private record Row(List<MpLabel.Constraint> kept, SymBool formula, Answer whenTrue, Answer whenFalse) {
        void check(PathSolver p) {
            p.reset(TRUE, kept);
            assertEquals(new Branches(whenTrue, whenFalse), p.branches(formula), toString());
        }
    }

    private static final List<Row> TABLE = List.of(
            new Row(list(), X.gt(0), SAT, SAT),
            new Row(list(X.gt(0)), X.gt(1), SAT, SAT),
            new Row(list(X.gt(0)), X.gt(0), SAT, UNSAT),
            new Row(list(X.gt(0)), X.ge(1), SAT, UNSAT),
            new Row(list(X.gt(0)), X.lt(0), UNSAT, SAT),
            new Row(List.of(c(X.gt(0), false)), X.gt(0), UNSAT, SAT),
            new Row(List.of(c(X.gt(0), true), c(X.gt(1), false)), X.eq(1), SAT, UNSAT),
            new Row(list(X.gt(0), Y.eq(X.plus(1))), Y.gt(1), SAT, UNSAT),
            new Row(list(X.gt(0)), Y.gt(0), SAT, SAT),
            new Row(list(X.gt(0), X.lt(0)), X.eq(1), UNSAT, UNSAT),
            new Row(list(X.gt(0), X.lt(0)), Y.eq(1), UNSAT, UNSAT));

    @Test
    void t12_bothOutcomes() {
        TABLE.forEach(r -> r.check(p));
    }

    @Test
    void t13_theOutcomeFalseKeepsTheNegation() {
        p.assertBranch(X.gt(0), false);
        assertEquals(UNSAT, p.sat(X.gt(0)));
        assertEquals(SAT, p.sat(X.le(0)));
        p.assertBranch(X.lt(0), false);
        assertEquals(UNSAT, p.sat(X.ne(0)));
        assertEquals(SAT, p.sat());
        only(p, TRUE.and(X.eq(X)), "x", 0);
    }

    /** The procedure of DESIGN-P1 4.2, on a context of its own. */
    private boolean canonical(List<MpLabel.Constraint> kept, List<MpLabel.Constraint> deleted) {
        try (PathSolver s = p.newContext(TRUE, kept)) {
            for (MpLabel.Constraint d : deleted) {
                if (d.taken() != (s.sat(d.formula()) == SAT)) {
                    return false;
                }
                s.assertBranch(d.formula(), d.taken());
            }
            return true;
        }
    }

    @Test
    void t14_canonicalOutcomes() {
        // The main conditions contradict all of it, and must not matter.
        p.reset(X.eq(77), List.of());
        assertTrue(canonical(List.of(), List.of(c(X.gt(0), true), c(X.lt(0), false))));
        assertTrue(canonical(list(X.le(0)), List.of(c(X.gt(0), false), c(X.lt(0), true))));
        assertEquals(false, canonical(list(X.le(0)), List.of(c(X.gt(0), false), c(X.lt(0), false))));
        assertEquals(false, canonical(List.of(), List.of(c(X.gt(0), false), c(X.lt(0), true))));
        assertEquals(UNSAT, p.sat(X.ne(77)));
        assertEquals(SAT, p.sat(X.eq(77)));
    }

    @Test
    void t15_aSecondContextDoesNotDisturbTheFirst() {
        p.assertBranch(X.gt(0), true);
        p.push();
        p.assertBranch(X.lt(10), true);
        PathSolver s = p.newContext(X.lt(0), List.of());
        SymBool f = X.eq(-1);
        for (int i = 0; i < 3; i++) {
            assertEquals(SAT, s.sat(f));
            assertEquals(UNSAT, p.sat(f));
            assertEquals(UNSAT, p.sat(f));
            assertEquals(SAT, s.sat(f));
        }
        s.push();
        s.assertBranch(X.eq(-5), true);
        assertEquals(UNSAT, s.sat(f));
        p.pop();
        assertEquals(SAT, p.sat(X.eq(10)));
        s.pop();
        assertEquals(SAT, s.sat(f));
        s.reset(TRUE, List.of());
        assertEquals(UNSAT, p.sat(f));
        PathSolver third = p.newContext(X.eq(3), List.of());
        s.close();
        s.close();
        assertEquals(UNSAT, p.sat(f));
        assertEquals(SAT, p.sat(X.eq(1)));
        assertEquals(UNSAT, third.sat(X.eq(1)));
        assertEquals(SAT, third.sat(X.eq(3)));
        assertEquals("the path solver is closed",
                org.junit.jupiter.api.Assertions.assertThrows(PathSolver.Failure.class, () -> s.sat(f)).getMessage());
        // third is left open: the close of p ends it.
        p.close();
        org.junit.jupiter.api.Assertions.assertThrows(PathSolver.Failure.class, third::sat);
        third.close();
    }

    private void entails(SymBool conclusion, SymBool... premises) {
        p.reset(TRUE, list(premises));
        assertEquals(VALID, p.entails(conclusion), conclusion.toString());
    }

    /** The conclusion does not follow; returns a counter-model. */
    private Map<String, BigInteger> refuted(SymBool conclusion, SymBool... premises) {
        p.reset(TRUE, list(premises));
        assertEquals(INVALID, p.entails(conclusion), conclusion.toString());
        return model(p, List.of(premises), conclusion.not());
    }

    private void unique(Map<String, BigInteger> m, String a, long av, String b, long bv) {
        assertEquals(Map.of(a, big(av), b, big(bv)), m);
        assertEquals(UNSAT, p.sat(v(a).eq(av).and(v(b).eq(bv)).not()
                .and(lastConclusion.not())));
    }

    private SymBool lastConclusion;

    @Test
    void t16_entailed() {
        entails(X.le(Z), X.le(Y), Y.le(Z));
        entails(v("m").gt(v("l0")), v("m").gt(v("l")), v("l").ge(v("l0")));
        entails(v("m").ge(1), v("n").ge(0), v("m").eq(v("n").plus(1)));
        entails(X.le(Y).and(Y.le(X)), X.eq(Y));
        entails(X.ge(1), X.ge(0), X.ne(0));
        entails(X.le(3), X.times(2).le(7));
    }

    @Test
    void t17_theSumOfTwoBounds() {
        SymBool[] k = {X.plus(Y).le(10), X.minus(Y).le(4)};
        entails(X.le(7), k);
        lastConclusion = X.le(6);
        unique(refuted(lastConclusion, k), "x", 7, "y", 3);
    }

    @Test
    void t18_uniqueCounterModels() {
        SymInt l = v("l");
        SymInt m = v("m");
        lastConclusion = m.ge(2);
        unique(refuted(lastConclusion, m.gt(l), l.ge(0)), "l", 0, "m", 1);
        Map<String, BigInteger> r = refuted(X.plus(1).le(Integer.MAX_VALUE), X.ge(0), X.le(Integer.MAX_VALUE));
        assertEquals(Map.of("x", big(Integer.MAX_VALUE)), r);
    }

    @Test
    void t19_notEntailedAndVacuous() {
        Map<String, BigInteger> r = refuted(X.lt(Y), X.le(Y));
        assertEquals(r.get("x"), r.get("y"));
        assertTrue(refuted(X.le(X.times(2))).get("x").signum() < 0);
        entails(X.eq(X.plus(1)), X.gt(0), X.lt(0));
    }

    @Test
    void t24_theAnswerDoesNotDependOnTheHistory() {
        for (int seed = 0; seed < 20; seed++) {
            List<Integer> order = IntStream.range(0, 4 * TABLE.size()).boxed().collect(Collectors.toList());
            Collections.shuffle(order, new Random(seed));
            for (int i : order) {
                TABLE.get(i % TABLE.size()).check(p);
            }
        }
    }
}
