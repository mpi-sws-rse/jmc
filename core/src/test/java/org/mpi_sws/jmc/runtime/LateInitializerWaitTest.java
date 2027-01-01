package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A task uses a class whose initializer still runs on a thread of an execution that is over. The test makes that thread
 * itself and calls what the agent would call: with the strategies of today, clean-up code does not run beside the
 * tasks.
 */
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LateInitializerWaitTest {

    /** Its initializer does not end during the check. */
    static final class NeverEnds {}

    /** Its initializer ends while the task waits. */
    static final class Ends {
        static final AtomicInteger RUNS = new AtomicInteger();
        static final AtomicBoolean LATE_RUN_HAS_ENDED = new AtomicBoolean();

        /** What the agent makes of a static initializer, to run it again. */
        public static void $staticInitExplicit() {
            assertTrue(LATE_RUN_HAS_ENDED.get(), "the class is initialized again while its initializer still runs");
            RUNS.incrementAndGet();
        }
    }

    private final long before = StaticInitOrder.setLongestLateRunMillisForTest(500);

    @AfterEach
    void setBack() {
        StaticInitOrder.setLongestLateRunMillisForTest(before);
    }

    /** Runs the initializer of a class on a thread of an earlier execution, until {@code mayEnd}. */
    private static Thread beginLate(Class<?> type, CountDownLatch mayEnd, Runnable atTheEnd) {
        long earlier = Generation.current() - 1;
        CountDownLatch begun = new CountDownLatch(1);
        Thread late = new Thread(() -> {
            long carried = Generation.carry(earlier);
            try {
                StaticInitOrder.begin(type);
                begun.countDown();
                mayEnd.await();
                StaticInitOrder.end(type);
                atTheEnd.run();
                StaticInitOrder.waitsForItsFirstUse(type);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            } finally {
                Generation.restore(carried);
            }
        });
        late.start();
        try {
            begun.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return late;
    }

    private static void check(Runnable program) throws JmcCheckerException {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("random").numIterations(1).seed(1L)
                .reportPath("build/test-results/late-initializer-wait").build())
                .check(new JmcFunctionalTestTarget("late-initializer-wait", program::run));
    }

    @Test
    void aUseOfAnInitializerThatDoesNotEndIsRefused() throws Exception {
        CountDownLatch mayEnd = new CountDownLatch(1);
        Thread[] late = new Thread[1];
        AtomicBoolean used = new AtomicBoolean();
        try {
            JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(() -> {
                late[0] = beginLate(NeverEnds.class, mayEnd, () -> {});
                StaticInitOrder.firstUse(NeverEnds.class);
                used.set(true);
            }));
            assertTrue(e.getMessage().contains("NeverEnds does not end"), e.getMessage());
            assertFalse(used.get(), "the task has used the class");
        } finally {
            mayEnd.countDown();
            late[0].join();
        }
    }

    @Test
    void aUseWaitsForTheEndAndInitializesTheClassAgain() throws Exception {
        StaticInitOrder.setLongestLateRunMillisForTest(30_000);
        CountDownLatch mayEnd = new CountDownLatch(1);
        check(() -> {
            beginLate(Ends.class, mayEnd, () -> Ends.LATE_RUN_HAS_ENDED.set(true));
            new Thread(() -> {
                try {
                    Thread.sleep(300); // the task waits meanwhile
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                } finally {
                    mayEnd.countDown();
                }
            }).start();
            StaticInitOrder.firstUse(Ends.class);
            assertEquals(1, Ends.RUNS.get());
        });
        assertEquals(1, Ends.RUNS.get());
    }
}
