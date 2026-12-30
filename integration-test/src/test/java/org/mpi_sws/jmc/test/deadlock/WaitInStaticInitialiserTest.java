package org.mpi_sws.jmc.test.deadlock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * While a class is initialised JMC runs no other thread; Java does. In a class of its own: once an
 * initialiser has failed, the class cannot be used again in the same JVM.
 */
@Timeout(300)
public class WaitInStaticInitialiserTest {

    /**
     * The checks after it do not run the initialiser of the class, which is unusable: a check that
     * uses it fails with the error of the JVM, unless the agent manages static initialisation.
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
        for (int iterations : new int[] {1, 3}) {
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
        if (!"on".equals(System.getProperty("jmc.managedStatics"))) {
            JmcCheckerConfiguration configuration =
                    new JmcCheckerConfiguration.Builder()
                            .strategyType("random")
                            .numIterations(1)
                            .build();
            assertThrows(
                    NoClassDefFoundError.class,
                    () ->
                            new JmcModelChecker(configuration)
                                    .check(
                                            new JmcFunctionalTestTarget(
                                                    "use",
                                                    () -> {
                                                        if (WaitsWhileInitialised.value == 1) {
                                                            throw new AssertionError("goes on");
                                                        }
                                                    })));
        }
    }
}
