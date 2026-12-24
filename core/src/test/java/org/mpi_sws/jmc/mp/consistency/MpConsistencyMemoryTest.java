package org.mpi_sws.jmc.mp.consistency;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;

import java.util.List;
import java.util.Optional;

/**
 * Shared memory in {@link MpConsistency#check}: the memory clauses of well-formedness (a read reads exactly one
 * source of its own location; a location's coherence list holds exactly its writes, each once) and sequential
 * consistency (acyclic {@code po ∪ rf ∪ mrf ∪ co ∪ fr}). Graphs written by hand; the expected verdicts are derived
 * by hand next to each case.
 */
class MpConsistencyMemoryTest {

    private static EventKey k(long t, long i) {
        return new EventKey(t, i);
    }

    private static Optional<MpConsistency.Violation> check(ExecutionGraph.Builder b) {
        return MpConsistency.check(b.build());
    }

    /** Store buffering, {@code x := 1; a := y ‖ y := 1; b := x}: threads 2 and 3. */
    private static ExecutionGraph.Builder storeBuffering() {
        return new ExecutionGraph.Builder()
                .add(GraphEvent.of(k(2, 0), new MpLabel.Write("x", "I:1")))
                .add(GraphEvent.of(k(2, 1), new MpLabel.Read("y")))
                .add(GraphEvent.of(k(3, 0), new MpLabel.Write("y", "I:1")))
                .add(GraphEvent.of(k(3, 1), new MpLabel.Read("x")))
                .co("x", List.of(k(2, 0)))
                .co("y", List.of(k(3, 0)));
    }

    @Test
    void storeBuffering_bothReadInit_isNotSc() {
        // 2.1 reads init of y: fr 2.1 -> 3.0 -po-> 3.1; 3.1 reads init of x: fr 3.1 -> 2.0 -po-> 2.1. A cycle.
        Optional<MpConsistency.Violation> v = check(storeBuffering().readsInit(k(2, 1)).readsInit(k(3, 1)));
        assertTrue(v.isPresent() && v.get().clause().equals("SC (hb acyclic)"), String.valueOf(v));
    }

    @Test
    void storeBuffering_oneReadsTheWrite_isSc() {
        // 3.1 reads 2.0: 2.0 -mrf-> 3.1; 2.1 reads init of y: fr 2.1 -> 3.0 -po-> 3.1. No cycle.
        assertEquals(Optional.empty(), check(storeBuffering().readsInit(k(2, 1)).readsFromWrite(k(3, 1), k(2, 0))));
        assertEquals(Optional.empty(),
                check(storeBuffering().readsFromWrite(k(2, 1), k(3, 0)).readsFromWrite(k(3, 1), k(2, 0))));
    }

    @Test
    void readOfAnotherLocation_refused() {
        Optional<MpConsistency.Violation> v = check(storeBuffering().readsFromWrite(k(2, 1), k(2, 0))
                .readsInit(k(3, 1)));
        assertTrue(v.isPresent() && v.get().clause().equals("SC (mrf location)"), String.valueOf(v));
    }

    @Test
    void readWithoutSource_refused() {
        Optional<MpConsistency.Violation> v = check(storeBuffering().readsInit(k(2, 1)));
        assertTrue(v.isPresent() && v.get().clause().equals("SC (mrf total)"), String.valueOf(v));
    }

    @Test
    void missingCoherenceEntry_refused() {
        Optional<MpConsistency.Violation> v = check(storeBuffering().co("y", List.of()).readsInit(k(2, 1))
                .readsInit(k(3, 1)));
        assertTrue(v.isPresent() && v.get().clause().equals("SC (co lists every write)"), String.valueOf(v));
    }

    @Test
    void coherenceListWithAWriteOfAnotherLocation_refused() {
        Optional<MpConsistency.Violation> v = check(storeBuffering().co("x", List.of(k(2, 0), k(3, 0)))
                .readsInit(k(2, 1)).readsFromWrite(k(3, 1), k(2, 0)));
        assertTrue(v.isPresent() && v.get().clause().equals("SC (co lists the writes of its location)"),
                String.valueOf(v));
    }

    @Test
    void coherenceAgainstProgramOrder_isNotSc() {
        // x := 1; x := 2 in one thread with co 1.1 before 1.0: co 2.1 -> 2.0 against po 2.0 -> 2.1.
        ExecutionGraph.Builder b = new ExecutionGraph.Builder()
                .add(GraphEvent.of(k(2, 0), new MpLabel.Write("x", "I:1")))
                .add(GraphEvent.of(k(2, 1), new MpLabel.Write("x", "I:2")))
                .co("x", List.of(k(2, 1), k(2, 0)));
        Optional<MpConsistency.Violation> v = check(b);
        assertTrue(v.isPresent() && v.get().clause().equals("SC (hb acyclic)"), String.valueOf(v));
        b.co("x", List.of(k(2, 0), k(2, 1)));
        assertEquals(Optional.empty(), check(b));
    }

    @Test
    void readOfAnOverwrittenValueInItsOwnThread_isNotSc() {
        // x := 1; a := x reading init: fr 2.1 -> 2.0 against po 2.0 -> 2.1.
        ExecutionGraph.Builder b = new ExecutionGraph.Builder()
                .add(GraphEvent.of(k(2, 0), new MpLabel.Write("x", "I:1")))
                .add(GraphEvent.of(k(2, 1), new MpLabel.Read("x")))
                .co("x", List.of(k(2, 0)))
                .readsInit(k(2, 1));
        Optional<MpConsistency.Violation> v = check(b);
        assertTrue(v.isPresent() && v.get().clause().equals("SC (hb acyclic)"), String.valueOf(v));
    }

    /**
     * {@code faa ‖ faa ‖ x := 5} in threads 2, 3 and 4, the second operation's write only if {@code secondWrites}, the
     * writes in the order {@code co}; 2.0 reads the initial value.
     */
    private static ExecutionGraph.Builder pairs(boolean secondWrites, List<EventKey> co) {
        ExecutionGraph.Builder b = new ExecutionGraph.Builder()
                .add(GraphEvent.of(k(2, 0), new MpLabel.Read("x", true)))
                .add(GraphEvent.of(k(2, 1), new MpLabel.Write("x", "I:1", true)))
                .add(GraphEvent.of(k(3, 0), new MpLabel.Read("x", true)));
        if (secondWrites) {
            b.add(GraphEvent.of(k(3, 1), new MpLabel.Write("x", "I:2", true)));
        }
        return b.add(GraphEvent.of(k(4, 0), new MpLabel.Write("x", "I:5"))).co("x", co).readsInit(k(2, 0));
    }

    private static void notAtomic(ExecutionGraph.Builder b) {
        Optional<MpConsistency.Violation> v = check(b);
        assertTrue(v.isPresent() && v.get().clause().equals("SC (atomicity)"), String.valueOf(v));
    }

    @Test
    void exclusiveWriteDirectlyAfterItsReadsSource_isAtomic() {
        assertEquals(Optional.empty(), check(pairs(true, List.of(k(2, 1), k(3, 1), k(4, 0)))
                .readsFromWrite(k(3, 0), k(2, 1))));
        assertEquals(Optional.empty(), check(pairs(true, List.of(k(2, 1), k(4, 0), k(3, 1)))
                .readsFromWrite(k(3, 0), k(4, 0))));
    }

    @Test
    void writeBetweenAnExclusiveReadsSourceAndItsWrite_isNotAtomic() {
        // 2.0 reads the initial value, 4.0 lies before 2.1.
        notAtomic(pairs(true, List.of(k(4, 0), k(2, 1), k(3, 1))).readsFromWrite(k(3, 0), k(2, 1)));
        // 3.0 reads 2.1, 4.0 lies between 2.1 and 3.1.
        notAtomic(pairs(true, List.of(k(2, 1), k(4, 0), k(3, 1))).readsFromWrite(k(3, 0), k(2, 1)));
    }

    @Test
    void twoExclusivePairsOfOneSource_areNotAtomicInAnyOrder() {
        notAtomic(pairs(true, List.of(k(2, 1), k(3, 1), k(4, 0))).readsInit(k(3, 0)));
        notAtomic(pairs(true, List.of(k(3, 1), k(2, 1), k(4, 0))).readsInit(k(3, 0)));
    }

    @Test
    void exclusiveReadWithoutItsWrite_isNotConstrained() {
        assertEquals(Optional.empty(), check(pairs(false, List.of(k(2, 1), k(4, 0))).readsInit(k(3, 0))));
    }

    @Test
    void exclusiveWriteWithoutItsRead_refused() {
        ExecutionGraph.Builder b = new ExecutionGraph.Builder()
                .add(GraphEvent.of(k(2, 0), new MpLabel.Read("x")))
                .add(GraphEvent.of(k(2, 1), new MpLabel.Write("x", "I:1", true)))
                .co("x", List.of(k(2, 1))).readsInit(k(2, 0));
        Optional<MpConsistency.Violation> v = check(b);
        assertTrue(v.isPresent() && v.get().clause().equals("SC (an exclusive write follows its exclusive read)"),
                String.valueOf(v));
    }

    @Test
    void memoryReadsFromIsInPorf() {
        ExecutionGraph g = storeBuffering().readsInit(k(2, 1)).readsFromWrite(k(3, 1), k(2, 0)).build();
        assertTrue(g.porfBefore(k(2, 0), k(3, 1)));
        assertTrue(!g.porfBefore(k(3, 0), k(2, 1)));
    }
}
