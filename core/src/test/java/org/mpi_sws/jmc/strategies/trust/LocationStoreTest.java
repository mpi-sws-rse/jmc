package org.mpi_sws.jmc.strategies.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class LocationStoreTest {

    /** All its objects have the same hash code and are equal. */
    private static final class Same {
        @Override
        public int hashCode() {
            return 1;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Same;
        }
    }

    private final LocationStore store = new LocationStore();

    @Test
    void objectsWithTheSameHashCodeAreTwoLocations() {
        Same a = new Same();
        Same b = new Same();
        assertEquals(new Location(a, "x").hashCode(), new Location(b, "x").hashCode());
        Integer number = store.numberOf(new Location(a, "x"));
        assertNotEquals(number, store.numberOf(new Location(b, "x")));
        assertNotEquals(number, store.numberOf(new Location(a, "y")));
        assertEquals(number, store.numberOf(new Location(a, "x")));
    }

    @Test
    void monitorsAndClassesAreNamedByValue() {
        assertEquals(
                store.numberOf(new Location(Integer.valueOf(1000), "[monitor]")),
                store.numberOf(new Location(Integer.valueOf(1000), "[monitor]")));
        assertEquals(
                store.numberOf(new Location(new String("C I"), "x")),
                store.numberOf(new Location(new String("C I"), "x")));
    }

    @Test
    void theNextExecutionGivesTheNumbersToItsObjects() {
        Same a = new Same();
        Same b = new Same();
        Integer first = store.numberOf(new Location(a, "x"));
        Integer second = store.numberOf(new Location(b, "x"));
        store.startExecution();
        Same newA = new Same();
        Same newB = new Same();
        assertTrue(store.assign(first, new Location(newA, "x")));
        assertTrue(store.assign(first, new Location(newA, "x")));
        assertFalse(store.assign(first, new Location(newB, "x")), "the number of another object");
        assertEquals(first, store.numberOf(new Location(newA, "x")));
        store.startExecution();
        assertTrue(store.assign(first, new Location(newA, "x")));
        assertFalse(store.assign(second, new Location(newA, "x")), "an object with another number");
        assertNotEquals(second, store.numberOf(new Location(new Same(), "x")), "a new number");
    }
}
