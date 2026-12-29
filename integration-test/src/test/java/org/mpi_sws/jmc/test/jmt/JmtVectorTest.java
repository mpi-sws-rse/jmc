package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.Vector;

/**
 * Tests of the strategy {@code jmt} on a shared {@link Vector}. As in the JDK, its fields are not
 * volatile and its calls hold its monitor. The expected numbers of executions are counted by hand.
 */
public class JmtVectorTest {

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
}
