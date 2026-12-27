package org.mpi_sws.jmc.strategies.trust;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Gives each location of the program a number, which stands for it in the execution graph.
 *
 * <p>A location is a member of an object. An execution that is run again makes new objects, so
 * while the graph is run again its numbers are given to the locations of the new run, one by one as
 * the events are repeated. After that, a location that has no number yet gets a new one. Objects
 * are told apart by reference: hash codes can be equal for different objects.
 */
public class LocationStore {
    /** The number of the location that thread start, finish and join events are on. */
    public static final Integer ThreadLocation = "thread".hashCode();

    /** The last number given. */
    private int last;

    /** The number of each location of the current execution, and the reverse. */
    private final Map<Key, Integer> numbers = new HashMap<>();
    private final Map<Integer, Key> locations = new HashMap<>();

    /** A location, equal to another one only if the object is the same. */
    private record Key(Object instance, String member) {
        @Override
        public boolean equals(Object other) {
            return other instanceof Key key
                    && (instance == key.instance || isName(instance) && instance.equals(key.instance))
                    && Objects.equals(member, key.member);
        }

        @Override
        public int hashCode() {
            int object = isName(instance) ? instance.hashCode() : System.identityHashCode(instance);
            return 31 * object + Objects.hashCode(member);
        }

        /** Whether the object only names something: the class of a static field, or a monitor. */
        private static boolean isName(Object instance) {
            return instance instanceof String || instance instanceof Integer;
        }
    }

    /** Forgets the objects of the last execution. Its numbers are not used again. */
    public void startExecution() {
        numbers.clear();
        locations.clear();
    }

    /**
     * Returns the number of a location of the current execution, a new one if it has none.
     *
     * @param location the location
     * @return its number
     */
    public Integer numberOf(Location location) {
        Key key = new Key(location.instance, location.param);
        Integer number = numbers.get(key);
        if (number == null) {
            do {
                last++;
            } while (ThreadLocation.equals(last));
            number = last;
            numbers.put(key, number);
            locations.put(number, key);
        }
        return number;
    }

    /**
     * Gives a number of the graph to the location that the current execution has at the same place.
     *
     * @param number the number in the graph
     * @param location the location in the current execution
     * @return {@code false} if the number belongs to another location, or the location has another
     *     number
     */
    public boolean assign(Integer number, Location location) {
        Key key = new Key(location.instance, location.param);
        Integer otherNumber = numbers.putIfAbsent(key, number);
        Key otherLocation = locations.putIfAbsent(number, key);
        return (otherNumber == null || otherNumber.equals(number))
                && (otherLocation == null || otherLocation.equals(key));
    }
}
