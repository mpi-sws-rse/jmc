package org.mpi_sws.jmc.test.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A test class with state of its own: fields with an initial value, a lock field, an atomic field and
 * a synchronized method. Its constructor is part of the program under test, so it runs inside an
 * iteration, and every iteration gets a new object.
 */
public class TestClassStateTest {

    private int seven = 7;
    private int noInitialValue;
    private String text;
    private final ReentrantLock lock = new ReentrantLock();
    private final AtomicInteger atomic = new AtomicInteger(3);
    private int x;

    private static void inParallel(Runnable first, Runnable second) throws InterruptedException {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        a.join();
        b.join();
    }

    /** Fails from the second iteration on if the object, or a value in it, is kept. */
    private void startsFromTheInitialValues() throws InterruptedException {
        assertEquals(7, seven);
        assertEquals(0, noInitialValue);
        assertNull(text);
        assertEquals(3, atomic.get());
        seven = 8;
        noInitialValue = 1;
        text = "written";
        atomic.incrementAndGet();
        inParallel(() -> x = 1, () -> x = 2);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 10, seed = 1)
    public void everyIterationStartsFromTheInitialValuesRandom() throws InterruptedException {
        startsFromTheInitialValues();
    }

    /** Two writes of one field in two orders. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "trust", numIterations = 10, seed = 1)
    @JmcExpectExecutions(2)
    public void everyIterationStartsFromTheInitialValuesTrust() throws InterruptedException {
        startsFromTheInitialValues();
    }

    private void lockedIncrement() {
        lock.lock();
        try {
            x++;
        } finally {
            lock.unlock();
        }
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 50, seed = 1)
    public void aLockFieldExcludesRandom() throws InterruptedException {
        inParallel(this::lockedIncrement, this::lockedIncrement);
        assertEquals(2, x);
    }

    /** Two critical sections in two orders. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "trust", numIterations = 100, seed = 1)
    @JmcExpectExecutions(2)
    public void aLockFieldExcludesTrust() throws InterruptedException {
        inParallel(this::lockedIncrement, this::lockedIncrement);
        assertEquals(2, x);
    }

    private synchronized void synchronizedIncrement() {
        x++;
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 50, seed = 1)
    public void aSynchronizedMethodExcludesRandom() throws InterruptedException {
        inParallel(this::synchronizedIncrement, this::synchronizedIncrement);
        assertEquals(2, x);
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "trust", numIterations = 100, seed = 1)
    @JmcExpectExecutions(2)
    public void aSynchronizedMethodExcludesTrust() throws InterruptedException {
        inParallel(this::synchronizedIncrement, this::synchronizedIncrement);
        assertEquals(2, x);
    }

    private void unprotected() throws InterruptedException {
        inParallel(() -> x++, () -> x++);
        assertEquals(2, x);
    }

    /** The control: without a lock one increment can be lost. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 200, seed = 1)
    @JmcExpectAssertionFailure
    public void aFieldWithoutALockLosesAnIncrementRandom() throws InterruptedException {
        unprotected();
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "trust", numIterations = 100, seed = 1)
    @JmcExpectAssertionFailure
    public void aFieldWithoutALockLosesAnIncrementTrust() throws InterruptedException {
        unprotected();
    }
}
