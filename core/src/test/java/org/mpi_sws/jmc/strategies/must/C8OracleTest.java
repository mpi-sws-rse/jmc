package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.strategies.must.C5Program.Act;
import org.mpi_sws.jmc.strategies.must.C5Program.Behaviour;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;

/** {@link C8Oracle} against the numbers derived by hand, and 4.6 against the definition of O-D; no engine. */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C8OracleTest {

    private static final List<CommunicationModel> MODELS = List.of(CommunicationModel.ASYN, CommunicationModel.P2P);

    /** Each program, each B: an inconsistency from the threshold on, and none before it. */
    @Test
    void thresholdsByHand() {
        List<String> wrong = new ArrayList<>();
        C8Programs.ALL.forEach((name, p) -> {
            if (p.oracle() == null) {
                return;
            }
            for (CommunicationModel m : MODELS) {
                for (int b = 1; b <= Math.max(6, p.last(m)); b++) {
                    C8Oracle.Table t = C8Oracle.table(p.oracle().apply(m), b);
                    boolean expected = p.threshold(m) != C8Programs.NEVER && b >= p.threshold(m);
                    if (t.pairs().isEmpty() == expected) {
                        wrong.add(name + " " + m + " " + b + ": " + C8Oracle.texts(t.pairs()));
                    }
                }
            }
        });
        assertEquals(List.of(), wrong);
    }

    private static C8Oracle.Table table(String program, int bound) {
        return C8Oracle.table(C8Programs.ALL.get(program).oracle().apply(CommunicationModel.ASYN), bound);
    }

    private static Set<String> pairs(String program, int bound, int table) {
        Set<String> asyn = C8Oracle.texts(table(program, bound).of(table));
        assertEquals(asyn, C8Oracle.texts(C8Oracle.table(C8Programs.ALL.get(program).oracle()
                .apply(CommunicationModel.P2P), bound).of(table)));
        return asyn;
    }

    /** The entries that collide in the rows of 10.3, by hand, at the threshold. */
    @Test
    void collidingEntriesByHand() {
        String one = "R2@0";
        String two = "R2@0 S0:9/2 R2@2";
        String three = two + " S0:9/2 R2@4";
        assertEquals(Set.of("table 1, 3, <idle> 1: [" + three + "] none, failed / [" + one + "] none, S0:9/2",
                "table 1, 3, <idle> 1: [" + three + "] none, failed / [" + two + "] none, S0:9/2"),
                pairs("table/counter-assert", 5, 1));
        assertEquals(Set.of("table 1, 3, <idle> 1: [R2@0 S0:1/2 R2@2] none, S0:0/2 / [R2@0] none, S0:1/2"),
                pairs("table/ack-mod-2", 3, 1));
        assertEquals(Set.of("table 1, 3, <idle> 2: [R2@0 S0:9/2 R2@2 S0:9/2] <x>, receive / [R2@0 S0:9/2] <idle>, "
                + "receive"), pairs("table/declares-idle-idle-x", 4, 1));
        assertEquals(Set.of("table 2, 2, <d> 0: [N2=0] <d>, S1:1/2 / [] <d>, choose 2",
                "table 2, 2, <d> 0: [N2=1] <d>, S1:1/2 / [] <d>, choose 2"), pairs("table/row7", 1, 2));
        assertEquals(Set.of("table 2, 2, <d> 0: [S1:0/2] <d>, S1:1/2 / [] <d>, S1:0/2"), pairs("table/row8", 1, 2));
        assertEquals(Set.of("table 1, 2, <d> 1: [S1:0/2 S1:1/2] none, finished / [S1:0/2] <d>, S1:1/2"),
                pairs("table/row8", 2, 1));
        assertEquals(Set.of("table 2, 2, <d> 0: [N2=1] <d>, S1:1/2 / [] <d>, choose 2"), pairs("table/row9", 1, 2));
        assertEquals(Set.of("table 1, 2, <d> 1: [N2=0 N2=0] <e>, finished / [N2=1 N2=0] <f>, finished",
                "table 1, 2, <d> 1: [N2=0 N2=1] <e>, finished / [N2=1 N2=1] <f>, finished"),
                pairs("table/row16", 2, 1));
    }

    /** What each of the two tables would report alone. */
    @Test
    void oneTableAlone() {
        assertEquals(Set.of(), pairs("table/row8", 1, 1));
        for (int b = 1; b <= 7; b++) {
            assertEquals(Set.of(), pairs("table/row7", b, 1));
            for (String p : List.of("table/counter-assert", "table/ack-mod-2", "table/declares-idle-idle-x",
                    "table/row16")) {
                assertEquals(Set.of(), pairs(p, b, 2));
            }
        }
    }

    /** The failures of the rows, and the error behind the guard, which a cutoff run does not find. */
    @Test
    void failuresByHand() {
        String one = "2 java.lang.AssertionError 1";
        assertEquals(Set.of(one), table("table/row9", 1).failures());
        assertEquals(Set.of(one), table("table/row10", 4).failures());
        assertEquals(Set.of(one, "2 " + C5Program.Declared.class.getName() + " 1"), table("table/row14", 1).failures());
        assertEquals(Set.of("2 java.lang.AssertionError 0"), table("table/row15", 3).failures());
        assertEquals(Set.of(), table("unreported/guard-hides-an-error", 4).failures());
        assertEquals(Set.of("3 java.lang.AssertionError 5"), table("unreported/guard-hides-an-error", 5).failures());
    }

    // ---------------------------------------------------------------- the two tables and O-D

    private static final List<C5Program.M> MESSAGES = List.of(C5Program.msg(1), C5Program.msg(2));

    /** The last declaration, or null, and the action. */
    private record Seg(Object declared, Act act) {}

    private static Seg seg(Behaviour b, List<Object> got) {
        Act a = b.next(null, got);
        Object d = null;
        while (a instanceof C5Program.Declare x) {
            d = x.state();
            a = x.then();
        }
        return new Seg(d, a);
    }

    private static List<Object> plus(List<Object> l, Object x) {
        List<Object> r = new ArrayList<>(l);
        r.add(x);
        return r;
    }

    /** O-D of T0.md 1.3 for two traces with one declaration, for all x up to the length. Guards accept everything. */
    private static boolean agree(Behaviour b, List<Object> u, List<Object> v, int length) {
        Seg a = seg(b, u);
        if (!C8Oracle.end(a.act()).equals(C8Oracle.end(seg(b, v).act()))) {
            return false;
        }
        if (Math.max(u.size(), v.size()) == length) {
            return true;
        }
        for (Object x : C8Oracle.answers(a.act(), MESSAGES)) {
            List<Object> ux = plus(u, x);
            List<Object> vx = plus(v, x);
            if (!Objects.equals(seg(b, ux).declared(), seg(b, vx).declared()) || !agree(b, ux, vx, length)) {
                return false;
            }
        }
        return true;
    }

    private static boolean consistent(Behaviour b, int length) {
        List<List<Object>> all = new ArrayList<>();
        all.add(List.of());
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).size() < length) {
                for (Object x : C8Oracle.answers(seg(b, all.get(i)).act(), MESSAGES)) {
                    all.add(plus(all.get(i), x));
                }
            }
        }
        for (int i = 0; i < all.size(); i++) {
            Object d = seg(b, all.get(i)).declared();
            for (int j = i + 1; d != null && j < all.size(); j++) {
                if (d.equals(seg(b, all.get(j)).declared()) && !agree(b, all.get(i), all.get(j), length)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Behaviour process(String program) {
        return C8Programs.ALL.get(program).oracle().apply(CommunicationModel.ASYN).processes().get(0);
    }

    /** Rows 16 and 17 violate O-D by its definition, rows 14 and 15 do not; no execution of row 17 shows it. */
    @Test
    void definitionOfConsistencyForTheRows() {
        for (String p : List.of("table/row16", "table/row17")) {
            assertFalse(consistent(process(p), 3), p);
        }
        for (String p : List.of("table/row14", "table/row15")) {
            assertTrue(consistent(process(p), 3), p);
        }
        assertFalse(C8Oracle.closed(process("table/row17"), MESSAGES, 3).pairs().isEmpty());
        assertTrue(table("table/row17", 7).pairs().isEmpty());
    }

    private static final List<Act> ACTS = List.of(new C5Program.Send(1, C5Program.msg(1)),
            new C5Program.Send(1, C5Program.msg(2)), new C5Program.Send(2, C5Program.msg(1)),
            new C5Program.Choose(2), new C5Program.Choose(3), new C5Program.Recv(true, m -> true),
            new C5Program.Recv(false, m -> true), new C5Program.Assume(), new C5Program.End(),
            new C5Program.Fail(C5Program.Kind.ASSERT), new C5Program.Fail(C5Program.Kind.DECLARED));

    /** An automaton with four states, each declared or not; a few traces do something else than their state says. */
    private static Behaviour random(long seed) {
        Random r = new Random(seed);
        int odd = r.nextInt(3) * 18;
        long salt = r.nextLong();
        return (env, got) -> {
            int state = 0;
            long trace = salt;
            for (Object x : got) {
                state = new Random(salt + 31L * state + 7L * code(x)).nextInt(4);
                trace = trace * 1_000_003 + code(x) + 1;
            }
            Random of = new Random(salt * 17 + state);
            Act a = ACTS.get(of.nextInt(ACTS.size()));
            int declared = of.nextInt(3) == 0 ? -1 : state;
            Random here = new Random(trace);
            if (odd > 0 && here.nextInt(odd) == 0) {
                if (here.nextBoolean()) {
                    a = ACTS.get(here.nextInt(ACTS.size()));
                } else {
                    declared = here.nextInt(5) - 1;
                }
            }
            return declared < 0 ? a : new C5Program.Declare(C5Program.state("s" + declared), a);
        };
    }

    private static int code(Object answer) {
        return answer instanceof Integer i ? i : answer instanceof C5Program.M m ? 10 + m.n()
                : answer.equals(C5Program.SENT) ? 20 : 30;
    }

    /**
     * 4.6: with all traces of Dom up to a length in the tables, no difference in either iff O-D holds up to this length
     * for the ends and the last declarations. Also: a difference inside two suffixes is never the only one.
     */
    @Test
    void twoTablesAreDeclarationConsistency() {
        int yes = 0;
        int no = 0;
        int onlyFirst = 0;
        int onlySecond = 0;
        for (long seed = 0; seed < 40_000; seed++) {
            Behaviour b = random(seed);
            int length = 1 + (int) (seed % 4);
            C8Oracle.Table t = C8Oracle.closed(b, MESSAGES, length);
            boolean holds = consistent(b, length);
            assertEquals(holds, t.pairs().isEmpty(), "seed " + seed + ", length " + length + ": "
                    + C8Oracle.texts(t.pairs()));
            assertTrue(t.suffixes().isEmpty() || !t.pairs().isEmpty(), "seed " + seed);
            if (holds) {
                yes++;
            } else {
                no++;
                onlyFirst += t.of(2).isEmpty() ? 1 : 0;
                onlySecond += t.of(1).isEmpty() ? 1 : 0;
            }
        }
        System.out.println("O-D holds " + yes + ", violated " + no + "; only in table 1 " + onlyFirst
                + ", only in table 2 " + onlySecond);
        assertTrue(yes > 1_000 && no > 1_000 && onlyFirst > 100 && onlySecond > 100, "too few of a kind: " + yes + " "
                + no + " " + onlyFirst + " " + onlySecond);
    }
}
