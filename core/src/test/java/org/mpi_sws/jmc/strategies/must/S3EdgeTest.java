package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S3Support.count;
import static org.mpi_sws.jmc.strategies.must.S3Support.logs;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.concurrent.TimeUnit;

/** Conditions behind a start or a join, large terms, the solver by configuration. S3-TESTS, section 14, change 4. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3EdgeTest {

    private static final S3Support.Proc RECEIVER = c -> c.tryRecv();

    private static S3Support.Setup oneByOne() {
        S3Support.Setup u = new S3Support.Setup();
        u.oneByOne = true;
        return u;
    }

    /** The item of the false side must keep the edge from the start, or the send revisits a receive before it. */
    @Test
    void j1_j4_theStartEdgeOfACondition() {
        logs(count(prog("J1", RECEIVER, c -> {
            c.eval(X.gt(0));
            c.send(0, SymInt.of(1));
        }), oneByOne(), 2, 0), "[_, ts]", "[_, fs]");
        count(prog("J4", RECEIVER, c -> {
            c.eval(X.gt(0));
            c.choose(2);
            c.eval(Y.gt(0));
            c.send(0, SymInt.of(1));
        }), oneByOne(), 8, 0);
    }

    @Test
    void j2_j3_joinAndMessageOfMain() {
        logs(count(prog("J2", c -> c.eval(X.gt(0)), c -> c.eval(X.gt(1))), oneByOne(), 3, 0),
                "[t, t]", "[t, f]", "[f, f]");
        S3Support.Setup u = new S3Support.Setup();
        u.mainSends = X;
        logs(count(prog("J3", c -> {
            c.eval(X.gt(0));
            c.eval(c.recv().first().gt(1));
        }), u, 3, 0), "[t?9.0t]", "[t?9.0f]", "[f?9.0f]");
    }

    private static void large(String name, java.util.function.Supplier<SymInt> term) {
        count(prog(name, c -> c.eval(term.get().gt(0))), 2, 0);
    }

    @Test
    void q1_deepTerms() {
        for (int n : new int[] {100, 1_000, 5_000, 20_000}) {
            large("Q1/" + n, () -> {
                SymInt t = X;
                for (int i = 0; i < n; i++) {
                    t = t.plus(1);
                }
                return t;
            });
        }
    }

    @Test
    void q2_sharedTerms() {
        large("Q2", () -> {
            SymInt t = X;
            for (int i = 0; i < 60; i++) {
                t = t.plus(t);
            }
            return t;
        });
    }

    private static int byConfiguration(String solver) throws Exception {
        JmcCheckerConfiguration.Builder b = new JmcCheckerConfiguration.Builder().strategyType("must").numIterations(50)
                .reportPath(S3Support.REPORT);
        if (solver != null) {
            b.solver(solver);
        }
        return new JmcModelChecker(b.build()).check(new JmcFunctionalTestTarget("Z", () -> MpProcess.runMain(
                () -> MpProcess.spawn("p", () -> {
                    Symbolic.eval(X.gt(0));
                    Symbolic.eval(X.gt(1));
                }).await()))).getTotalIterations();
    }

    @Test
    void z1_z2_configuration() throws Exception {
        assertEquals(3, byConfiguration("z3"));
        for (String s : new String[] {null, "off"}) {
            Throwable t = assertThrows(Exception.class, () -> byConfiguration(s));
            assertTrue(S3Support.chain(t).contains("without a path solver"), S3Support.chain(t));
        }
        assertEquals(java.util.List.of(), S3Support.solverThreads());
    }
}
