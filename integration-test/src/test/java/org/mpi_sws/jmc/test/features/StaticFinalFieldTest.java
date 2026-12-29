package org.mpi_sws.jmc.test.features;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

/**
 * A static field of an interface with a value that is computed: 2 plus the boxed 1 of another
 * field, which is 3. The check is refused, because such a field is not set again between
 * executions, and its declaration does not say that the object in it cannot change.
 *
 * <p>By default the refusal comes after the read: the first execution finds the value and is the
 * last one. If the agent manages static initialisation, the refusal comes before the read, at the
 * first use of the interface, so no execution finds the value.
 */
public class StaticFinalFieldTest {

    private static void refused(String strategy) {
        JmcCheckerConfiguration.Builder configuration =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(10)
                        .strategyType(strategy)
                        .seed(1L)
                        .reportPath("build/test-results/jmc-report");
        boolean managed =
                "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY));
        int[] started = new int[1];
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
                                                            started[0]++;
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
        assertEquals(1, started[0], "executions");
        assertEquals(managed ? 0 : 1, right[0], "executions that found the value");
    }

    @Test
    public void testStaticFinalInterfaceField() {
        refused("random");
    }

    @Test
    public void testStaticFinalInterfaceFieldPct() {
        refused("pct");
    }
}
