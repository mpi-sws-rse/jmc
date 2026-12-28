package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.empty;
import static org.mpi_sws.jmc.strategies.must.S3Support.failed;
import static org.mpi_sws.jmc.strategies.must.S3Support.logs;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.symbolic.SymBool;

import java.util.concurrent.TimeUnit;

/** The base constraint. S3-TESTS, section 5. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3BaseTest {

    private static final S3Support.Proc POSITIVE = c -> c.eval(X.gt(0));

    private static S3Support.Setup base(SymBool b) {
        return new S3Support.Setup().base(b);
    }

    @Test
    void e1_e6_satisfiable() {
        logs(count(prog("E1", c -> {
            c.eval(X.gt(0));
            c.eval(X.gt(5));
            c.eval(Y.eq(X));
        }), base(X.eq(5)), 2, 0), "[tft]", "[tff]");
        count(prog("E6", c -> {
            for (int i = 0; i <= 4; i++) {
                c.eval(X.gt(i));
            }
        }), base(X.gt(0).and(X.lt(4))), 3, 0);
    }

    /**
     * Present behaviour, TO CHANGE IN C5: the check ends without an error and with 0 iterations, and only {@code
     * emptyTemplate()} tells that nothing was checked. C5 makes this a loud result.
     */
    @Test
    void e2_e3_e4_unsatisfiable() {
        S3Support.Run r = empty(prog("E2", POSITIVE), X.gt(0).and(X.lt(0)));
        assertEquals(0, r.report.getTotalIterations(), r.text());
        assertNull(r.report.getErrorMessage(), r.text());
        empty(prog("E3", POSITIVE), X.times(2).eq(1));
        empty(prog("E4", POSITIVE), SymBool.of(false));
        empty(prog("E4/choice", c -> c.choose(2)), SymBool.of(false));
        count(prog("E4/true", POSITIVE), base(SymBool.of(true)), 2, 0);
    }

    @Test
    void e5_aProgramWithoutConditions() {
        S3Support.Run r = count(prog("E5", c -> c.choose(3)), base(X.gt(0)), 3, 0);
        assertEquals(1, r.questions, "the base only: " + r.text());
    }

    @Test
    void e7_e8_inEveryIteration() {
        logs(count(prog("E7", POSITIVE, POSITIVE), base(X.gt(0)), 1, 0), "[t, t]");
        logs(count(prog("E8", c -> {
            c.eval(X.gt(0));
            c.eval(Y.gt(0));
        }), base(X.gt(Y)), 3, 0), "[tt]", "[tf]", "[ff]");
    }

    /** S3-API: a base needs a solver, and a mode without symbolic conditions; the program is not started. */
    @Test
    void e9_refused() {
        for (String solver : new String[] {"off", null, "cvc5"}) {
            S3Support.Run r = failed(run(prog("E9/" + solver, c -> c.choose(2)), base(X.gt(0)).solver(solver)),
                    "a base constraint", "not supported");
            assertEquals(0, r.started, r.text());
            assertEquals(0, r.solvers.size(), r.text());
        }
        S3Support.Run r = failed(run(prog("E9/export", c -> c.choose(2)), base(X.gt(0)).roles("p0")),
                "a base constraint", "not supported");
        assertEquals(0, r.started, r.text());
    }
}
