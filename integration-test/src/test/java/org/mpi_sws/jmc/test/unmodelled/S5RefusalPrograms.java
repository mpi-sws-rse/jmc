package org.mpi_sws.jmc.test.unmodelled;

import org.mpi_sws.jmc.mp.obligation.Operation;
import org.mpi_sws.jmc.mp.obligation.State;
import org.mpi_sws.jmc.mp.obligation.StateMachine;
import org.mpi_sws.jmc.mp.obligation.Value;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.time.Clock;
import java.util.Random;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/** The machines of S5RecordedRefusalTest and S5UninstrumentedTest, rewritten by the agent. */
class S5RefusalPrograms {

    private S5RefusalPrograms() {}

    /** Chooses for ever; goes to the state bad if the number is odd. */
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

    // ---- a refused call in a static initialiser; each program has a class of its own to initialise

    static final class Holder1 {
        static final Object S = new Semaphore(1);
    }

    static final class Uses extends Loop {
        @Override
        int number() {
            return Holder1.S == null ? 1 : 0;
        }
    }

    static final class Holder2 {
        static final Object S = new Semaphore(1);
    }

    static final class UsesAndCatchesLinkageError extends Loop {
        @Override
        int number() {
            try {
                return Holder2.S == null ? 1 : 0;
            } catch (LinkageError e) {
                return 0;
            }
        }
    }

    static final class Holder3 {
        static final Object S = new Semaphore(1);
    }

    static final class UsesAndCatchesAll extends Loop {
        @Override
        int number() {
            try {
                return Holder3.S == null ? 1 : 0;
            } catch (Throwable e) {
                return 0;
            }
        }
    }

    // ---- made before the run

    static final class RandomOfTheConstructor extends Loop {
        private final Random held = new Random();

        @Override
        int number() {
            return held.nextInt();
        }
    }

    static final class RandomGiven extends Loop {
        private final Random held;

        RandomGiven(Random held) {
            this.held = held;
        }

        @Override
        int number() {
            return held.nextInt();
        }
    }

    static final class StaticSource {
        static final Random RANDOM = new Random();
    }

    static final class RandomOfAStaticField extends Loop {
        @Override
        int number() {
            return StaticSource.RANDOM.nextInt();
        }
    }

    static final class ClockOfTheConstructor extends Loop {
        private final Clock held = Clock.systemUTC();

        @Override
        int number() {
            return (int) held.millis();
        }
    }

    static final class CounterOfTheConstructor extends Loop {
        private final AtomicInteger held = new AtomicInteger();

        @Override
        int number() {
            return held.getAndIncrement() / 5;
        }
    }

    interface Numbers {
        int get();
    }

    static final class ReadsTheClock implements Numbers {
        @Override
        public int get() {
            return (int) (System.nanoTime() >>> 4);
        }
    }

    static final class OwnObjectGiven extends Loop {
        private final Numbers held;

        OwnObjectGiven(Numbers held) {
            this.held = held;
        }

        @Override
        int number() {
            return held.get();
        }
    }
}
