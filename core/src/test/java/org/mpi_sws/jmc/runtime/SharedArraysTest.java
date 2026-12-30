package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.SharedArrays.Accesses;
import org.mpi_sws.jmc.runtime.SharedArrays.Range;

/** Which earlier accesses to an array an access is compared with, in a fixed order of the accesses. */
class SharedArraysTest {

    private final Accesses accesses = new Accesses(1);

    /** Task 1 writes an element after {@code events} events. */
    private void write(int index, long events) {
        accesses.keep(new Range(1, true, index, index + 1, null), events);
    }

    /** What the check says when task 2, whose last event has the number {@code last}, reads an element. */
    private String read(int index, long last) {
        return accesses.limit(new Range(2, false, index, index + 1, null), last);
    }

    @Test
    void anEventBetween() {
        write(0, 5);
        assertEquals(SharedArrays.LIMIT, read(0, 5));
        assertNull(read(0, 6));
        assertNull(read(1, 5));
    }

    @Test
    void readsOnly() {
        accesses.keep(new Range(1, false, 0, 9, null), 1);
        assertNull(read(0, 0));
    }

    @Test
    void twoLoopsThatMeet() {
        for (int i = 2; i < 5; i++) {
            write(i, 1);
        }
        for (int i = 0; i < 3; i++) {
            write(i, 1);
        }
        for (int i = 0; i < 5; i++) {
            assertEquals(SharedArrays.LIMIT, read(i, 1), "element " + i);
        }
        assertNull(read(5, 1));
    }

    @Test
    void downwards() {
        for (int i = 999; i >= 0; i--) {
            write(i, 1);
        }
        assertEquals(SharedArrays.LIMIT, read(999, 1));
        assertEquals(SharedArrays.LIMIT, read(0, 1));
    }

    /** Twenty separate elements, over and over. */
    @Test
    void repeatsPushNothingOut() {
        write(0, 1);
        for (int k = 0; k < 100; k++) {
            for (int j = 0; j < 20; j++) {
                write(2 + 2 * j, 1);
            }
        }
        assertEquals(SharedArrays.LIMIT, read(0, 1));
        assertEquals(SharedArrays.LIMIT, read(40, 1));
        assertNull(read(1, 1));
    }

    /** An older range that is repeated later counts with its later time. */
    @Test
    void theLastTimeCounts() {
        for (int k = 1; k <= 2; k++) {
            for (int j = 0; j < 20; j++) {
                write(2 * j, k);
            }
        }
        for (int j = 0; j < 20; j++) {
            assertEquals(SharedArrays.LIMIT, read(2 * j, 2), "element " + 2 * j);
        }
    }

    @Test
    void codeThatIsSeenComesFirst() {
        accesses.keep(new Range(1, true, 0, 1, "E.m"), 1);
        assertEquals(SharedArrays.UNSEEN + "E.m", read(0, 1));
        accesses.keep(new Range(3, true, 0, 1, null), 1);
        assertEquals(SharedArrays.LIMIT, read(0, 1));
        accesses.keep(new Range(3, true, 0, 1, "E.m"), 1);
        assertEquals(SharedArrays.LIMIT, read(0, 1));
    }
}
