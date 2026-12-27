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

    /** A number of the program, whose hash code changes with its field. */
    private static final class Counter extends Number {
        private int value;

        @Override
        public int hashCode() {
            return value;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Counter counter && counter.value == value;
        }

        @Override
        public int intValue() {
            return value;
        }

        @Override
        public long longValue() {
            return value;
        }

        @Override
        public float floatValue() {
            return value;
        }

        @Override
        public double doubleValue() {
            return value;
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
    void aNumberOfTheProgramIsAnObject() {
        Counter a = new Counter();
        Integer number = store.numberOf(new Location(a, "value"));
        assertNotEquals(number, store.numberOf(new Location(new Counter(), "value")));
        a.value = 1;
        assertEquals(number, store.numberOf(new Location(a, "value")));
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
        store.startExecution();
        Integer third = store.numberOf(new Location(new Same(), "x"));
        assertNotEquals(first, third);
        assertNotEquals(second, third);
    }
}
