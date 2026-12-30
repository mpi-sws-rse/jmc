package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.math.BigInteger;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Large numbers, refused templates, empty templates: S5-TESTS.md 6 and 7. */
class S5TemplateTest {
    /** The machines here count their calls, which the scan refuses; tested is what the runs detect. */
    @BeforeEach
    void withoutTheScan() {
        S5Support.scan = false;
    }

    @AfterEach
    void withTheScan() {
        S5Support.scan = true;
    }


    private static final SymInt MAX = big("2147483647");
    private static final SymInt MIN = big("-2147483648");

    private static SymBool range(SymInt t) {
        return MIN.le(t).and(t.le(MAX));
    }

    private static void topValue(Cand c, int k, String at, String template, int one, int two, String value) {
        Report r = failed(c, k, at);
        Counterexample e = ce(r, template, one, two);
        assertEquals(Counterexample.Kind.NOT_ENTAILED, e.kind());
        assertEquals(new BigInteger(value), value(e, "x"));
        compare(c, k, -2, 2, true, r);
    }

    @Test
    void a1_a2_boundsFail() {
        Cand c = requestReply();
        topValue(c.templates(T0.where(L.lt(X).and(range(X)).and(range(L)))).named("A1"), 4, "T0[2, 2]", "T0", 2, 2,
                "2147483647");
        topValue(c.templates(T0.where(L.lt(X).and(range(X)).and(range(L))), T1.where(L.lt(X).and(range(X)).and(range(L))),
                T2.where(range(X)), T3.where(range(X))).named("A1 K=1"), 1, "T3[1, 0]", "T3", 1, 0, "2147483647");
        for (String top : new String[] {"9223372036854775807", "18446744073709551616"}) {
            topValue(c.templates(T0.where(L.lt(X).and(X.le(big(top))))).named("A2 " + top), 4, "T0[2, 2]", "T0", 2, 2, top);
        }
    }

    @Test
    void a3_a4_valuesBeyond64Bits() {
        SymInt two64 = big("18446744073709551616");
        Cand c = requestReply().templates(T0.where(L.lt(X).and(X.ge(two64)))).named("A3");
        proved(c.init(st("S", two64), st("R", c(0))), 4, 5, 5, 1, 1, 1, 1, 1);
        Report r = run(c.init(st("S", two64.minus(1)), st("R", c(0))), 4);
        neverProved(r);
        assertTrue(r.initial().answer() != Answer.PROVED_UNDER_THE_ASSUMPTIONS);
        assertTrue(r.results().stream().allMatch(x -> x.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS));
        proved(requestReply().templates(T0.where(L.lt(X).and(X.ge(1)))).named("A4"), 4, 5, 5, 1, 1, 1, 1, 1);
    }

    private static void refused(Cand c, String parameter) {
        Report r = run(c, 1);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertEquals(0, r.executions(), r.toString());
        assertTrue(r.toString().contains(parameter), "the parameter is not named: " + r);
    }

    @Test
    void a5_parametersThatStandNowhereAlone() {
        SymInt q = SymInt.variable("qq");
        refused(requestReply().with(0, T0.where(L.lt(X).and(q.gt(0)))).named("A5 constraint"), "qq");
        Cand u = union(1);
        Tmpl b = u.templates().get(1);
        for (SymInt t : new SymInt[] {q.times(2), q.plus(1), q.negate(), q.plus(X)}) {
            refused(u.with(1, b.pending(msg("Q", "v", t)).where(TRUE)).named("A5 " + t), "qq");
            refused(requestReply().with(0, T0.states(st("S", t), st("R", L)).where(TRUE)).named("A5 state " + t), "qq");
        }
        // As a whole component of a message only: accepted (G10).
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, run(u, 1).answer());
    }

    @Test
    void a6_oneMoreMultiple() {
        for (int odd = 0; odd <= 1; odd++) {
            int o = odd;
            Cand c = cand("A6 " + odd, proc("P", st("s", c(3)), s -> s.control().equals("s")
                    ? Operation.send("Q", val("v", s.get(0).times(2).plus(o))) : Operation.stop(),
                    (s, a) -> st("t", s.get(0))), idle("Q")).templates(tmpl("a", st("s", A), st("r")),
                    tmpl("b", st("t", M), st("r")).pending(msg("Q", "v", M.times(2))));
            if (odd == 0) {
                proved(c, 1, 4, 4, 3, 1);
            } else {
                failed(c, 1, "a[1, 0]");
            }
        }
    }

    private static final Set<String> ASKED = ConcurrentHashMap.newKeySet();

    /** 4.1 whose machines note the control states they are asked about. */
    private static Cand watched() {
        Cand c = requestReply().templates(T0);
        return cand("Y", c.procs().stream().map(p -> proc(p.name(), p.init(), s -> {
            ASKED.add(s.control());
            return s.control().equals("E") ? Operation.stop() : p.machine().operation(s);
        }, (s, a) -> p.machine().next(s, a))).toArray(Proc[]::new)).templates(T0);
    }

    @Test
    void y1_y2_oneEmptyTemplate() {
        for (SymBool none : new SymBool[] {X.lt(0).and(X.gt(0)), X.times(2).eq(1), SymBool.of(false)}) {
            ASKED.clear();
            Report r = run(watched().templates(T0, tmpl("Hollow", st("E", X), st("E", L)).where(none)), 4);
            assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
            assertEquals(java.util.List.of("Hollow"), r.emptyTemplates());
            assertTrue(r.toString().contains("Hollow"), "the empty template is not named: " + r);
            assertTrue(r.toString().toLowerCase().contains("empty"), r.toString());
            assertEquals(5, r.programs());
            assertEquals(5, r.executions());
            for (int i = 0; i <= 4; i++) {
                assertEquals(Answer.EMPTY_TEMPLATE, r.result("Hollow", i, 4 - i).answer());
                assertEquals(0, r.result("Hollow", i, 4 - i).executions());
            }
            assertFalse(ASKED.contains("E"), "the empty template was run");
        }
    }

    @Test
    void y3_allTemplatesEmpty() {
        for (SymBool none : new SymBool[] {X.lt(0).and(X.gt(0)), SymBool.of(false)}) {
            ASKED.clear();
            Report r = run(watched().templates(T0.where(none), T0.named("Hollow").where(none)), 4);
            neverProved(r);
            assertEquals(0, r.programs());
            assertEquals(0, r.executions());
            assertTrue(ASKED.isEmpty(), ASKED.toString());
            assertEquals(java.util.List.of("T0", "Hollow"), r.emptyTemplates());
            assertTrue(r.toString().contains("Hollow") && r.toString().toLowerCase().contains("empty"), r.toString());
        }
    }
}
