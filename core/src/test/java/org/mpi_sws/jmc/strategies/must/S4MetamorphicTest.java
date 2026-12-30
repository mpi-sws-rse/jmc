package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Z;
import static org.mpi_sws.jmc.strategies.must.S4Support.exact;
import static org.mpi_sws.jmc.strategies.must.S4Support.listed;
import static org.mpi_sws.jmc.strategies.must.S4Support.setup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.strategies.must.S4Support.Row;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Changes of a program that must not change its executions, or change their number as computed. */
@Timeout(value = 1200, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S4MetamorphicTest {

    private static List<Row> rows() {
        List<Row> l = S4Rows.small();
        l.addAll(S4Rows.k());
        return l;
    }

    private static void asked(S4Support.Way way) {
        S4Support.way = way;
        try {
            rows().forEach(r -> exact(r, 6));
        } finally {
            S4Support.way = S4Support.Way.PLAIN;
        }
    }

    @Test
    void m4_theNegatedCondition() {
        asked(S4Support.Way.NEGATED);
    }

    @Test
    void m5_twice() {
        asked(S4Support.Way.TWICE);
    }

    @Test
    void m6_anIndependentCondition() {
        List<S4Support.Role> l = new ArrayList<>(S4Rows.t1().roles());
        l.add(S4Rows.evals("Z", Z.gt(0)));
        exact(S4Support.row("M6", 8, 0, l.toArray(S4Support.Role[]::new)), 6);
    }

    @Test
    void m7_theSplitBase() {
        exact(S4Rows.as("M7-base", 2, 0, S4Rows.t1()).base(X.gt(1)), 6);
        exact(S4Rows.as("M7-notbase", 4, 0, S4Rows.t1()).base(X.gt(1).not()), 6);
        List<S4Support.Role> l = new ArrayList<>(S4Rows.t1().roles());
        l.add(S4Rows.evals("Z", X.gt(1)));
        exact(S4Support.row("M7-extra", 6, 0, l.toArray(S4Support.Role[]::new)), 6);
    }

    @Test
    void m8_noCondition() {
        Row r = S4Support.row("none", 2, 0, S4Rows.R, S4Rows.S);
        S3Support.Run x = S3Support.count(S4Support.prog(r, listed(r), null), 2, 0);
        assertEquals(0, x.questions, x.text());
    }

    /** No question at a send if another deleted event already excludes the revisit, or none is a condition. */
    @Test
    void m_whenIsTheSolverAsked() {
        for (Row r : rows()) {
            S4Support.Deletions d = new S4Support.Deletions();
            S3Support.Run x = exact(r, listed(r), d.watch(setup(r)));
            if (List.of("C1", "T5", "K6", "F6b", "F9b", "D4").contains(r.id())) {
                assertEquals(0, d.asked.get(), x.text());
            } else if (List.of("T1", "T3", "T4").contains(r.id())) {
                assertTrue(d.deleting > 0, x.text());
            }
            assertTrue(x.s.comparisons.get() > 0, x.text());
        }
    }

    /** The contexts of the questions at sends are closed: Z3 holds the one of the graph and at most one more. */
    @Test
    void m_contextsAreClosed() {
        for (Row r : List.of(S4Rows.b7(8, true), S4Rows.c13(), S4Rows.u6(), S4Rows.c15(5))) {
            int[] most = new int[1];
            S4Support.Deletions d = new S4Support.Deletions();
            exact(r, listed(r), d.watch(setup(r).solverMaker(() -> {
                PathSolver p = new PathSolver(JmcRefusal::ownThread);
                Object service = S3Support.field(PathSolver.class, p, "service");
                Map<?, ?> provers = (Map<?, ?>) S3Support.field(SolverService.class, service, "provers");
                p.before(SolverService.Place.ASSERTION, () -> most[0] = Math.max(most[0], provers.size()));
                return p;
            })));
            assertTrue(d.asked.get() > 2 && most[0] <= 2, r.id() + ": " + most[0]);
        }
    }
}
