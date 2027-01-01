package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.mp.obligation.ObligationRunner;
import org.mpi_sws.jmc.mp.obligation.Report;
import org.mpi_sws.jmc.mp.obligation.Result;
import org.mpi_sws.jmc.mp.obligation.State;
import org.mpi_sws.jmc.mp.obligation.StateMachine;
import org.mpi_sws.jmc.mp.obligation.StateMachineProgram;
import org.mpi_sws.jmc.mp.obligation.Template;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Random;

/**
 * A refused call in a static initialiser with several obligations, and sources made before the run, under the agent:
 * plan/ind/cav/S5-TESTS.md 18 (RR1, RR2).
 */
@JmcIgnoreInstrumentation
class S5RecordedRefusalTest {

    /** Two obligations: from p and from q. */
    static Report run(boolean scan, StateMachine m) {
        StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("p"), m).build();
        ObligationRunner runner = new ObligationRunner(p, 1, List.of(
                Template.named("a").state("P", State.of("p")).build(),
                Template.named("b").state("P", State.of("q")).build()));
        try {
            Field f = ObligationRunner.class.getDeclaredField("scanCode");
            f.setAccessible(true);
            f.setBoolean(runner, scan);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
        return runner.run();
    }

    private static void refused(Report r, String... names) {
        assertEquals("UNSUPPORTED", r.answer().name(), r.toString());
        assertFalse(r.toString().contains("PROVED"), r.toString());
        for (String t : List.of("a", "b")) {
            Result x = r.result(t, 1);
            assertEquals("UNSUPPORTED", x.answer().name(), r.toString());
            boolean named = false;
            for (String n : names) {
                named |= x.reason().contains(n);
            }
            assertTrue(named, "not named: " + x);
        }
    }

    private static void initialiser(String what, StateMachine m, String holder, boolean handled) {
        for (boolean scan : new boolean[] {true, false}) {
            for (int call = 1; call <= 2; call++) {
                Report r = run(scan, m);
                System.out.println("S5 TEXT RR1 " + what + ", scan " + scan + ", call " + call + ": "
                        + r.toString().replace('\n', ' '));
                if (scan) {
                    // The scan can name something else first, as the handler.
                    assertEquals("UNSUPPORTED", r.answer().name(), r.toString());
                    assertEquals(0, r.programs(), r.toString());
                    assertFalse(r.toString().contains("PROVED"), r.toString());
                    continue;
                }
                if (handled) {
                    // The program swallows the error of the unusable class: JMC must remember it.
                    refused(r, "Semaphore", "initialis", holder);
                    continue;
                }
                refused(r, "Semaphore", "NoClassDefFoundError", "ExceptionInInitializerError", holder);
            }
        }
        Report clean = run(true, new S5RefusalPrograms.Clean());
        System.out.println("S5 TEXT RR1 " + what + ", clean afterwards: " + clean.answer().name());
        assertTrue(clean.answer().name().equals("PROVED_UNDER_THE_ASSUMPTIONS") || clean.toString().contains("JVM"), clean.toString());
    }

    @Test
    void rr1_inAStaticInitialiser() {
        initialiser("not caught", new S5RefusalPrograms.Uses(), "Holder1", false);
    }

    @Test
    void rr1_inAStaticInitialiser_linkageErrorCaught() {
        initialiser("LinkageError caught", new S5RefusalPrograms.UsesAndCatchesLinkageError(), "Holder2", true);
    }

    @Test
    void rr1_inAStaticInitialiser_allCaught() {
        initialiser("Throwable caught", new S5RefusalPrograms.UsesAndCatchesAll(), "Holder3", true);
    }

    private static void before(String what, StateMachine m) {
        for (int i = 0; i < 40; i++) {
            Report r = run(true, m);
            assertEquals("UNSUPPORTED", r.answer().name(), what + ": " + r);
            assertEquals(0, r.executions(), what + ": " + r);
            assertFalse(r.toString().contains("PROVED"), what + ": " + r);
        }
    }

    @Test
    void rr2_madeBeforeTheRun() {
        before("Random of the constructor", new S5RefusalPrograms.RandomOfTheConstructor());
        before("Random given", new S5RefusalPrograms.RandomGiven(new Random()));
        before("Clock of the constructor", new S5RefusalPrograms.ClockOfTheConstructor());
        StateMachine counter = null;
        try {
            counter = new S5RefusalPrograms.CounterOfTheConstructor();
        } catch (NullPointerException e) {
            System.out.println("S5 TEXT RR2 new AtomicInteger outside a check: " + e.getMessage());
        }
        if (counter != null) {
            before("AtomicInteger of the constructor", counter);
        }
        before("own object given", new S5RefusalPrograms.OwnObjectGiven(new S5RefusalPrograms.ReadsTheClock()));
        try {
            assertTrue(S5RefusalPrograms.StaticSource.RANDOM != null);
            assertNotEquals("on", System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY), "JMC refuses it");
        } catch (ExceptionInInitializerError e) {
            System.out.println("S5 TEXT RR2 class with a static field outside a check: " + e.getCause());
        } catch (JmcUnsupportedFeatureException e) {
            // The agent runs the static initialisers itself (jmcManagedStatics=on).
            assertEquals("on", System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY), e.toString());
            assertTrue(e.getMessage().contains("has a static initializer and is used outside a check"), e.toString());
        }
        before("Random of a static field", new S5RefusalPrograms.RandomOfAStaticField());
    }
}
