package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.failed;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;
import static org.mpi_sws.jmc.strategies.must.S4Support.exact;
import static org.mpi_sws.jmc.strategies.must.S4Support.listed;
import static org.mpi_sws.jmc.strategies.must.S4Support.setup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.strategies.must.S4Support.Row;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** A strategy object serves one check; a drift with a condition left is no complete run. S4-TESTS.md, section 17. */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S4ReuseTest {

    private static final String USED = "must: this strategy object was used for a check before";

    private static S3Support.Run first(Row r, S3Support.Setup u) {
        return run(S4Support.prog(r, listed(r), null), u);
    }

    /** Two more checks with the object of a check that has ended. */
    private static void refusedAgain(String how, S3Support.Run r) {
        assertFalse(S3Support.chain(r.thrown).contains(USED), r.text());
        int solvers = r.solvers.size();
        int iterations = r.s.iterations();
        r.s.newSolver = () -> {
            throw new AssertionError("a solver for a refused check");
        };
        for (int k = 0; k < 2; k++) {
            int[] started = new int[1];
            Throwable t = assertThrows(Throwable.class, () -> new JmcModelChecker(
                    new JmcCheckerConfiguration.Builder().strategyType("must").strategyConstructor(c -> r.s)
                            .numIterations(100).seed(1L).reportPath(S3Support.REPORT).build())
                    .check(new JmcFunctionalTestTarget("again", () -> {
                        started[0]++;
                        MpProcess.runMain(() -> { });
                    })), how);
            System.out.println("S4 reuse after " + how + ": kind " + r.s.failureKind() + ", unknown "
                    + (r.s.unknown() != null) + ", " + r.counts() + ", " + S3Support.chain(t));
            assertTrue(S3Support.chain(t).contains(USED), how + ": " + S3Support.chain(t));
            assertEquals(0, started[0], how);
            assertFalse(r.s.exhausted(), how);
            assertEquals(iterations, r.s.iterations(), how);
            assertEquals(solvers, r.solvers.size(), how);
        }
        JmcModelCheckerReport report = new JmcModelCheckerReport(S3Support.REPORT);
        assertThrows(Exception.class, () -> r.s.initIteration(0, report), how);
        r.s.resetIteration(0);
        r.s.teardown(report);
        assertEquals(0, report.getBlockedIterations(), how);
        assertFalse(r.s.exhausted(), how);
    }

    private static IterationListener listener(boolean goOn) {
        return f -> goOn;
    }

    @Test
    void v1_afterACompleteCheck() {
        Row t1 = S4Rows.t1();
        refusedAgain("complete", exact(t1, listed(t1), setup(t1)));
        Row d2 = S4Rows.d().get(1);
        refusedAgain("blocked graphs", exact(d2, listed(d2), setup(d2)));
    }

    @Test
    void v2_v7_afterAFailure() {
        Row d5 = S4Rows.d5();
        refusedAgain("a failed process", failed(first(d5, setup(d5)), "late"));
        Row t1 = S4Rows.t1();
        refusedAgain("a failed main", failed(first(t1, setup(t1).main(() -> {
            throw new AssertionError("of main");
        })), "of main"));
    }

    @Test
    void v3_afterARefusal() {
        Row t1 = S4Rows.t1();
        refusedAgain("no solver", failed(first(t1, setup(t1).solver("off")), "without a path solver"));
        S3Support.Run empty = first(t1, setup(t1).base(X.gt(0).and(X.lt(0))));
        assertNotNull(empty.thrown, empty.text());
        refusedAgain("an empty base", empty);
    }

    @Test
    void v4_v5_afterNoVerdict() {
        Row t1 = S4Rows.t1();
        for (int k : new int[] {1, 3}) {
            refusedAgain("unknown at " + k, S3Support.unknown(first(t1, setup(t1).faultAt(k,
                    new IllegalStateException("s4")))));
        }
        refusedAgain("no solver could be made", S3Support.unknown(first(t1, setup(t1).solverMaker(() -> {
            throw new NoClassDefFoundError("s4");
        }))));
    }

    @Test
    void v6_afterAnEndWithWorkLeft() {
        Row t1 = S4Rows.t1();
        S3Support.Run two = first(t1, setup(t1).iterations(2));
        assertEquals(2, two.s.iterations(), two.text());
        assertFalse(two.s.exhausted(), two.text());
        refusedAgain("two iterations", two);
        S3Support.Run ok = first(t1, setup(t1).main(() -> {
            throw HaltCheckerException.ok();
        }));
        refusedAgain("ok() by the program", ok);
        S3Support.Run stopped = first(t1, setup(t1).configure(s -> s.setIterationListener(listener(false))));
        assertNull(stopped.thrown, stopped.text());
        assertEquals(1, stopped.s.iterations(), stopped.text());
        refusedAgain("the listener's stop", stopped);
    }

    @Test
    void v8_noRefusalWithinOneCheck() throws Exception {
        Row d5 = S4Rows.d5();
        S3Support.Run late = failed(first(d5, setup(d5)), "late");
        assertTrue(late.started > 1, late.text());
        assertFalse(S3Support.chain(late.thrown).contains(USED), late.text());
        Row d7 = S4Rows.d7();
        exact(d7, listed(d7), setup(d7).configure(s -> s.setAssertionsAsErr(true)));
        Row t1 = S4Rows.t1();
        exact(t1, listed(t1), setup(t1).configure(s -> s.setIterationListener(listener(true))));
        assertEquals("SAFE null (2,0)", S1RefusalTest.cutoff(Cutoff.class, "two graphs"));
    }

    /** Two senders and a receiver of one message in a cutoff run. */
    static final class Cutoff {
        private Cutoff() {}

        /**
         * Prints the verdict and the counts.
         *
         * @param args unused
         */
        public static void main(String[] args) {
            var r = CutoffRun.run(() -> {
                MpProcess.Pending to = MpProcess.create("r");
                for (int i = 0; i < 2; i++) {
                    int me = i;
                    MpProcess.create("s" + i).start(() -> Channel.send(CommunicationModel.ASYN, to.tid(),
                            new S3Support.Msg(me, 0, List.of(SymInt.of(1)))));
                }
                to.start(() -> Channel.recv(CommunicationModel.ASYN));
            }, CutoffRun.Options.defaults().withReportPath(S3Support.REPORT + "/v8"));
            System.out.println("\nS1-CUTOFF " + r.verdict().kind() + " " + r.verdict().reason() + " ("
                    + r.complete() + "," + r.blocked() + ")");
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    // ---- drifts

    private static final SymInt ONE = SymInt.of(1);

    /** The processes in iteration 0, and what the first one does in iteration 1; the others stay as they are. */
    private static S3Support.Run drift(String name, S3Support.Proc later, S3Support.Proc... procs) {
        int[] n = {-1};
        S3Support.Proc[] all = procs.clone();
        all[0] = c -> (n[0] == 0 ? procs[0] : later).run(c);
        S3Support.Run r = failed(run(S3Support.prog(name, all), new S3Support.Setup().main(() -> n[0]++)),
                "must: replay drift: ");
        assertEquals(2, r.started, r.text());
        assertNull(r.s.unknown(), r.text());
        assertEquals(0, ((java.util.Collection<?>) S3Support.field(MustStrategy.class, r.s, "stack")).size(),
                r.text());
        return r;
    }

    private static void incomplete(S3Support.Run r) {
        assertFalse(r.s.exhausted(), r.text());
    }

    private static final S3Support.Proc NOTHING = c -> { };
    private static final S3Support.Proc CHOICE = c -> c.choose(2);
    private static final S3Support.Proc SEND = c -> c.send(0, ONE);
    private static final S3Support.Proc CONDITION = c -> c.eval(X.gt(0));
    private static final S3Support.Proc BOTH = c -> {
        c.send(0, ONE);
        c.eval(X.gt(0));
    };

    @Test
    void g1_g2_atTheEndOfAProcess() {
        incomplete(drift("G1", NOTHING, BOTH));
        incomplete(drift("G2", NOTHING, SEND, CONDITION));
    }

    @Test
    void g3_g4_atAnotherEvent() {
        incomplete(drift("G3", CHOICE, BOTH));
        incomplete(drift("G4", CHOICE, SEND, CONDITION));
        incomplete(drift("G4/caught", c -> {
            try {
                c.choose(2);
            } catch (Throwable t) {
                // the program goes on
            }
        }, SEND, CONDITION));
    }

    @Test
    void g5_processesThatDoNotStart() {
        int[] n = new int[1];
        S3Support.Run r = failed(S4Support.raw("G5", 1, c -> {
            if (n[0]++ == 0) {
                MpProcess.Pending p = MpProcess.create("p");
                MpProcess.Pending q = MpProcess.create("q");
                Runnable send = () -> Channel.send(CommunicationModel.ASYN, p.tid(),
                        new S3Support.Msg(0, 0, List.of(ONE)));
                MpProcess.Handle a = p.start(() -> {
                    send.run();
                    send.run();
                });
                MpProcess.Handle b = q.start(() -> {
                    send.run();
                    c[0].eval(X.gt(0));
                });
                a.await();
                b.await();
            }
        }), "must: replay drift: ");
        assertEquals(2, n[0]);
        incomplete(r);
    }

    /** Main drifts: its error ends the check, and no end of a process looks for the condition. */
    @Test
    void g8_mainAtAnotherEvent() {
        int[] n = new int[1];
        S3Support.Run r = failed(S4Support.raw("G8", 1, c -> {
            if (n[0]++ == 0) {
                MpProcess.Pending q = MpProcess.create("q");
                Channel.send(CommunicationModel.ASYN, q.tid(), new S3Support.Msg(0, 0, List.of(ONE)));
                q.start(() -> c[0].eval(X.gt(0))).await();
            } else {
                Nondet.chooseIndex(2);
            }
        }), "must: replay drift: task 1 raised nondet(2)");
        assertEquals(2, n[0]);
        incomplete(r);
    }

    /** Control: no condition is left, so the mark is not set. */
    @Test
    void g6_withoutACondition() {
        S3Support.Run r = drift("G6", NOTHING, CHOICE);
        assertTrue(r.s.exhausted(), r.text());
    }

    private static final Consumer<Row> UNCHANGED = r -> exact(r, listed(r), setup(r));

    /** Complete runs stay complete, also those whose guides hold conditions. */
    @Test
    void g7_completeRunsStayComplete() {
        S4Rows.small().forEach(UNCHANGED);
        S4Rows.k().forEach(UNCHANGED);
    }
}
