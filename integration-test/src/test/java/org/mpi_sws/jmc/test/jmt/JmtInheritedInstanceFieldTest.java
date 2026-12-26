package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Tests of the strategy {@code jmt} on instance fields of a class and its subclass: a field of
 * the subclass that hides a field of the same name is another field, and an inherited field is
 * one field whichever class an access names.
 *
 * <p>Run with the task {@code testReadValues}.
 */
public class JmtInheritedInstanceFieldTest {

    /** Declares {@code f} and {@code g}. */
    static class Base {
        int f;
        int g;
    }

    /** Hides {@code f} and inherits {@code g}. */
    static class Derived extends Base {
        int f;
    }

    private static void runBoth(Runnable first, Runnable second) {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new AssertionError(e);
        }
    }

    /**
     * One thread writes the field {@code f} of the superclass, the other reads the field {@code
     * f} of the subclass of the same object: the read reads 0, in the one execution.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void hiddenFieldIsAnotherField() {
        Derived d = new Derived();
        int[] out = new int[1];
        runBoth(() -> ((Base) d).f = 1, () -> out[0] = d.f);
        assertTrue(out[0] == 0, "r = " + out[0]);
    }

    /**
     * One thread writes the inherited field {@code g} through the subclass, the other reads it
     * through the superclass: the read reads 0 or the write.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void inheritedFieldIsOneField() {
        Derived d = new Derived();
        int[] out = new int[1];
        runBoth(() -> d.g = 1, () -> out[0] = ((Base) d).g);
        assertTrue(out[0] == 0 || out[0] == 1, "r = " + out[0]);
    }

    /**
     * Each thread reads the inherited field through one class and writes it through the
     * other: the field is one location with reads and writes through both classes. Each read
     * reads 0 or the write of the other thread.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(4)
    public void inheritedFieldReadThroughBothClasses() {
        Derived d = new Derived();
        int[] out = new int[2];
        runBoth(
                () -> {
                    out[0] = ((Base) d).g;
                    d.g = 1;
                },
                () -> {
                    out[1] = d.g;
                    ((Base) d).g = 2;
                });
        assertTrue(out[0] == 0 || out[0] == 2, "r = " + out[0]);
        assertTrue(out[1] == 0 || out[1] == 1, "s = " + out[1]);
    }
}
