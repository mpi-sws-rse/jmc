package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Conditions of a ReentrantLock under jmt, executions in which a thread waits without end included.
 * The orders of the blocks of the lock have to be those counted by hand; see {@link
 * JmtConditionProgram} for their names. An order can belong to several executions: these also differ
 * in the order in which the threads lock the monitors of the condition.
 */
@JmcIgnoreInstrumentation
public class JmtConditionTest {

    private static void check(int waiters, boolean all, String... expected) throws Exception {
        List<StringBuffer> logs = new ArrayList<>();
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("jmt-blocked")
                                .numIterations(10000)
                                .reportPath("build/test-results/jmt-condition")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "condition", () -> JmtConditionProgram.run(waiters, all, logs)));
        Set<String> orders = new TreeSet<>();
        for (StringBuffer log : logs) {
            orders.add(log.toString().trim());
        }
        assertEquals(new TreeSet<>(List.of(expected)), orders);
    }

    /** The signal comes after the wait, or it is lost. */
    @Test
    public void oneWaiter() throws Exception {
        check(1, false, "s w1", "w1 s r1");
    }

    /** One signal wakes the thread that waits; of two it wakes the one that came first. */
    @Test
    public void twoWaitersOneSignal() throws Exception {
        check(
                2,
                false,
                "s w1 w2",
                "s w2 w1",
                "w1 s r1 w2",
                "w1 s w2 r1",
                "w2 s r2 w1",
                "w2 s w1 r2",
                "w1 w2 s r1",
                "w2 w1 s r2");
    }

    /** The woken threads take the lock again in any order. */
    @Test
    public void twoWaitersSignalAll() throws Exception {
        check(
                2,
                true,
                "s w1 w2",
                "s w2 w1",
                "w1 s r1 w2",
                "w1 s w2 r1",
                "w2 s r2 w1",
                "w2 s w1 r2",
                "w1 w2 s r1 r2",
                "w1 w2 s r2 r1",
                "w2 w1 s r1 r2",
                "w2 w1 s r2 r1");
    }
}
