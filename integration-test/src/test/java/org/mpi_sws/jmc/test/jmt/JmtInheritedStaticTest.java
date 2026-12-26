package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Tests of the strategy {@code jmt} on a static field that is accessed through a subclass of the
 * class that declares it: {@code Derived.x} and {@code Base.x} are one field.
 *
 * <p>Run with the task {@code testReadValues}.
 */
public class JmtInheritedStaticTest {

    /** Declares the field. */
    static class Base {
        static int x;
    }

    /** Inherits the field. */
    static class Derived extends Base {}

    /**
     * One thread writes the field through the subclass, the other reads it through the class
     * that declares it: the read reads 0 or the write.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void writeThroughTheSubclassIsReadThroughTheDeclaringClass() {
        Base.x = 0;
        int[] out = new int[1];
        Thread a = new Thread(() -> Derived.x = 1);
        Thread b = new Thread(() -> out[0] = Base.x);
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
        assertTrue(out[0] == 0 || out[0] == 1, "r = " + out[0]);
    }
}
