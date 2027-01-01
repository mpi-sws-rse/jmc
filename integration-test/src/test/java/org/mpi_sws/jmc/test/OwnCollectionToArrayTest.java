package org.mpi_sws.jmc.test;

import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.util.AbstractCollection;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/** {@code Collection.toArray(T[])} of a collection of the program does what the program's method does. */
class OwnCollectionToArrayTest {

    /** Its elements are "a" and "b". */
    private abstract static class Own extends AbstractCollection<String> {
        @Override
        public Iterator<String> iterator() {
            return List.of("a", "b").iterator();
        }

        @Override
        public int size() {
            return 2;
        }
    }

    /** Does not use the array that it is given, against the contract. */
    private static final class ReturnsANewOne extends Own {
        @Override
        @SuppressWarnings("unchecked")
        public <T> T[] toArray(T[] array) {
            return (T[]) new String[] {"a", "b"};
        }
    }

    /** Looks at the length of the array. */
    private static final class LooksAtTheLength extends Own {
        @Override
        @SuppressWarnings("unchecked")
        public <T> T[] toArray(T[] array) {
            if (array.length < 2) {
                return (T[]) new String[] {"too", "short"};
            }
            array[0] = (T) "a";
            array[1] = (T) "b";
            return array;
        }
    }

    private static void require(boolean condition, String otherwise) {
        if (!condition) {
            throw new AssertionError(otherwise);
        }
    }

    private static void passes(String strategy, Runnable program) throws Exception {
        assertNull(new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(5)
                .seed(1L).reportPath("build/test-results/own-collection").build())
                .check(new JmcFunctionalTestTarget("own-collection", program::run)).getErrorMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void theArrayStaysAsItIsIfTheMethodDoesNotUseIt(String strategy) throws Exception {
        passes(strategy, () -> {
            Collection<String> own = new ReturnsANewOne();
            String[] given = {"x", "y", "z"};
            String[] result = own.toArray(given);
            require(result != given && result.length == 2 && "a".equals(result[0]), "the result is not the method's");
            require("x".equals(given[0]) && "y".equals(given[1]) && "z".equals(given[2]), "the array has changed");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void theMethodSeesTheLengthOfTheArray(String strategy) throws Exception {
        passes(strategy, () -> {
            Collection<String> own = new LooksAtTheLength();
            String[] given = {"x", "y", "z"};
            require(own.toArray(given) == given, "another array");
            require("a".equals(given[0]) && "b".equals(given[1]) && "z".equals(given[2]), "not what the method wrote");
        });
    }

    /** The JDK's wrapper hands the array on to the method of the program. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void aWrapperOfTheJdk(String strategy) throws Exception {
        passes(strategy, () -> {
            Collection<String> own = Collections.unmodifiableCollection(new LooksAtTheLength());
            String[] given = {"x", "y", "z"};
            require(own.toArray(given) == given, "another array");
            require("a".equals(given[0]) && "b".equals(given[1]) && "z".equals(given[2]), "not what the method wrote");
        });
    }

    /** The JDK's own collections, as before: the element after the last one is set to null. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aListOfTheJdk(String strategy) throws Exception {
        passes(strategy, () -> {
            Collection<String> list = List.of("a", "b");
            String[] given = {"w", "x", "y", "z"};
            require(list.toArray(given) == given, "another array");
            require("a".equals(given[0]) && "b".equals(given[1]) && given[2] == null && "z".equals(given[3]), "filled");
            require(list.toArray(new String[0]).length == 2, "a new array");
        });
    }
}
