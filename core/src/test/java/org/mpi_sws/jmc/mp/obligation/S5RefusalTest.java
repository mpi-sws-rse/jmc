package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRefusal;

import java.util.concurrent.atomic.AtomicInteger;

/** Calls that JMC refuses by name inside a transition, and the table of transitions: S5-TESTS.md 14 (RF, TD). */
class S5RefusalTest {
    /** The machines here count their calls, which the scan refuses; tested is what the runs detect. */
    @BeforeEach
    void withoutTheScan() {
        S5Support.scan = false;
    }

    @AfterEach
    void withTheScan() {
        S5Support.scan = true;
    }

    private static final String NAME = "a call named s5";
    private static final Operation THREE = Operation.choose(val("i", c(0)), val("i", c(1)), val("i", c(2)));

    /** What the agent puts before a call that is not modelled; the program may catch what it throws. */
    private static void refuse(boolean caught) {
        try {
            JmcRefusal.refuse(NAME);
        } catch (RuntimeException | Error e) {
            if (!caught) {
                throw e;
            }
        }
    }

    private static void refused(Report r, String template, Integer... budget) {
        Result x = r.result(template, budget);
        assertEquals(Answer.UNSUPPORTED, x.answer(), r.toString());
        assertTrue(x.reason().contains(NAME), "the refusal is not named: " + x);
        assertNotEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
    }

    @Test
    void rf1_inNextOrOperation() {
        for (boolean caught : new boolean[] {true, false}) {
            refused(run(cand("RF1 next, caught " + caught, proc("P", st("p"), s -> COIN, (s, a) -> {
                refuse(caught);
                return s;
            })).templates(tmpl("a", st("p"))), 1), "a", 1);
            refused(run(cand("RF1 operation, caught " + caught, proc("P", st("p"), s -> {
                refuse(caught);
                return COIN;
            }, (s, a) -> s)).templates(tmpl("a", st("p"))), 1), "a", 1);
        }
    }

    /** Three executions, one for each option. */
    @Test
    void rf2_inOneExecution() {
        for (boolean caught : new boolean[] {true, false}) {
            for (int i = 0; i < 3; i++) {
                int option = i;
                refused(run(cand("RF2 option " + i + ", caught " + caught, proc("P", st("p"), s -> THREE, (s, a) -> {
                    if (S5Support.eval(a.get(0).eq(option))) {
                        refuse(caught);
                    }
                    return s;
                })).templates(tmpl("a", st("p"))), 1), "a", 1);
            }
        }
    }

    /** s0 to s3 in a circle, K = 3, refusal at s2: the last step from s0, the middle one from s1, the first from s2. */
    @Test
    void rf3_atOneStep() {
        for (boolean caught : new boolean[] {true, false}) {
            for (boolean inNext : new boolean[] {true, false}) {
                Report r = run(cand("RF3 next " + inNext + ", caught " + caught, proc("P", st("s0"), s -> {
                    if (!inNext && s.control().equals("s2")) {
                        refuse(caught);
                    }
                    return COIN;
                }, (s, a) -> {
                    if (inNext && s.control().equals("s2")) {
                        refuse(caught);
                    }
                    return st("s" + (s.control().charAt(1) - '0' + 1) % 4);
                })).templates(tmpl("t0", st("s0")), tmpl("t1", st("s1")), tmpl("t2", st("s2")), tmpl("t3", st("s3"))),
                        3);
                refused(r, "t0", 3);
                refused(r, "t1", 3);
                refused(r, "t2", 3);
            }
        }
    }

    /** Two executions with two calls each: call 1 to 4. */
    @Test
    void rf4_inOneCall() {
        for (boolean caught : new boolean[] {true, false}) {
            for (int i = 1; i <= 4; i++) {
                int at = i;
                AtomicInteger calls = new AtomicInteger();
                Report r = run(cand("RF4 call " + i + ", caught " + caught, proc("P", st("p"), s -> COIN, (s, a) -> {
                    if (calls.incrementAndGet() == at) {
                        refuse(caught);
                    }
                    return s;
                })).templates(tmpl("a", st("p"))), 1);
                refused(r, "a", 1);
            }
        }
    }

    @Test
    void rf5_thenAnError() {
        for (boolean assertion : new boolean[] {true, false}) {
            Report r = run(cand("RF5 assertion " + assertion, proc("P", st("p"), s -> COIN, (s, a) -> {
                refuse(true);
                if (assertion) {
                    throw new AssertionError("s5");
                }
                return State.ERR;
            })).templates(tmpl("a", st("p"))), 1);
            refused(r, "a", 1);
        }
    }

    @Test
    void rf6_doesNotLeak() {
        Cand clean = cand("RF6 clean", proc("P", st("p"), s -> COIN, (s, a) -> s)).templates(tmpl("a", st("p")));
        for (boolean caught : new boolean[] {true, false}) {
            Report r = run(cand("RF6 caught " + caught, proc("P", st("p"), s -> COIN, (s, a) -> s),
                    proc("Q", st("q"), s -> COIN, (s, a) -> {
                        refuse(caught);
                        return s;
                    })).templates(tmpl("a", st("p"), st("q")), tmpl("b", st("p"), st("q"))), 1);
            for (String t : new String[] {"a", "b"}) {
                refused(r, t, 0, 1);
                assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.result(t, 1, 0).answer(), r.toString());
            }
            assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, run(clean, 1).answer());
        }
    }

    /** At s1 the condition x > 3 is forced in one execution and a real branch in another; the call is the same. */
    @Test
    void td2_forcedCondition() {
        Report r = run(cand("TD2", proc("P", st("s0", c(0)), s -> COIN, (s, a) -> {
            switch (s.control()) {
                case "s0":
                    eval(s.get(0).gt(5));
                    return st("s1", s.get(0));
                case "s1":
                    return eval(s.get(0).gt(3)) ? st("A", s.get(0)) : st("B", s.get(0));
                default:
                    return s;
            }
        })).templates(tmpl("t0", st("s0", X)), tmpl("t1", st("s1", X)), tmpl("ta", st("A", X)), tmpl("tb", st("B", X))),
                2);
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
        // s0: 2 options, then x > 5 (1 way) or not (2 ways), 2 options; s1: 2 * 2 * 2; A and B: 4 each.
        assertEquals(12, r.result("t0", 2).executions(), r.toString());
        assertEquals(28, r.executions(), r.toString());
    }

    /** x + 1 + 1 in one process and x + 2 in the other: equal numbers, terms built in two ways. */
    @Test
    void td3_equalNumbersInTwoWays() {
        Report r = run(cand("TD3", proc("P", st("p", c(0)), s -> COIN, (s, a) -> st("p", s.get(0).plus(1).plus(1))),
                proc("Q", st("q", c(0)), s -> COIN, (s, a) -> st("q", s.get(0).plus(2))))
                .templates(tmpl("a", st("p", X), st("q", Y))), 3);
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.answer(), r.toString());
        assertEquals(4 * 8, r.executions());
    }

    /** Equal in the two calls of a pair, another value in the next pair; both results are in a template. */
    @Test
    void td4_changesBetweenTheSteps() {
        AtomicInteger calls = new AtomicInteger();
        Report r = run(cand("TD4", proc("P", st("p"), s -> COIN,
                (s, a) -> (calls.getAndIncrement() / 2 & 1) == 0 ? st("p") : st("q")))
                .templates(tmpl("a", st("p")), tmpl("b", st("q"))), 2);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
    }

    /** Too small a table gives UNKNOWN and says why; from some size on the proof is there. */
    @Test
    void td6_tableFull() {
        Cand c = cand("TD6", proc("P", st("p", c(0)), s -> COIN,
                (s, a) -> eval(s.get(0).gt(0)) ? s : st("p", s.get(0)))).templates(tmpl("a", st("p", X)));
        int proved = 0;
        for (int limit = 0; limit <= 12; limit++) {
            int l = limit;
            Report r = run(c, 1, o -> o.tableLimit = l);
            System.out.println("S5 RATE TD6 limit " + limit + ": " + r.answer().name());
            if (r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS) {
                proved++;
            } else {
                assertEquals(0, proved, "a larger table proves less: " + r);
                assertEquals(Answer.UNKNOWN, r.result("a", 1).answer(), r.toString());
                assertTrue(r.result("a", 1).reason().contains("table"), r.toString());
            }
        }
        assertTrue(proved > 0 && proved < 13, "proved " + proved);
    }
}
