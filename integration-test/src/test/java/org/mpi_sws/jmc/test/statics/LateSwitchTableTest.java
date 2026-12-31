package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.util.concurrent.TimeUnit;

/**
 * Clean-up code of a stopped task is the first to reach a switch on an enum. The compiler makes a class with a table for
 * it, whose initializer is not run again: a later use must not wait for it, and must not be refused. The class is the
 * same for both rows, so each has to pass alone and after the other.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LateSwitchTableTest {

    enum Op { ADD, SUBTRACT }

    static int code(Op op) {
        switch (op) {
            case ADD:
                return 1;
            case SUBTRACT:
                return 2;
            default:
                return 3;
        }
    }

    /** Its initializer, which runs again at the first use, has such a switch. */
    static class Holder {
        static int code = code(Op.SUBTRACT);
    }

    private static void expect(int expected, int actual) {
        if (expected != actual) {
            throw new AssertionError(expected + " expected, but it is " + actual);
        }
    }

    private static void passes(Runnable program) throws Exception {
        assertNull(new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random").numIterations(5)
                .seed(1L).reportPath("build/test-results/late-switch-table").build())
                .check(new JmcFunctionalTestTarget("late-switch-table", program::run)).getErrorMessage());
    }

    /** Main waits for ever and then runs the code. */
    private static void waitForEver(Runnable cleanUp) {
        Object monitor = new Object();
        synchronized (monitor) {
            try {
                monitor.wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                cleanUp.run();
            }
        }
    }

    @Test
    void aSwitchFirstReachedByCleanUpCode() throws Exception {
        passes(() -> waitForEver(() -> code(Op.ADD)));
        passes(() -> expect(1, code(Op.ADD)));
    }

    @Test
    void aSwitchInAnInitializerFirstRunByCleanUpCode() throws Exception {
        passes(() -> waitForEver(() -> Holder.code++));
        passes(() -> expect(2, Holder.code));
    }
}
