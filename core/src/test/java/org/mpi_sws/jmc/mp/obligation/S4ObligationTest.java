package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.C5SolverSeam;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** Obligations whose exploration must revisit over a condition. S4-TESTS.md, K7 to K9 and U8. */
@Timeout(value = 3000, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S4ObligationTest {

    private static final int[][] ORDERS = {{0, 1, 2}, {0, 2, 1}, {1, 0, 2}, {1, 2, 0}, {2, 0, 1}, {2, 1, 0}};

    private static Cand twoFour() {
        return twoClients("II", "QD", "DQ");
    }

    @Test
    void k7_allOrders() {
        for (int[] o : ORDERS) {
            proved(twoFour().order(o), 4, 45, 54, 3, 6, 15, 18, 12);
        }
    }

    /** Without {@code l1 = x1} the late request of client 1 can be too small. */
    @Test
    void k8_theErrorBehindTheRevisit() {
        SymInt x2 = SymInt.variable("x2");
        SymInt l2 = SymInt.variable("l2");
        for (int[] o : ORDERS) {
            Cand c = twoFour();
            c = c.templates(c.templates().get(2).where(l2.lt(x2))).order(o);
            Report r = run(c, 4);
            assertEquals(Answer.FAILED, r.answer(), r.toString());
            pairs(c, 4, r);
            List<String> bad = new ArrayList<>();
            for (int[] b : budgets(3, 4)) {
                // By name, since the budgets follow the order of the processes.
                if (at(r, "DQ", b).answer() == Answer.FAILED) {
                    int[] named = new int[3];
                    for (int i = 0; i < 3; i++) {
                        named[List.of("C1", "C2", "Sv").indexOf(c.procs().get(i).name())] = b[i];
                    }
                    bad.add("" + named[0] + named[1] + named[2]);
                }
            }
            bad.sort(null);
            assertEquals(List.of("112", "202", "211", "301"), bad, r.toString());
        }
    }

    @Test
    void k9_smallerStrides() {
        for (int[] o : ORDERS) {
            proved(twoClients(ALL_PHASES).order(o), 1, 45, 46, 18, 28);
            proved(twoClients("II", "QQ", "DD", "QD", "DQ", "IA", "AI").order(o), 2, 42, 45, 9, 18, 18);
        }
        for (Cand c : List.of(requestReply(), token())) {
            Cand first = c.templates(c.templates().get(0));
            for (int[] o : new int[][] {{0, 1}, {1, 0}}) {
                proved(c.order(o), 1, 8, 8, 4, 4);
                proved(first.order(o), 4, 5, 5, 1, 1, 1, 1, 1);
            }
        }
    }

    /** Each question of each pair in turn is not decided. */
    @Test
    void u8_unknownNeverProves() {
        for (int[] o : ORDERS) {
            int reached = 1;
            int at = 0;
            for (; reached > 0; at++) {
                int k = at;
                int[] count = new int[1];
                Report r = run(twoFour().order(o).named("U8 " + k), 4,
                        u -> u.onStrategy = m -> C5SolverSeam.injectUnknown(m, k, () -> count[0]++));
                reached = count[0];
                int unknown = (int) r.results().stream().filter(x -> x.answer() == Answer.UNKNOWN).count();
                assertEquals(reached, unknown, r.toString());
                assertEquals(reached > 0 ? Answer.UNKNOWN : Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer());
            }
            System.out.println("S4 U8: " + (at - 1) + " questions in the longest pair");
            assertTrue(at > 7, "questions at sends are among them: " + at);
        }
    }
}
