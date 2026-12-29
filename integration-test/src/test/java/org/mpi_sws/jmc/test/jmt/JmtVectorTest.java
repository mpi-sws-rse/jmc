package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.util.Enumeration;
import java.util.Iterator;
import java.util.List;
import java.util.Vector;

/**
 * Tests of the strategy {@code jmt} on a shared {@link Vector}. As in the JDK, its fields are not
 * volatile and its calls hold its monitor. The expected numbers of executions are counted by hand.
 */
public class JmtVectorTest {

    /** Has an enumeration and an iterator that one thread hands to another in a data race. */
    private static final class Holder {
        private Enumeration<Integer> elements;
        private Iterator<Integer> iterator;
    }

    /** No stream can see the vector while it is sorted, so there is no limit to report. */
    @Test
    public void sortHasNoLimit() throws Exception {
        List<String> limits =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType("jmt")
                                        .numIterations(10)
                                        .reportPath("build/test-results/jmt-vector")
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "sort", () -> new Vector<>(List.of(2, 1)).sort(null)))
                        .getLimits();
        assertEquals(List.of(), limits);
    }

    /** The 2 orders of the critical sections. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void twoAdds() {
        Vector<Integer> vector = new Vector<>();
        JmtLitmus.run(() -> vector.add(1), () -> vector.add(2));
        assertEquals(2, vector.size());
    }

    /** The read without the monitor is in a data race with the write, and sees 0 or 1. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void addAndHasMoreElements() {
        Vector<Integer> vector = new Vector<>();
        JmtLitmus.run(() -> vector.add(1), () -> vector.elements().hasMoreElements());
    }

    /**
     * A thread that gets the enumeration in a data race need not see the position that the constructor
     * has written. It then reads 0, so there is an element in any case.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    public void enumerationHandedOverInADataRace() {
        Vector<Integer> vector = new Vector<>();
        vector.add(1);
        Holder holder = new Holder();
        boolean[] out = {true};
        JmtLitmus.run(
                () -> holder.elements = vector.elements(),
                () -> {
                    Enumeration<Integer> elements = holder.elements;
                    if (elements != null) {
                        out[0] = elements.hasMoreElements();
                    }
                });
        assertTrue(out[0]);
    }

    /** As before, with an iterator. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    public void iteratorHandedOverInADataRace() {
        Vector<Integer> vector = new Vector<>();
        vector.add(1);
        Holder holder = new Holder();
        boolean[] out = {true};
        JmtLitmus.run(
                () -> holder.iterator = vector.iterator(),
                () -> {
                    Iterator<Integer> iterator = holder.iterator;
                    if (iterator != null) {
                        out[0] = iterator.hasNext();
                    }
                });
        assertTrue(out[0]);
    }
}
