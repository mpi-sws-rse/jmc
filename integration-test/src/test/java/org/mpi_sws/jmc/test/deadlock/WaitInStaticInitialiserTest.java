package org.mpi_sws.jmc.test.deadlock;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * While a class is initialised JMC runs no other thread; Java does. In a class of its own: once an
 * initialiser has failed, no later check in the same JVM is supported, unless the agent manages
 * static initialisation.
 */
@Timeout(300)
public class WaitInStaticInitialiserTest {

    /**
     * The refusal ends the initialiser by a throwable of JMC. The JVM does not run it again and
     * what it has done cannot be repeated, so the later checks are refused too, whatever they use.
     * With managed static initialisation every execution starts anew, and they pass.
     */
    @Test
    void aStaticInitialiserThatWaitsIsNoDeadlock() throws Exception {
        DeadlockEndsExecutionTest.refused(
                "random",
                "a static initialiser that waits for another thread",
                () -> {
                    if (WaitsWhileInitialised.value == 1) {
                        throw new AssertionError("goes on");
                    }
                });
        boolean managed = "on".equals(System.getProperty("jmc.managedStatics"));
        for (int iterations : new int[] {1, 3}) {
            if (managed) {
                assertPasses(iterations);
                continue;
            }
            DeadlockEndsExecutionTest.refused(
                    "random",
                    "the static initializer of class "
                            + "org.mpi_sws.jmc.test.deadlock.WaitsWhileInitialised"
                            + " has ended with an exception; JMC cannot repeat what it did"
                            + " before, so no further execution in this JVM is checked",
                    () -> {});
        }
    }

    private static void assertPasses(int iterations) throws Exception {
        JmcCheckerConfiguration configuration =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .numIterations(iterations)
                        .build();
        JmcModelCheckerReport later =
                new JmcModelChecker(configuration)
                        .check(new JmcFunctionalTestTarget("later", () -> {}));
        assertEquals(iterations, later.getTotalIterations());
    }
}
