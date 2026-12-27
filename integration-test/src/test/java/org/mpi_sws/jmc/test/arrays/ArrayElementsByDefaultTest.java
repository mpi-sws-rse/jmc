package org.mpi_sws.jmc.test.arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

import java.util.HashSet;
import java.util.Set;

/** Trust explores the orders of accesses to array elements, or says that it has not. */
@JmcIgnoreInstrumentation
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ArrayElementsByDefaultTest {

    private static final String SWITCH = "jmc.agent.arrayElements";

    private static JmcModelCheckerReport check(
            String strategy, String policy, JmcFunctionalTestTarget.Target program)
            throws Exception {
        assertNotEquals("true", System.getProperty("jmc.agent.readValues"));
        JmcCheckerConfiguration.Builder builder =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(strategy.equals("trust") ? 0 : 50)
                        .seed(1L)
                        .reportPath("build/test-results/array-elements");
        if (policy != null) {
            builder.schedulingPolicy(SchedulingPolicy.valueOf(policy));
        }
        return new JmcModelChecker(builder.build())
                .check(new JmcFunctionalTestTarget("array", program));
    }

    @ParameterizedTest
    @CsvSource({
        "int, FIFO", "int, LIFO", "int, RANDOM", "boolean, FIFO", "boolean, LIFO", "byte, FIFO",
        "byte, LIFO", "double, FIFO", "double, LIFO", "String, FIFO", "String, LIFO", "String, RANDOM"
    })
    void trustReadsBothValues(String type, String policy) throws Exception {
        Set<Object> seen = new HashSet<>();
        JmcModelCheckerReport report =
                check("trust", policy, () -> ArrayPrograms.readWhileWritten(type, seen::add));
        assertEquals(2, seen.size(), seen.toString());
        assertEquals(2, report.getTotalIterations() - report.getBlockedIterations());
        assertNull(report.getIncomplete());
    }

    @Test
    void twoElementsAreTwoLocations() throws Exception {
        assertEquals(1, check("trust", "FIFO", ArrayPrograms::twoElements).getTotalIterations());
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "random", "pct"})
    void theInstructionsBehaveAsInJava(String strategy) throws Exception {
        assertNull(check(strategy, null, ArrayPrograms::asInJava).getIncomplete());
    }

    /** Switched off: the check says so if the program uses an array, and only then. */
    @Test
    void switchedOff() throws Exception {
        String before = System.getProperty(SWITCH);
        System.setProperty(SWITCH, "false");
        try {
            JmcFunctionalTestTarget.Target array =
                    () -> ArrayPrograms.readWhileWritten("int", value -> {});
            assertEquals(
                    "array elements not tracked", check("trust", "FIFO", array).getIncomplete());
            assertNull(check("trust", "FIFO", ArrayPrograms::aField).getIncomplete());
            assertNull(check("random", null, array).getIncomplete());
        } finally {
            if (before == null) {
                System.clearProperty(SWITCH);
            } else {
                System.setProperty(SWITCH, before);
            }
        }
        assertNull(check("trust", "FIFO", ArrayPrograms::aField).getIncomplete());
    }
}
