package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S4Support.listed;
import static org.mpi_sws.jmc.strategies.must.S4Support.oracle;
import static org.mpi_sws.jmc.strategies.must.S4Support.orders;
import static org.mpi_sws.jmc.strategies.must.S4Support.prog;
import static org.mpi_sws.jmc.strategies.must.S4Support.role;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.S4Support.Role;
import org.mpi_sws.jmc.strategies.must.S4Support.Row;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The executions with symbols are those with numbers, each found once, and each path constraint has as many solutions
 * as there are numbers that give its execution. S4-TESTS.md, section 10.
 */
@Timeout(value = 3000, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S4OracleTest {

    private static final List<String> ONE = List.of("x");
    private static final List<String> TWO = List.of("x", "y");

    @Test
    void o1_programsOfTheTables() {
        for (Row r : S4Rows.small()) {
            boolean two = Set.of("B2", "C6", "C7", "E3", "E4", "F10").contains(r.id());
            oracle(r, listed(r), two ? TWO : ONE, two ? 4 : 3, null);
        }
    }

    @Test
    void o1_shapesOfObligations() {
        for (Row r : S4Rows.k()) {
            oracle(r, listed(r), r.id().equals("K6") ? TWO : List.of("x1", "x2", "l1", "l2"), 2, null);
        }
    }

    /** One exploration in which main chooses the numbers first. */
    @Test
    void o2_mainChoosesTheNumbers() {
        List<Map<String, BigInteger>> all = S3Support.valuations(ONE, 3);
        for (Row r : List.of(S4Rows.t1(), S4Rows.t2(), S4Rows.t().get(2), S4Rows.t().get(3), S4Rows.a9(),
                S4Rows.u6())) {
            S3Support.Setup u = new S3Support.Setup().solver(null);
            u.main(() -> u.numbers = all.get(Nondet.chooseIndex(all.size())));
            S3Support.Run x = S3Support.run(prog(r, listed(r), null), u);
            assertNull(x.thrown, x.text());
            assertTrue(x.s.exhausted(), x.text());
            assertEquals(S4Support.enumerated(r.id()), S4Support.set(x, listed(r)), x.text());
            int sum = 0;
            for (Map<String, BigInteger> v : all) {
                sum += S3Support.withNumbers(prog(r, listed(r), null), null, List.of(v)).size();
            }
            assertEquals(sum, x.s.iterations(), x.text());
        }
    }

    // ---- random programs

    /** One action; {@code skip} is how many of the next ones a false condition passes over. */
    private record Act(int kind, SymBool f, int to, SymInt v, int skip) {}

    private static SymBool formula(Random g, boolean two) {
        SymInt a = two && g.nextInt(3) == 0 ? Y : X;
        long c = g.nextInt(3) - 1;
        if (two && g.nextInt(3) == 0) {
            return switch (g.nextInt(4)) {
                case 0 -> X.lt(Y.plus(c));
                case 1 -> X.le(Y.plus(c));
                case 2 -> X.eq(Y.plus(c));
                default -> X.gt(Y.plus(c));
            };
        }
        return switch (g.nextInt(4)) {
            case 0 -> a.lt(c);
            case 1 -> a.le(c);
            case 2 -> a.eq(c);
            default -> a.gt(c);
        };
    }

    /** At most three receives and three sends in all; the first process receives, the last one sends. */
    private static Row random(long seed, boolean two) {
        Random g = new Random(seed);
        int n = 2 + g.nextInt(3);
        int sends = 3;
        int receives = 3;
        List<List<Act>> acts = new ArrayList<>();
        for (int p = 0; p < n; p++) {
            List<Act> l = new ArrayList<>();
            int m = 1 + g.nextInt(4);
            for (int i = 0; i < m; i++) {
                int k = i == 0 && p == 0 ? 6 : i == m - 1 && p == n - 1 ? 4 : g.nextInt(10);
                if (k < 4) {
                    l.add(new Act(0, formula(g, two), 0, null, g.nextInt(3)));
                } else if (k < 6 && sends-- > 0) {
                    int to = p == n - 1 && g.nextBoolean() ? 0 : (p + 1 + g.nextInt(n - 1)) % n;
                    l.add(new Act(1, null, to, g.nextBoolean() ? X : SymInt.of(g.nextInt(3) - 1), 0));
                } else if (k < 8 && receives-- > 0) {
                    l.add(new Act(2, null, 0, null, g.nextInt(2)));
                } else if (k == 8 && receives-- > 0) {
                    l.add(new Act(3, null, 0, null, g.nextInt(2)));
                } else {
                    l.add(new Act(k == 9 ? 4 : 0, formula(g, two), 0, null, 0));
                }
            }
            acts.add(l);
        }
        List<Role> roles = new ArrayList<>();
        for (int p = 0; p < n; p++) {
            List<Act> l = acts.get(p);
            roles.add(role("P" + p, w -> run(w, l)));
        }
        return new Row("random" + seed + acts, 0, 0, g.nextInt(4) == 0 ? CommunicationModel.P2P
                : CommunicationModel.ASYN, g.nextInt(5) == 0 ? formula(g, two) : null, roles);
    }

    private static void run(S4Support.W w, List<Act> l) {
        for (int i = 0; i < l.size(); i++) {
            Act a = l.get(i);
            switch (a.kind()) {
                case 0 -> i += w.eval(a.f()) ? 0 : a.skip();
                case 1 -> w.send("P" + a.to(), a.v());
                case 4 -> w.choose(2);
                default -> {
                    S3Support.Msg m = a.kind() == 2 ? w.poll() : w.recv();
                    if (m != null && a.skip() == 1) {
                        w.eval(m.first().gt(0));
                    }
                }
            }
        }
    }

    private static void random(long from, int count, boolean two) {
        int deleting = 0;
        int deletingFalse = 0;
        int refused = 0;
        int empty = 0;
        for (long seed = from; seed < from + count; seed++) {
            Row r = random(seed, two);
            if (S3Support.valuations(two ? TWO : ONE, 4).stream()
                    .noneMatch(v -> r.base() == null || S2Support.holds(r.base(), v))) {
                empty++;
                continue;
            }
            S4Support.Deletions d = new S4Support.Deletions();
            Set<String> first = S4Support.set(oracle(r, listed(r), two ? TWO : ONE, two ? 4 : 2, d), listed(r));
            for (List<Integer> o : orders(r, 6)) {
                S3Support.Run x = S3Support.run(prog(r, o, null), S4Support.setup(r));
                assertNull(x.thrown, x.text());
                assertTrue(x.s.exhausted(), x.text());
                assertEquals(first, S4Support.set(x, o), x.text());
                assertEquals(first.size(), x.s.iterations(), x.text());
            }
            deleting += d.deleting > 0 ? 1 : 0;
            deletingFalse += d.deletingFalse > 0 ? 1 : 0;
            refused += d.askedInVain() > 0 ? 1 : 0;
        }
        System.out.println("S4 ORACLE " + (two ? "two" : "one") + " from " + from + ": " + count + " programs, "
                + deleting + " delete a condition, " + deletingFalse + " a false one, " + refused
                + " refuse a revisit for a condition, " + empty + " with an empty base");
        assertTrue(5 * deleting >= count && 15 * deletingFalse >= count && 30 * refused >= count, "too few: "
                + deleting + ", " + deletingFalse + ", " + refused);
    }

    @Test
    void random_oneSymbol() {
        random(40_000, 200, false);
    }

    @Test
    void random_twoSymbols() {
        random(50_000, 100, true);
    }

    /** The variable S4_SEEDS, "first count", names other seeds. */
    @Test
    void random_more() {
        String[] seeds = System.getenv().getOrDefault("S4_SEEDS", "60000 60").split(" ");
        random(Long.parseLong(seeds[0]), Integer.parseInt(seeds[1]), false);
        random(Long.parseLong(seeds[0]) + 500_000, Integer.parseInt(seeds[1]), true);
    }
}
