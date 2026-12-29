package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.obligation.ObligationRunner;
import org.mpi_sws.jmc.mp.obligation.Operation;
import org.mpi_sws.jmc.mp.obligation.Report;
import org.mpi_sws.jmc.mp.obligation.State;
import org.mpi_sws.jmc.mp.obligation.StateMachine;
import org.mpi_sws.jmc.mp.obligation.StateMachineProgram;
import org.mpi_sws.jmc.mp.obligation.Template;
import org.mpi_sws.jmc.mp.obligation.Value;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.time.Instant;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.IntSupplier;

/** The scan for random numbers and clocks on code that the agent has rewritten: S5-TESTS.md 15 (SC6). */
class S5AgentScanTest {
    /** Wrong if the number is odd. */
    abstract static class Loop implements StateMachine {
        abstract int number();

        @Override
        public Operation operation(State s) {
            return Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));
        }

        @Override
        public State next(State s, Value answer) {
            return (number() & 1) == 1 ? State.of("bad") : s;
        }
    }

    static final class Clean extends Loop {
        @Override
        int number() {
            return 0;
        }
    }

    static final class Seeded extends Loop {
        @Override
        int number() {
            return new Random(42).nextInt() & 2;
        }
    }

    static final class ByRandom extends Loop {
        @Override
        int number() {
            return new Random().nextInt();
        }
    }

    static final class ByMath extends Loop {
        @Override
        int number() {
            return (int) (Math.random() * 1000);
        }
    }

    static final class ByThreadLocal extends Loop {
        @Override
        int number() {
            return ThreadLocalRandom.current().nextInt();
        }
    }

    static final class ByNano extends Loop {
        @Override
        int number() {
            return (int) (System.nanoTime() >>> 4);
        }
    }

    static final class ByMillis extends Loop {
        @Override
        int number() {
            return (int) System.currentTimeMillis();
        }
    }

    static final class ByInstant extends Loop {
        @Override
        int number() {
            return Instant.now().getNano() >>> 10;
        }
    }

    static final class ByLambda extends Loop {
        @Override
        int number() {
            IntSupplier f = () -> new Random().nextInt();
            return f.getAsInt();
        }
    }

    static final class Helper {
        static int get() {
            return (int) (System.nanoTime() >>> 4);
        }
    }

    static final class ByHelper extends Loop {
        @Override
        int number() {
            return Helper.get();
        }
    }

    private static Report run(StateMachine m) {
        StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("p"), m).build();
        return new ObligationRunner(p, 1, List.of(Template.named("a").state("P", State.of("p")).build())).run();
    }

    private static void refused(StateMachine m, String text) {
        for (int i = 0; i < 40; i++) {
            Report r = run(m);
            assertEquals("UNSUPPORTED", r.answer().name(), r.toString());
            assertEquals(0, r.executions(), r.toString());
            assertTrue(r.toString().contains(text), r.toString());
        }
    }

    @Test
    void sources() {
        refused(new ByRandom(), "Random");
        refused(new ByMath(), "random");
        refused(new ByThreadLocal(), "ThreadLocalRandom");
        refused(new ByNano(), "nanoTime");
        refused(new ByMillis(), "currentTimeMillis");
        refused(new ByInstant(), "Instant");
    }

    @Test
    void places() {
        refused(new ByLambda(), "Random");
        refused(new ByHelper(), "nanoTime");
    }

    @Test
    void clean() {
        Report r = run(new Clean());
        assertEquals("PROVED_UNDER_THE_ASSUMPTIONS", r.answer().name(), r.toString());
        assertEquals(2, r.executions());
        String seeded = run(new Seeded()).answer().name();
        System.out.println("S5 RATE SC6 seeded: " + seeded);
        assertTrue(seeded.equals("PROVED_UNDER_THE_ASSUMPTIONS") || seeded.equals("UNSUPPORTED"), seeded);
    }
}
