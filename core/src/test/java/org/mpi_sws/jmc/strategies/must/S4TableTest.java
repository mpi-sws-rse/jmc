package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S4Support.exact;
import static org.mpi_sws.jmc.strategies.must.S4Support.listed;
import static org.mpi_sws.jmc.strategies.must.S4Support.orders;
import static org.mpi_sws.jmc.strategies.must.S4Support.set;
import static org.mpi_sws.jmc.strategies.must.S4Support.setup;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.S4Support.Row;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;

/**
 * Backward revisits over symbolic conditions: numbers and sets of executions derived by hand (S4-TESTS.md, sections 1
 * to 8), in every order of the ids.
 */
@Timeout(value = 1200, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S4TableTest {

    private static final int ALL = 120;

    private static void all(List<Row> rows) {
        rows.forEach(r -> exact(r, ALL));
    }

    @Test
    void t_theTableOfTheDesign() {
        all(S4Rows.t());
    }

    /** A pin of the present search order, not of correctness. */
    @Test
    void t1o_theOrderOfTheIterations() {
        Row r = S4Rows.t1();
        assertEquals(List.of("_t|", "S.0t|", "S.0f|", "_f|"),
                S4Support.sequence(exact(r, listed(r), setup(r)), listed(r)));
    }

    @Test
    void a_oneDeletedCondition() {
        all(S4Rows.a());
    }

    @Test
    void b_severalDeletedConditions() {
        all(S4Rows.b());
    }

    @Test
    void b7_chains() {
        for (int n : new int[] {1, 2, 3, 4, 5, 6, 7, 8, 40}) {
            exact(S4Rows.b7(n, true), ALL);
            exact(S4Rows.b7(n, false), ALL);
        }
    }

    @Test
    void c_withChoicesReceivesAndSends() {
        all(S4Rows.c());
    }

    @Test
    void c15_manySenders() {
        for (int k = 1; k <= 5; k++) {
            exact(S4Rows.c15(k), ALL);
        }
    }

    @Test
    void d_blockedExecutions() {
        all(S4Rows.d());
    }

    /** The assertion fails only in an execution that a revisit over the condition finds. */
    @Test
    void d5_theLateViolation() {
        Row r = S4Rows.d5();
        for (List<Integer> o : orders(r, ALL)) {
            S3Support.failed(S3Support.run(S4Support.prog(r, o, null), setup(r)), "late");
        }
    }

    @Test
    void d7_recordedAssertions() {
        for (Row r : List.of(S4Rows.d7(), S4Rows.as("D7-base", 2, 0, S4Rows.d7()).base(X.le(0)))) {
            for (List<Integer> o : orders(r, ALL)) {
                S3Support.Run x = exact(r, o, setup(r).configure(s -> s.setAssertionsAsErr(true)));
                assertEquals(2, x.s.assertionIterations(), x.text());
            }
        }
    }

    @Test
    void e_threeAndFourProcesses() {
        all(S4Rows.e());
    }

    @Test
    void k_shapesOfObligations() {
        all(S4Rows.k());
    }

    @Test
    void f_programsOfTraceForge() {
        all(S4Rows.f());
    }

    /** With ordered delivery the search may drop items; the numbers of skipped ones are only printed. */
    @Test
    void p2p_twoSendsOfOneProcess() {
        for (Row r : List.of(S4Rows.as("C13-p2p", 8, 0, S4Rows.c13()), S4Rows.as("F7-p2p", 3, 0, S4Rows.f7()))) {
            for (List<Integer> o : orders(r, ALL)) {
                S3Support.Run x = S3Support.run(S4Support.prog(r.model(CommunicationModel.P2P), o, null), setup(r));
                System.out.println("S4 p2p " + r.id() + o + " skipped " + x.s.skippedIterations());
                assertNull(x.thrown, x.text());
                assertTrue(x.s.exhausted(), x.text());
                assertEquals("(" + r.complete() + ",0)", x.counts(), x.text());
                assertEquals(r.complete(), x.logs().size(), x.text());
                assertEquals(S4Support.enumerated(r.id()), set(x, o), x.text());
                S3Support.released(x);
            }
        }
    }

    // ---- programs that make their processes themselves

    private static S3Support.Msg message(int from) {
        return new S3Support.Msg(from, 0, List.of(SymInt.of(7)));
    }

    private static void poll(S3Support.Ctx c) {
        c.log.append(Channel.tryRecv(CommunicationModel.ASYN, m -> true).isPresent() ? "m" : "_");
    }

    private static void rawCount(S3Support.Run r, int complete, String... logs) {
        S3Support.counted(r, complete, 0);
        assertEquals(new TreeSet<>(Set.of(logs)), new TreeSet<>(r.logs()), r.text());
    }

    @Test
    void f2_mainReceives() {
        for (boolean kept : new boolean[] {false, true}) {
            S3Support.Run r = S4Support.raw("F2/" + kept, 3, c -> {
                Tid main = MpProcess.self();
                MpProcess.Handle w = MpProcess.spawn("w", () -> {
                    c[1].eval(X.gt(0));
                    c[1].eval(X.lt(0));
                });
                MpProcess.Handle s = MpProcess.spawn("s", () -> {
                    if (kept) {
                        c[2].eval(X.le(0));
                    }
                    Channel.send(CommunicationModel.ASYN, main, message(2));
                });
                poll(c[0]);
                w.await();
                s.await();
            });
            if (kept) {
                rawCount(r, 6, "[_, tf, f]", "[_, ft, t]", "[_, ff, t]", "[m, tf, f]", "[m, ft, t]", "[m, ff, t]");
            } else {
                rawCount(r, 6, "[_, tf, ]", "[_, ft, ]", "[_, ff, ]", "[m, tf, ]", "[m, ft, ]", "[m, ff, ]");
            }
        }
    }

    @Test
    void f4_aProcessStartedLater() {
        rawCount(S4Support.raw("F4", 4, c -> {
            MpProcess.Handle r = MpProcess.spawn("r", () -> poll(c[0]));
            MpProcess.Handle w = MpProcess.spawn("w", () -> c[1].eval(X.gt(0)));
            MpProcess.Handle s = MpProcess.spawn("s", () -> {
                c[2].eval(X.le(0));
                Channel.send(CommunicationModel.ASYN, r.tid(), message(2));
            });
            w.await();
            s.await();
            MpProcess.Handle z = MpProcess.spawn("z", () -> c[3].eval(X.gt(100)));
            r.await();
            z.await();
        }), 6, "[_, t, f, t]", "[_, t, f, f]", "[_, f, t, f]", "[m, t, f, t]", "[m, t, f, f]", "[m, f, t, f]");
    }

    @Test
    void f11_aProcessStartsAProcess() {
        rawCount(S4Support.raw("F11", 1, c -> MpProcess.spawn("p", () -> {
            Tid me = MpProcess.self();
            MpProcess.Handle h = c[0].eval(X.gt(0))
                    ? MpProcess.spawn("c", () -> Channel.send(CommunicationModel.ASYN, me, message(1))) : null;
            poll(c[0]);
            if (h != null) {
                h.await();
            }
        }).await()), 3, "[t_]", "[tm]", "[f_]");
    }
}
