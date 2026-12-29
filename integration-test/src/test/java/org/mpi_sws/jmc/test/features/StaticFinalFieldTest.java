package org.mpi_sws.jmc.test.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * A static field of an interface with a value that is computed: 2 plus the boxed 1 of another
 * field, which is 3. The program finds that value. The check is refused all the same, because
 * such a field is not set again between executions, and its declaration does not say that the
 * object in it cannot change.
 */
public class StaticFinalFieldTest {

    private static void refusedAfterTheRightValue(String strategy) {
        JmcCheckerConfiguration.Builder configuration =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(10)
                        .strategyType(strategy)
                        .seed(1L)
                        .reportPath("build/test-results/jmc-report");
        int[] right = new int[1];
        JmcCheckerException refusal =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(configuration.build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "interface-field",
                                                        () -> {
                                                            ConcreteFields f =
                                                                    new ConcreteFields();
                                                            assertEquals(3, f.getInitCounter());
                                                            right[0]++;
                                                        })));
        String message = refusal.getMessage();
        assertTrue(message.startsWith("not supported: "), message);
        assertTrue(
                message.contains(
                        "org.mpi_sws.jmc.test.features.InterfaceFields is an interface with a"
                                + " field that is not a constant"),
                message);
        assertEquals(1, right[0], "executions that found the value");
    }

    @Test
    public void testStaticFinalInterfaceField() {
        refusedAfterTheRightValue("random");
    }

    @Test
    public void testStaticFinalInterfaceFieldPct() {
        refusedAfterTheRightValue("pct");
    }
}
