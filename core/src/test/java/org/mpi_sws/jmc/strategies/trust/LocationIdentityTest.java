package org.mpi_sws.jmc.strategies.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

/**
 * The location of an access: the object itself, compared by identity, or, compared by value, the
 * name of the class for a static field and the number of a monitor. The tests that
 * expect two objects to have two locations compare hash codes made from identity hash codes, which
 * coincide with a negligible probability.
 */
class LocationIdentityTest {

    /** An object whose methods cannot be called. */
    private static final class Untouchable {
        @Override
        public int hashCode() {
            throw new AssertionError("hashCode() called");
        }

        @Override
        public boolean equals(Object other) {
            throw new AssertionError("equals() called");
        }

        /** The hash code that JMC looks for on instrumented objects. */
        public int jmcHashCode() {
            throw new AssertionError("jmcHashCode() called");
        }
    }

    private static int location(Object instance, String field) {
        return new Location(instance, field).hashCode();
    }

    @Test
    void equalObjects_haveTwoLocations() {
        assertNotEquals(
                location(new ArrayList<Integer>(), "f"), location(new ArrayList<Integer>(), "f"));
    }

    @Test
    void changedObject_keepsItsLocation() {
        List<Integer> list = new ArrayList<>();
        int before = location(list, "f");
        list.add(1);
        assertEquals(before, location(list, "f"));
    }

    @Test
    void twoFieldsOfOneObject_haveTwoLocations() {
        Object o = new Object();
        assertNotEquals(location(o, "f"), location(o, "g"));
    }

    @Test
    void noMethodOfTheObject_isCalled() {
        Object o = new Untouchable();
        assertEquals(location(o, "f"), location(o, "f"));
    }

    @Test
    void className_isComparedByValue() {
        assertEquals(location(new String("p/C"), "f"), location(new String("p/C"), "f"));
    }

    @Test
    void twoClassNames_haveTwoLocations() {
        assertNotEquals(location("p/C", "f"), location("p/D", "f"));
    }

    /** The events of a monitor carry its number, which can be in different boxes. */
    @Test
    void monitorNumber_isComparedByValue() {
        Integer a = Integer.valueOf(1000);
        Integer b = Integer.valueOf(1000);
        assertNotSame(a, b, "the test needs two boxes of one number");
        assertEquals(location(a, "[monitor]"), location(b, "[monitor]"));
    }

    @Test
    void twoMonitorNumbers_haveTwoLocations() {
        assertNotEquals(location(1000, "[monitor]"), location(1001, "[monitor]"));
    }

    /** An event without an instance is an access of a static field of the owner class. */
    @Test
    void staticAccesses_ofOneField_haveOneLocation() {
        assertEquals(
                Location.fromRuntimeEvent(staticRead(new String("p/C"))).hashCode(),
                Location.fromRuntimeEvent(staticRead(new String("p/C"))).hashCode());
    }

    private static JmcRuntimeEvent staticRead(String owner) {
        return new JmcRuntimeEvent.Builder()
                .type(JmcRuntimeEvent.Type.READ_EVENT)
                .taskId(1L)
                .param("instance", null)
                .param("owner", owner)
                .param("name", "f")
                .param("descriptor", "I")
                .build();
    }
}
