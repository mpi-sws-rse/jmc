package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.obligation.ObligationRunner;
import org.mpi_sws.jmc.mp.obligation.Report;
import org.mpi_sws.jmc.mp.obligation.State;
import org.mpi_sws.jmc.mp.obligation.StateMachine;
import org.mpi_sws.jmc.mp.obligation.StateMachineProgram;
import org.mpi_sws.jmc.mp.obligation.Template;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Static initialisers that read each other, in code that the agent has rewritten: S5-TESTS.md 21 (F2). */
class S5AgentCycleTest {
    static final class A {
        static final int N = B.N + 1;
    }

    static final class B {
        static final int N = A.N + 1;
    }

    static final class C {
        static final int N = D.N + 1;
    }

    static final class D {
        static final int N = C.N + 1;
    }

    /** A.N is 2 if A begins, and 1 if B begins. */
    static final class ReadsA extends S5AgentScanTest.Loop {
        @Override
        int number() {
            return A.N;
        }
    }

    /** D begins, so C.N is 1: odd, wrong. */
    static final class ReadsDThenC extends S5AgentScanTest.Loop {
        @Override
        int number() {
            return D.N > 0 ? C.N : 0;
        }
    }

    private static void refused(StateMachine m) {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 40; i++) {
            StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("p"), m).build();
            Report r = new ObligationRunner(p, 1, List.of(Template.named("a").state("P", State.of("p")).build())).run();
            n.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
            if (i == 0) {
                System.out.println("S5 TEXT F2 agent: " + r.toString().replace('\n', ' '));
            }
        }
        System.out.println("S5 RATE F2 agent " + m.getClass().getSimpleName() + ": " + n);
        assertEquals(Map.of("UNSUPPORTED", 40), n);
    }

    @Test
    void readerOfTheFirst() {
        refused(new ReadsA());
    }

    @Test
    void readerOfTheOther() {
        refused(new ReadsDThenC());
    }
}
