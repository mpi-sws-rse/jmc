package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.mp.obligation.Answer;
import org.mpi_sws.jmc.mp.obligation.ObligationRunner;
import org.mpi_sws.jmc.mp.obligation.Operation;
import org.mpi_sws.jmc.mp.obligation.Report;
import org.mpi_sws.jmc.mp.obligation.State;
import org.mpi_sws.jmc.mp.obligation.StateMachine;
import org.mpi_sws.jmc.mp.obligation.StateMachineProgram;
import org.mpi_sws.jmc.mp.obligation.Template;
import org.mpi_sws.jmc.mp.obligation.Value;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.List;
import java.util.concurrent.Semaphore;

/**
 * The obligation layer on code that the agent has rewritten: a library call that JMC refuses by name, inside a
 * transition, never gives a proof (plan/ind/cav/S5-TESTS.md 14, RF8 to RF10).
 * This class is rewritten too: outside a check it must read no field, so the answers are compared by name.
 */
class S5RealRefusalTest {
    private static final String CALL = "new java.util.concurrent.Semaphore(int)";

    /** One process that chooses between two values for ever, and does something else besides. */
    private static final class Machine implements StateMachine {
        private final Runnable inOperation;
        private final Runnable inNext;

        Machine(Runnable inOperation, Runnable inNext) {
            this.inOperation = inOperation;
            this.inNext = inNext;
        }

        @Override
        public Operation operation(State s) {
            inOperation.run();
            return Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));
        }

        @Override
        public State next(State s, Value answer) {
            inNext.run();
            return s;
        }
    }

    private static Report run(boolean scan, Runnable inOperation, Runnable inNext) {
        StateMachineProgram p = StateMachineProgram.builder()
                .process("P", State.of("p"), new Machine(inOperation, inNext)).build();
        ObligationRunner runner = new ObligationRunner(p, 1,
                List.of(Template.named("a").state("P", State.of("p")).build()));
        if (!scan) {
            // The seam of the tests of the package, to see what the run itself detects.
            try {
                java.lang.reflect.Field f = ObligationRunner.class.getDeclaredField("scanCode");
                f.setAccessible(true);
                f.setBoolean(runner, false);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }
        Report r = runner.run();
        System.out.println("S5 AGENT scan " + scan + " " + r);
        return r;
    }

    /** Twice: refused by the scan before any run, and, without the scan, by JMC in the run. */
    private static void refused(Runnable inOperation, Runnable inNext) {
        Report scanned = run(true, inOperation, inNext);
        assertEquals("UNSUPPORTED", scanned.answer().name(), scanned.toString());
        assertEquals(0, scanned.programs(), scanned.toString());
        assertTrue(scanned.toString().contains("java.util.concurrent.Semaphore"), scanned.toString());
        Report r = run(false, inOperation, inNext);
        assertEquals("UNSUPPORTED", r.answer().name(), r.toString());
        assertEquals(1, r.programs(), r.toString());
        assertEquals("UNSUPPORTED", r.result("a", 1).answer().name(), r.toString());
        assertTrue(r.result("a", 1).reason().contains(CALL), r.toString());
        for (Report x : List.of(scanned, r)) {
            assertFalse(x.toString().toLowerCase().contains("proved"), x.toString());
        }
    }

    private static final class Nothing implements Runnable {
        @Override
        public void run() {}
    }

    private static final class Call implements Runnable {
        @Override
        public void run() {
            new Semaphore(1);
        }
    }

    private static final class CallAndCatch implements Runnable {
        @Override
        public void run() {
            try {
                new Semaphore(1);
            } catch (RuntimeException e) {
                // A program can do this.
            }
        }
    }

    private static final class Random implements Runnable {
        @Override
        public void run() {
            new JmcRandom().nextInt();
        }
    }

    @Test
    void control_provedUnderTheAgent() {
        Report r = run(true, new Nothing(), new Nothing());
        assertEquals("PROVED_UNDER_THE_ASSUMPTIONS", r.answer().name(), r.toString());
        assertEquals(2, r.executions());
        assertTrue(r.toString().contains(Answer.ASSUMPTION));
    }

    @Test
    void inNext() {
        refused(new Nothing(), new Call());
    }

    @Test
    void inNext_caught() {
        refused(new Nothing(), new CallAndCatch());
    }

    @Test
    void inOperation() {
        refused(new Call(), new Nothing());
    }

    @Test
    void inOperation_caught() {
        refused(new CallAndCatch(), new Nothing());
    }

    @Test
    void jmcRandom() {
        assertNotEquals("PROVED_UNDER_THE_ASSUMPTIONS", run(true, new Nothing(), new Random()).answer().name());
        assertNotEquals("PROVED_UNDER_THE_ASSUMPTIONS", run(false, new Nothing(), new Random()).answer().name());
    }

    /** The state err is a static field of the library; its read in rewritten code is no input of the process. */
    @Test
    void errorState() {
        StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("p"), new Fails()).build();
        Report r = new ObligationRunner(p, 1, List.of(Template.named("a").state("P", State.of("p")).build())).run();
        assertEquals("FAILED", r.answer().name(), r.toString());
        assertEquals("ERROR_STATE", r.result("a", 1).counterexample().kind().name());
    }

    private static final class Fails implements StateMachine {
        @Override
        public Operation operation(State s) {
            return Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));
        }

        @Override
        public State next(State s, Value answer) {
            return org.mpi_sws.jmc.api.mp.Symbolic.eval(answer.get(0).eq(1)) ? State.ERR : s;
        }
    }
}
