package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.S5Support.*;
import static org.mpi_sws.jmc.mp.obligation.S5Terms.*;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymBool;

import java.util.List;

/** The report shows the program that was checked: start states and templates, with every answer (S5-TESTS.md 16, AL4). */
class S5ReportTest {

    /** Two processes with start states and templates that nothing else in a report can look like. */
    private static Report check(Answer expected, StateMachine m, SymBool where, int limit) {
        State start = st("p", c(-1313));
        State other = st("q", c(-1414));
        Template a = Template.named("a").state("P", st("p", X)).state("Q", st("q", Y)).where(where).build();
        Template b = Template.named("b").state("P", st("p", X)).state("Q", st("q", Y))
                .pending("Q", val("late", X.plus(1515))).where(BOUND).build();
        ObligationRunner runner = new ObligationRunner(StateMachineProgram.builder().process("P", start, m)
                .process("Q", other, new S5ScanPrograms.Clean()).build(), 1, List.of(a, b));
        runner.iterationLimit(limit);
        Report r = runner.run();
        assertEquals(expected, r.answer(), r.toString());
        for (Object part : new Object[] {start, other, st("p", X), st("q", Y), val("late", X.plus(1515)), where, BOUND}) {
            assertTrue(r.toString().contains(part.toString()), "not in the report: " + part + "\n" + r);
        }
        return r;
    }

    @Test
    void al4_proved() {
        check(Answer.PROVED_UNDER_THE_ASSUMPTIONS, new S5ScanPrograms.Clean(), BOUND, 0);
    }

    @Test
    void al4_failed() {
        check(Answer.FAILED, new S5Loop("wrong") {
            @Override
            protected int number() {
                return 1;
            }
        }, BOUND, 0);
    }

    @Test
    void al4_unknown() {
        check(Answer.UNKNOWN, new S5ScanPrograms.Clean(), BOUND, 1);
    }

    @Test
    void al4_unsupportedBeforeTheRuns() {
        assertEquals(0, check(Answer.UNSUPPORTED, new S5Loop() {
            @Override
            protected int number() {
                return (int) System.nanoTime();
            }
        }, BOUND, 0).executions());
    }

    @Test
    void al4_unsupportedInARun() {
        check(Answer.UNSUPPORTED, new S5Loop("wrong") {
            private int calls;

            @Override
            protected int number() {
                return calls++;
            }
        }, BOUND, 0);
    }

    /** The empty template is shown too: its constraint is the mistake to look for. The start is then in no template. */
    @Test
    void al4_emptyTemplate() {
        Report r = check(Answer.FAILED, new S5ScanPrograms.Clean(), X.lt(-1818).and(X.gt(1919)), 0);
        assertEquals(List.of("a"), r.emptyTemplates());
    }
}
