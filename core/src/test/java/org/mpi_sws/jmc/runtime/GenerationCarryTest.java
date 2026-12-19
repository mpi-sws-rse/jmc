package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The generation a thread that is no carrier carries ({@link Generation#carry}, {@link Generation#restore}), on fresh
 * threads, each step recorded and compared as a whole. Moves the generation on, as every iteration reset does.
 */
class GenerationCarryTest {

    private static List<String> on(Thread t, List<String> seen) throws InterruptedException {
        t.start();
        t.join(10_000L);
        return seen;
    }

    /**
     * A plain thread: nothing carried counts as current; carried, it is left over once the generation moves; restored
     * to what it carried before (nothing), it counts as current again. Mutant: {@code restore} keeps the value.
     */
    @Test
    void restoreToNothingCarried() throws Exception {
        List<String> seen = new ArrayList<>();
        on(new Thread(() -> {
            seen.add("nothing carried: " + Generation.isLeftover());
            long before = Generation.carry(Generation.current());
            seen.add("before: " + before);
            seen.add("carried, current: " + Generation.isLeftover());
            Generation.advance();
            seen.add("carried, moved on: " + Generation.isLeftover());
            Generation.restore(before);
            seen.add("restored: " + Generation.isLeftover());
        }), seen);
        assertEquals(List.of("nothing carried: false", "before: " + GenerationCarrier.NONE, "carried, current: false",
                "carried, moved on: true", "restored: false"), seen);
    }

    /**
     * Nested: an inner carry of an older generation, then the restore gives back the outer one (current). Mutant:
     * {@code restore} removes the value instead of restoring the outer one.
     */
    @Test
    void nestedRestoreGivesBackTheOuterGeneration() throws Exception {
        List<String> seen = new ArrayList<>();
        on(new Thread(() -> {
            long old = Generation.current();
            Generation.advance();
            long outer = Generation.carry(Generation.current());
            long inner = Generation.carry(old);
            seen.add("inner (older): " + Generation.isLeftover());
            Generation.restore(inner);
            seen.add("outer again: " + Generation.isLeftover());
            seen.add("outer value returned by the inner carry: " + (inner == Generation.current()));
            Generation.advance();
            seen.add("outer, moved on: " + Generation.isLeftover());
            Generation.restore(outer);
            seen.add("restored to nothing: " + Generation.isLeftover());
        }), seen);
        assertEquals(List.of("inner (older): true", "outer again: false",
                "outer value returned by the inner carry: true",
                "outer, moved on: true", "restored to nothing: false"), seen);
    }

    /** A carrier whose own work is current. */
    static final class Carrier extends Thread implements GenerationCarrier {
        private final long g;

        Carrier(Runnable r, long g) {
            super(r);
            this.g = g;
        }

        @Override
        public final long carriedGeneration() {
            return g;
        }
    }

    /**
     * A carrier is judged by its own work: carrying an older generation on it (a carrier running a process directly)
     * does not make it left over while its own work is current. Mutant: the thread-local is read first.
     */
    @Test
    void carrierIsJudgedByItsOwnWork() throws Exception {
        List<String> seen = new ArrayList<>();
        long old = Generation.current();
        Generation.advance();
        on(new Carrier(() -> {
            long before = Generation.carry(old);
            seen.add("carrier carrying an older generation: " + Generation.isLeftover());
            Generation.restore(before);
        }, Generation.current()), seen);
        assertEquals(List.of("carrier carrying an older generation: false"), seen);
    }
}
