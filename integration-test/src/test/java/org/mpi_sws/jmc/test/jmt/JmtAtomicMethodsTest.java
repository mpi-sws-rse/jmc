package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The same methods under the strategy {@code jmt}. The expected numbers of executions are counted
 * by hand; the total order of the reads and updates of an atomic object is part of an execution.
 */
public class JmtAtomicMethodsTest {

    /**
     * Two updates by a function: 2 choices of the first update. The other thread's first read has 2
     * places before that update, after which it fails and tries again, and 1 place after it.
     */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(6)
    public void getAndUpdate() {
        AtomicInteger x = new AtomicInteger(0);
        JmtLitmus.run(() -> x.getAndUpdate(v -> v + 1), () -> x.getAndUpdate(v -> v + 1));
        assertEquals(2, x.get());
    }

    /** One of the two succeeds: 2 orders of two updates. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void compareAndExchange() {
        AtomicInteger x = new AtomicInteger(0);
        int[] r = new int[2];
        JmtLitmus.run(
                () -> r[0] = x.compareAndExchange(0, 1), () -> r[1] = x.compareAndExchange(0, 2));
        assertTrue(
                r[0] == 0 && r[1] == 1 && x.get() == 1 || r[0] == 2 && r[1] == 0 && x.get() == 2);
    }

    /** One of the two sees false: 2 orders of two updates. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt", numIterations = 10000)
    @JmcExpectExecutions(2)
    public void booleanGetAndSet() {
        AtomicBoolean x = new AtomicBoolean(false);
        boolean[] r = new boolean[2];
        JmtLitmus.run(() -> r[0] = x.getAndSet(true), () -> r[1] = x.getAndSet(true));
        assertTrue(r[0] != r[1] && x.get());
    }
}
