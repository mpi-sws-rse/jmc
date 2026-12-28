package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.strategies.must.S3Support.X;
import static org.mpi_sws.jmc.strategies.must.S3Support.Y;
import static org.mpi_sws.jmc.strategies.must.S3Support.compare;
import static org.mpi_sws.jmc.strategies.must.S3Support.prog;
import static org.mpi_sws.jmc.strategies.must.S3Support.run;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.TimeUnit;

/**
 * The paths of the run with symbols are those of the runs with numbers, each found once. The runs with numbers raise no
 * symbolic condition and use no solver. S3-TESTS, section 11.
 */
@Timeout(value = 1200, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3OracleTest {

    private static final List<String> XY = List.of("x", "y");
    private static final int RANGE = 4;

    @Test
    void a_programsOfTheOtherTests() {
        for (S3Support.Prog p : List.of(S3HeldTest.k1(), S3HeldTest.k2(), S3HeldTest.k3(), S3HeldTest.k4(),
                S3HaltTest.h4(), S3HaltTest.h5(), S3HaltTest.h9())) {
            compare(p, null, XY, 3);
        }
        for (List<Integer> o : S3Support.orders(3)) {
            if (!o.equals(List.of(0, 1, 2))) {
                compare(S3HaltTest.three(o), null, XY, 3);
            }
        }
        compare(prog("a/base", c -> {
            c.eval(X.gt(0));
            c.eval(Y.gt(0));
            c.assume(X.gt(Y.plus(1)));
        }), X.gt(Y), XY, RANGE);
        compare(prog("a/sums", c -> {
            c.eval(X.plus(X).eq(Y));
            c.eval(Y.eq(3));
        }), null, XY, RANGE);
        compare(prog("a/payload", c -> c.send(2, X), c -> c.send(2, Y.plus(1)), c -> {
            SymInt m = c.recv().first();
            SymInt k = c.recv().first();
            c.eval(m.gt(k));
            c.assume(m.gt(0));
            c.eval(k.eq(1));
        }), null, XY, RANGE);
    }

    /** One action; {@code skip} is how many of the next ones a false condition passes over. */
    private record Op(char kind, int variable, int other, int op, int constant, int to, int skip) {}

    private static SymInt term(int which, SymInt received) {
        return which == 0 ? X : which == 1 || received == null ? Y : received;
    }

    private static SymBool condition(Op o, SymInt received) {
        SymInt left = term(o.variable(), received);
        SymInt right = o.other() == 0 ? SymInt.of(o.constant())
                : (o.variable() == 0 ? Y : X).plus(o.constant());
        return o.op() == 0 ? left.lt(right) : o.op() == 1 ? left.le(right) : left.eq(right);
    }

    private static S3Support.Proc process(List<Op> ops) {
        return c -> {
            SymInt received = null;
            for (int i = 0; i < ops.size(); i++) {
                Op o = ops.get(i);
                switch (o.kind()) {
                    case 'e' -> i += c.eval(condition(o, received)) ? 0 : o.skip();
                    case 'a' -> c.assume(condition(o, received));
                    case 'n' -> c.choose(2);
                    case 's' -> c.send(o.to(), term(o.variable(), received));
                    case 'r' -> received = c.recv().first();
                    default -> {
                        S3Support.Msg m = c.tryRecv();
                        received = m == null ? received : m.first();
                    }
                }
            }
        };
    }

    private static Op op(Random r, String kinds, int to) {
        return new Op(kinds.charAt(r.nextInt(kinds.length())), r.nextInt(3), r.nextInt(3) == 0 ? 1 : 0, r.nextInt(3),
                r.nextInt(3) - 1, to, r.nextInt(2));
    }

    /** Only the last process receives, so that no send can revisit: a halt would be an error. */
    @Test
    void b1_randomPrograms_theLastProcessReceives() {
        Random r = new Random(20261228L);
        int paths = 0;
        int several = 0;
        for (int k = 0; k < 60; k++) {
            int n = 2 + r.nextInt(2);
            List<List<Op>> all = new ArrayList<>();
            for (int p = 0; p < n; p++) {
                List<Op> ops = new ArrayList<>();
                int size = 1 + r.nextInt(3);
                for (int i = 0; i < size; i++) {
                    ops.add(op(r, p == n - 1 ? "eeenart" : "eeenas", n - 1));
                }
                all.add(ops);
            }
            S3Support.Run x = compare(prog("b1/" + k + all, all.stream().map(S3OracleTest::process)
                    .toArray(S3Support.Proc[]::new)), k % 4 == 0 ? X.lt(Y) : null, XY, RANGE);
            paths += x.s.iterations();
            several += x.s.iterations() > 3 ? 1 : 0;
        }
        System.out.println("S3 b1: paths " + paths + ", programs with more than 3: " + several);
        assertTrue(several >= 20, "the programs branch: " + several);
    }

    /**
     * Whether the last event is a send to a process with a receive that is not before it, and the text names a
     * condition later than this receive and not before the send: only such a condition is deleted.
     */
    private static boolean isCause(Graph g, String text) {
        List<Graph.Node> all = List.copyOf(g.nodesByStamp());
        Graph.Node send = all.get(all.size() - 1);
        if (!(send.label instanceof MpLabel.Send s)) {
            return false;
        }
        return all.stream().filter(r -> r.isRecv() && Tid.of(r.key.tid()).equals(s.dst()) && !send.inPrefix(r.key))
                .anyMatch(r -> all.stream().anyMatch(c -> c.label instanceof MpLabel.Constraint && c.stamp > r.stamp
                        && !send.inPrefix(c.key) && text.contains("(event " + c.key + ")")));
    }

    /** Receives anywhere: the same paths, or the halt, and then with a cause. */
    @Test
    void b2_randomPrograms_receivesAnywhere() {
        Random r = new Random(4711L);
        int halted = 0;
        int compared = 0;
        int revisited = 0;
        for (int k = 0; k < 120; k++) {
            int n = 2 + r.nextInt(2);
            List<List<Op>> all = new ArrayList<>();
            for (int p = 0; p < n; p++) {
                List<Op> ops = new ArrayList<>();
                int size = 1 + r.nextInt(3);
                for (int i = 0; i < size; i++) {
                    ops.add(op(r, "eensstt" + (p == 0 ? "" : "r"), (p + 1 + r.nextInt(n - 1)) % n));
                }
                all.add(ops);
            }
            S3Support.Prog p = prog("b2/" + k + all, all.stream().map(S3OracleTest::process)
                    .toArray(S3Support.Proc[]::new));
            S3Support.Run x = run(p, new S3Support.Setup());
            if (x.thrown == null) {
                S3Support.same(x, p, null, XY, RANGE);
                compared++;
                revisited += x.logs().stream().anyMatch(l -> l.contains(".")) ? 1 : 0;
                continue;
            }
            S3Support.failed(x, "a backward revisit that deletes a symbolic condition");
            assertNull(x.s.unknown(), x.text());
            assertTrue(isCause(x.s.last, S3Support.chain(x.thrown)), "halted without a cause: " + x.text());
            halted++;
        }
        System.out.println("S3 b2: compared " + compared + " (with messages " + revisited + "), halted " + halted);
        assertTrue(compared >= 40 && revisited >= 15 && halted >= 5,
                "both cases occur: " + compared + " " + revisited + " " + halted);
        assertEquals(120, compared + halted);
    }
}
