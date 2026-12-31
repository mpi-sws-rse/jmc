package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.StaticInitOrder;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Clean-up code of a stopped task is the first to use a class, and the static initializer waits there for ever. The JVM
 * would let every later use wait for ever too; the check has to end with a refusal.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LateInitializerNeverEndsTest {

    /** Blocks the threads really; not seen by JMC. */
    @JmcIgnoreInstrumentation
    static final class Gate {
        private static boolean open;
        private static boolean reached;

        static synchronized void pass() {
            reached = true;
            Gate.class.notifyAll();
            while (!open) {
                try {
                    Gate.class.wait();
                } catch (InterruptedException e) {
                    // goes on
                }
            }
        }

        static synchronized boolean isReached() {
            return reached;
        }

        /** Waits a moment: the clean-up code runs beside the tasks of the execution. */
        static synchronized boolean comesSoon() {
            long end = System.nanoTime() + 1_000_000_000L;
            while (!reached && System.nanoTime() < end) {
                try {
                    Gate.class.wait(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return reached;
                }
            }
            return reached;
        }

        static synchronized void open() {
            open = true;
            Gate.class.notifyAll();
        }
    }

    static class InTheSame {
        static int n = 0;

        static {
            Gate.pass();
        }
    }

    private long before;

    /** Less than the time for which the check waits for a thread that still runs. */
    @BeforeEach
    void shortWait() {
        before = StaticInitOrder.setLongestLateRunMillisForTest(1000);
    }

    /** The threads that wait there must not disturb the next test in this JVM. */
    @AfterEach
    void open() {
        StaticInitOrder.setLongestLateRunMillisForTest(before);
        Gate.open();
    }

    /**
     * The task that waits in the initializer is stopped, so the other task uses the class in the same execution or in a
     * later one.
     */
    @Test
    void aUseIsRefused() {
        assumeFalse("on".equals(System.getProperty("jmc.managedStatics")));
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("pestor").numIterations(20)
                        .seed(1L).reportPath("build/test-results/late-initializer").build())
                        .check(new JmcFunctionalTestTarget("never", () -> {
                            // each step lets the other thread run: with this seed it is stopped before main goes on
                            AtomicInteger steps = new AtomicInteger();
                            new Thread(() -> {
                                try {
                                    JmcAssume.assume(false);
                                } finally {
                                    InTheSame.n++;
                                }
                            }).start();
                            for (int i = 0; i < 20; i++) {
                                steps.incrementAndGet();
                            }
                            if (Gate.comesSoon()) {
                                InTheSame.n++;
                            }
                        })));
        assertTrue(Gate.isReached(), "the initializer has not begun");
        assertTrue(e.getMessage().contains("InTheSame does not end"), e.getMessage());
    }
}
