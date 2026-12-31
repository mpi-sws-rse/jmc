package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.test.unmodelled.RandomNumberPrograms;

/**
 * As RandomNumbersOfEarlierTestsTest, under the strategies jmt. In a class of its own, because every later check in the
 * JVM states an assumption.
 */
public class JmtRandomNumbersOfEarlierTestsTest {

    private static final String[] STRATEGIES = {"jmt", "jmt-blocked", "jmt-well-behaved"};

    private static JmcModelCheckerReport check(String strategy, String program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(20)
                        .strategyType(strategy)
                        .seed(1L)
                        .reportPath("build/test-results/jmt-random-numbers")
                        .build();
        return new JmcModelChecker(config)
                .check(
                        new JmcFunctionalTestTarget(
                                "numbers", () -> RandomNumberPrograms.run(program)));
    }

    private static void refused(String program, String name) {
        for (String strategy : STRATEGIES) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class, () -> check(strategy, program), strategy);
            assertTrue(
                    String.valueOf(e.getMessage())
                            .contains("not supported: " + name + ": its random numbers differ"),
                    strategy + ": " + e.getMessage());
        }
    }

    /** The initializer of the class runs again in every later check; only a check that uses the class is refused. */
    @Test
    public void aClassThatOnlyAnEarlierTestHasUsed() throws Exception {
        RandomNumberPrograms.run("reader");
        for (String strategy : STRATEGIES) {
            assertEquals(1, check(strategy, "seeds").getTotalIterations(), strategy);
        }
        refused("source", "new java.util.Random()");
        refused("reader", "new java.util.Random()");
        for (String strategy : STRATEGIES) {
            assertEquals(1, check(strategy, "seeds").getTotalIterations(), strategy);
        }
    }
}
