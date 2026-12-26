package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;

/**
 * Tests of the strategy {@code jmt-blocked} on code that a thread passes through only because
 * the strategy has ended the run. In each program the main thread waits without end inside a
 * synchronized block, and the block is inside {@code try}/{@code finally}. The main thread never
 * leaves the wait, so the code inside {@code finally} is not code of any execution: its events
 * and its assertion failures are not reported. The only execution is the one that ends at the
 * wait.
 *
 * <p>When the strategy ends the run, the stopped thread does enter the {@code finally} block.
 * It is stopped again at the first event there, so only {@link
 * #finallyWithoutEventIsNotReported()} reaches the assertion failure at the end of its block; in
 * the other tests the event itself must not be taken as an event of the execution.
 *
 * <p>The tests need an agent in which a throwing exit of a synchronized block does not re-enter
 * the block's own release handler; without it they do not end. They do not tell apart which of
 * the ignored events matters: without the handling of the end of a run all four fail at the
 * exit of the block, which reports the release of a monitor the waiting thread no longer holds.
 * Moving the {@code finally} block inside the synchronized block does not change that (tried:
 * the tests then still fail at the exit of the block and nowhere before).
 *
 * <p>Run with the task {@code testReadValues}; the strategy needs the agent option {@code
 * readValues}.
 */
public class JmtFinallyTest {

    /** A plain location. */
    static class Plain {
        int x;
    }

    private static void waitWithoutEnd(Object m) {
        synchronized (m) {
            try {
                m.wait();
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }
    }

    /** The {@code finally} block has no event. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void finallyWithoutEventIsNotReported() {
        Object m = new Object();
        try {
            waitWithoutEnd(m);
        } finally {
            throw new AssertionError("reported from finally");
        }
    }

    /** The {@code finally} block has no event and throws an exception, not an assertion failure. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void exceptionFromFinallyIsNotReported() {
        Object m = new Object();
        try {
            waitWithoutEnd(m);
        } finally {
            throw new IllegalStateException("thrown from finally");
        }
    }

    /** As before; the exception and its cause are each the cause of the other. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void exceptionWithCyclicCauseFromFinallyIsNotReported() {
        Object m = new Object();
        try {
            waitWithoutEnd(m);
        } finally {
            IllegalStateException first = new IllegalStateException("first");
            IllegalStateException second = new IllegalStateException("second", first);
            first.initCause(second);
            throw first;
        }
    }

    /** The {@code finally} block reads a field. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void finallyThatReadsIsNotReported() {
        Plain p = new Plain();
        Object m = new Object();
        p.x = 1;
        try {
            waitWithoutEnd(m);
        } finally {
            if (p.x == 1) {
                throw new AssertionError("finally read 1");
            }
            throw new AssertionError("finally read another value");
        }
    }

    /** The {@code finally} block writes a field. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void finallyThatWritesIsNotReported() {
        Plain p = new Plain();
        Object m = new Object();
        try {
            waitWithoutEnd(m);
        } finally {
            p.x = 1;
            throw new AssertionError("reported from finally after the write");
        }
    }

    /** The {@code finally} block takes the lock of another monitor. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "jmt-blocked", numIterations = 10000)
    @JmcExpectExecutions(1)
    public void finallyThatLocksIsNotReported() {
        Plain p = new Plain();
        Object m = new Object();
        Object other = new Object();
        try {
            waitWithoutEnd(m);
        } finally {
            synchronized (other) {
                p.x = 1;
            }
            throw new AssertionError("reported from finally after the block");
        }
    }
}
