package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;

import java.util.ArrayList;
import java.util.List;

/** Tests written after the implementation was read, so not blind: S5-TESTS.md 12, change 3. */
class S5AfterReadingTest {
    /** The machines here count their calls, which the scan refuses; tested is what the runs detect. */
    @BeforeEach
    void withoutTheScan() {
        S5Support.scan = false;
    }

    @AfterEach
    void withTheScan() {
        S5Support.scan = true;
    }


    /** n sends of x, .., x+n-1; the second template lists them in reverse. */
    private static Cand burst(int n) {
        Proc p = proc("P", st("s0", c(0)), s -> s.control().equals("s" + n) ? Operation.stop()
                : Operation.send("Q", val("v", s.get(0).plus(s.control().charAt(1) - '0'))),
                (s, a) -> st("s" + (s.control().charAt(1) - '0' + 1), s.get(0)));
        List<Msg> m = new ArrayList<>();
        for (int i = n - 1; i >= 0; i--) {
            m.add(msg("Q", "v", X.plus(i)));
        }
        return cand("burst " + n, p, idle("Q")).templates(tmpl("a", st("s0", X), st("r")),
                tmpl("b", st("s" + n, X), st("r")).pending(m.toArray(Msg[]::new)));
    }

    /** 7! matchings are tried; 8! are not, which must not read as a proof or as a failure. */
    @Test
    void limitOfTheMatchings() {
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, run(burst(7), 7).answer());
        Report r = run(burst(8), 8);
        assertEquals(Answer.UNKNOWN, r.answer(), r.toString());
        assertEquals(Answer.UNKNOWN, r.result("a", 8, 0).answer());
    }

    /** A variable that a transition makes itself is no parameter, also if it has the name of one. */
    @Test
    void variablesOfTheCode() {
        for (SymInt v : new SymInt[] {SymInt.variable("x"), SymInt.variable("other")}) {
            Cand state = cand("own variable in a state", proc("P", st("p", c(0)), s -> COIN, (s, a) -> st("p", v)))
                    .templates(tmpl("a", st("p", X)));
            assertEquals(Answer.UNSUPPORTED, run(state, 1).answer());
            Cand condition = cand("own variable in a condition", proc("P", st("p", c(0)), s -> COIN,
                    (s, a) -> eval(v.gt(0)) ? st("p", s.get(0)) : State.ERR)).templates(tmpl("a", st("p", X)));
            assertEquals(Answer.UNSUPPORTED, run(condition, 1).answer());
            Cand sent = cand("own variable in a message", proc("P", st("p", c(0)), s -> Operation.send("Q", val("v", v)),
                    (s, a) -> st("p", s.get(0))), idle("Q")).templates(tmpl("a", st("p", X), st("r")));
            assertEquals(Answer.UNSUPPORTED, run(sent, 1).answer());
        }
    }

    /** The normal end of a check, thrown by a transition in the last execution, when no work is left. */
    @Test
    void theLastExecutionEndsTheCheck() {
        for (int branches = 1; branches <= 3; branches++) {
            int last = branches;
            Cand c = cand("ok() in execution " + branches, proc("P", st("p", c(9)), s -> COIN, (s, a) -> {
                for (int i = 1; i <= last; i++) {
                    if (eval(s.get(0).gt(5 - i))) {
                        return st("p", s.get(0));
                    }
                }
                throw HaltCheckerException.ok();
            })).templates(tmpl("a", st("p", X)));
            Report r = run(c, 1);
            neverProved(r);
        }
    }

    /**
     * Within one pair the first execution that is no success decides, so a failing execution after an exception is not
     * seen. The pair is still not proved. This pins the present behaviour.
     */
    @Test
    void theFirstExecutionDecidesThePair() {
        Cand c = cand("exception before the failure", CLIENT, server((s, a) -> {
            if (eval(a.get(0).gt(s.get(0)))) {
                throw new IllegalStateException("s5");
            }
            return State.ERR;
        })).templates(T0, T1.where(TRUE), T2, T3);
        Report r = run(c, 1);
        neverProved(r);
        assertEquals(Answer.UNSUPPORTED, r.result("T1", 0, 1).answer(), r.toString());
        assertNotNull(r.result("T1", 0, 1).reason());
        assertTrue(r.result("T1", 0, 1).reason().contains("s5"), r.toString());
    }

    /** What goes wrong only in the second call of a transition, which JMC makes to compare the answers. */
    @Test
    void theSecondCall() {
        List<Runnable> faults = List.of(() -> new org.mpi_sws.jmc.api.util.JmcRandom().nextInt(), () -> {
            throw new IllegalStateException("s5");
        }, () -> {
            throw new AssertionError("s5");
        }, () -> {
            throw HaltCheckerException.ok();
        }, () -> {
            throw org.mpi_sws.jmc.runtime.HaltExecutionException.ok();
        });
        for (int f = 0; f < faults.size(); f++) {
            for (int from = 2; from <= 4; from++) {
                for (boolean inNext : new boolean[] {true, false}) {
                    int[] calls = {0};
                    Runnable fault = faults.get(f);
                    int at = from;
                    Runnable step = () -> {
                        if (++calls[0] == at) {
                            fault.run();
                        }
                    };
                    Cand c = cand("fault " + f + " in call " + from + " of next=" + inNext,
                            proc("P", st("p", c(0)), s -> {
                                if (!inNext) {
                                    step.run();
                                }
                                return COIN;
                            }, (s, a) -> {
                                if (inNext) {
                                    step.run();
                                }
                                return s;
                            })).templates(tmpl("a", st("p", X)));
                    neverProved(run(c, 1));
                }
            }
        }
    }

    /** The report object gives the assumption for each PROVED, and only for it. */
    @Test
    void theAssumptionInTheReport() {
        Cand c = cand("one of two ends in a template", proc("P", st("p", c(0)), s -> COIN, (s, a) ->
                eval(s.get(0).gt(0)) ? st("bad", s.get(0)) : s)).templates(tmpl("a", st("p", X)), tmpl("b", st("p", X))
                .where(X.lt(0)));
        Report r = run(c, 1);
        assertEquals(Answer.FAILED, r.result("a", 1).answer(), r.toString());
        assertEquals(Answer.PROVED_UNDER_THE_ASSUMPTIONS, r.result("b", 1).answer(), r.toString());
        assertEquals(null, r.assumption());
        assertEquals(null, r.result("a", 1).assumption());
        assertEquals(Answer.ASSUMPTION, r.result("b", 1).assumption());
        assertEquals(Answer.ASSUMPTION, run(cand("b alone", c.procs().toArray(Proc[]::new))
                .templates(tmpl("b", st("p", X)).where(X.lt(0)), tmpl("o", st("p", c(0)))), 1).assumption());
    }

    /** An exception after a condition, where the call is not repeated; the state it was called in is in the template. */
    @Test
    void exceptionAfterACondition() {
        Cand c = cand("exception after a condition", proc("P", st("p", c(0)), s -> COIN, (s, a) -> {
            if (eval(s.get(0).gt(0))) {
                throw new IllegalStateException("s5");
            }
            return s;
        })).templates(tmpl("a", st("p", X)));
        Report r = run(c, 1);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertTrue(r.result("a", 1).reason().contains("s5"), r.toString());
    }
}
