package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S2Support.big;
import static org.mpi_sws.jmc.strategies.must.S2Support.list;
import static org.mpi_sws.jmc.strategies.must.S2Support.model;
import static org.mpi_sws.jmc.strategies.must.S2Support.n;
import static org.mpi_sws.jmc.strategies.must.S2Support.only;
import static org.mpi_sws.jmc.strategies.must.S2Support.p2;
import static org.mpi_sws.jmc.strategies.must.S2Support.v;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.SAT;
import static org.mpi_sws.jmc.strategies.must.PathSolver.Answer.UNSAT;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.PathSolver.Branches;

import java.math.BigInteger;
import java.util.List;

/** Tests 1 to 11: answers and models over the mathematical integers, computed by hand. */
@ExtendWith(S2Support.Clean.class)
class S2ArithmeticTest {

    private final SymInt x = v("x");
    private final SymInt y = v("y");
    private final SymInt z = v("z");
    private PathSolver p;

    @BeforeEach
    void open() {
        p = new PathSolver();
    }

    @AfterEach
    void close() {
        p.close();
    }

    private void unsat(SymBool f) {
        assertEquals(UNSAT, p.sat(f), f.toString());
        assertTrue(p.model(f).values().isEmpty());
    }

    private void valid(SymBool f) {
        assertEquals(new Branches(SAT, UNSAT), p.branches(f), f.toString());
    }

    @Test
    void t01_successorIsLarger() {
        valid(x.lt(x.plus(1)));
        unsat(x.plus(1).eq(x));
        unsat(x.plus(1).le(x));
    }

    @Test
    void t02_doubleBeyondLong() {
        SymBool f = x.times(2).eq(n(p2(63).add(big(2))));
        only(p, f, "x", 4611686018427387905L);
        unsat(f.and(x.ne(4611686018427387905L)));
    }

    @Test
    void t03_divisibility() {
        unsat(x.times(2).eq(1));
        unsat(x.times(3).eq(1));
        unsat(x.times(6).plus(y.times(9)).eq(5));
        model(p, List.of(), x.times(6).plus(y.times(9)).eq(3));
    }

    @Test
    void t04_multiplesOfAWordAreNotZero() {
        unsat(x.times(p2(32)).eq(0).and(x.ne(0)));
        unsat(x.times(p2(64)).eq(0).and(x.ne(0)));
    }

    @Test
    void t05_beyondLong() {
        assertTrue(model(p, List.of(), x.gt(Long.MAX_VALUE)).get("x").compareTo(p2(63)) >= 0);
        assertTrue(model(p, List.of(), x.lt(Long.MIN_VALUE)).get("x").compareTo(p2(63).negate()) < 0);
        only(p, x.negate().eq(n(p2(63))), "x", p2(63).negate());
    }

    @Test
    void t06_largeModels() {
        only(p, x.eq(n(p2(100))), "x", new BigInteger("1267650600228229401496703205376"));
        SymBool f = x.plus(y).eq(n(p2(200))).and(x.minus(y).eq(n(p2(200).subtract(big(2)))));
        only(p, f, "x", p2(200).subtract(big(1)));
        only(p, f, "y", 1);
    }

    @Test
    void t07_noTruncationToInt() {
        only(p, x.gt(Integer.MAX_VALUE).and(x.lt(2147483649L)), "x", 2147483648L);
        only(p, x.eq(4294967296L), "x", 4294967296L);
    }

    @Test
    void t08_integersNotReals() {
        unsat(x.gt(0).and(x.lt(1)));
        unsat(x.times(2).le(7).and(x.gt(3)));
        unsat(x.eq(y.times(2)).and(x.eq(z.times(2).plus(1))));
    }

    @Test
    void t09_operatorsAndSigns() {
        only(p, x.minus(y).eq(5).and(y.eq(7)), "x", 12);
        only(p, x.negate().eq(3), "x", -3);
        only(p, x.times(-3).eq(6), "x", -2);
        valid(x.times(0).eq(0));
        unsat(x.times(0).eq(1));
        only(p, x.gt(3).and(x.lt(5)), "x", 4);
        only(p, x.ge(3).and(x.le(3)), "x", 3);
        only(p, SymInt.of(5).minus(x).eq(2), "x", 3);
    }

    @Test
    void t10_connectives() {
        only(p, x.eq(1).or(x.eq(2)).and(x.ne(1)), "x", 2);
        only(p, x.le(0).or(x.ge(2)).not(), "x", 1);
        SymBool f = x.eq(1).and(y.eq(1)).not().and(x.eq(1)).and(y.ge(1));
        only(p, f, "x", 1);
        assertTrue(model(p, List.of(), f).get("y").compareTo(big(2)) >= 0);
        unsat(f.and(y.lt(2)));
        unsat(x.eq(1).not().not().and(x.eq(1).not()));
    }

    @Test
    void t11_constantConditions() {
        assertEquals(new Branches(SAT, UNSAT), p.branches(SymBool.of(true)));
        assertEquals(new Branches(UNSAT, SAT), p.branches(SymBool.of(false)));
        only(p, SymBool.of(true).and(x.eq(1)), "x", 1);
        unsat(SymBool.of(false).or(x.lt(x)));
        p.reset(SymBool.of(true), list(SymBool.of(false)));
        unsat(SymBool.of(true));
        unsat(x.eq(1));
        p.reset(SymBool.of(false), List.of());
        unsat(x.eq(1));
    }
}
