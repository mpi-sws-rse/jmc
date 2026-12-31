package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.test.unmodelled.RandomNumberPrograms;

/**
 * Random numbers of Java under the strategies jmt. They run the beginning of an earlier run again
 * and need the program to do the same there, so a program whose random numbers differ in each run
 * is refused by name; one with a fixed seed is not.
 */
public class JmtRandomNumbersTest {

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

    @Test
    public void aRandomWithoutASeedIsRefused() {
        refused("Random", "new java.util.Random()");
    }

    @Test
    public void mathRandomIsRefused() {
        refused("Math.random", "java.lang.Math.random()");
    }

    @Test
    public void aShuffleWithoutASeedIsRefused() {
        refused("shuffle", "java.util.Collections.shuffle(List)");
    }

    /** The refusal is not lost when the program catches it. */
    @Test
    public void aCaughtRefusalStillEndsTheCheck() {
        refused("caught", "new java.util.Random()");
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

    @Test
    public void aFixedSeedIsAllowed() throws Exception {
        for (String strategy : STRATEGIES) {
            JmcModelCheckerReport report = check(strategy, "seeds");
            assertEquals(List.of(), report.getLimits(), strategy);
            assertEquals(1, report.getTotalIterations(), strategy);
        }
    }

    @Test
    public void aRandomIdIsAllowedAndTheReportNamesTheAssumption() throws Exception {
        for (String strategy : STRATEGIES) {
            JmcModelCheckerReport report = check(strategy, "randomUUID");
            assertEquals(
                    List.of(
                            "The program uses UUID.randomUUID(); the result assumes that the"
                                    + " values of random UUIDs do not matter."),
                    report.getLimits(),
                    strategy);
            assertEquals(
                    "the values of random UUIDs do not matter", report.getAssumption(), strategy);
        }
    }
}
