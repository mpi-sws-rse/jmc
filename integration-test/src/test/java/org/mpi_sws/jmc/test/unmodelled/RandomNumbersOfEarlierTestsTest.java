package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;

/**
 * Random numbers in a static initializer that an earlier test or check in the JVM has run: a check of a program that
 * does not use them is not refused, and its result states the assumption.
 */
class RandomNumbersOfEarlierTestsTest {

    private static final String SOURCE = "org.mpi_sws.jmc.test.unmodelled.RandomNumberPrograms$Source";

    private static final String GIVER = "org.mpi_sws.jmc.test.unmodelled.RandomNumberPrograms$Giver";

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(20)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/random-numbers")
                                .build())
                .check(new JmcFunctionalTestTarget("numbers", program::run));
    }

    /** The initializers of these classes would run again in each later check of the JVM, whose result would say so. */
    @AfterAll
    static void forgetTheClasses() throws ClassNotFoundException {
        for (String name :
                List.of(
                        "Source",
                        "Reader",
                        "Giver",
                        "Registry",
                        "UsedInACheck",
                        "FirstByTrust",
                        "FirstByMust",
                        "FirstByState")) {
            JmcRuntimeUtils.forgetStaticInitializedClassForTest(
                    Class.forName(
                            RandomNumberPrograms.class.getName() + "$" + name,
                            false,
                            RandomNumberPrograms.class.getClassLoader()));
        }
    }

    // No constant: a static initializer of this class would be refused with managed statics.
    private static List<String> repeating() {
        return List.of("trust", "must", "mp-state");
    }

    private static boolean managedStatics() {
        return "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY));
    }

    private static void assertRefused(String strategy, String program, String ofClass) {
        String message =
                assertThrows(
                                JmcCheckerException.class,
                                () -> check(strategy, () -> RandomNumberPrograms.run(program)),
                                strategy + ", " + program)
                        .getMessage();
        if (managedStatics() && !strategy.equals("trust")) {
            // Refused earlier: the strategy does not know the first use of a class in an execution.
            assertTrue(message.contains("is initialized at its first use, not supported by this strategy"), message);
            return;
        }
        assertTrue(message.contains("not supported: new java.util.Random(): its random numbers differ"), message);
        assertTrue(message.contains(ofClass), strategy + ", " + program + ": " + message);
    }

    @Test
    void aClassThatOnlyAnEarlierTestHasUsed() throws JmcCheckerException {
        assumeFalse(
                managedStatics(),
                "a class that a test has used outside a check is refused by another rule");
        // The JVM initializes three classes here, outside a check; each check runs the initializers again.
        for (String program : List.of("reader", "giver")) {
            RandomNumberPrograms.run(program);
        }
        for (String strategy : repeating()) {
            assertDoesNotThrow(() -> check(strategy, () -> RandomNumberPrograms.run("seeds")), strategy);
            String assumption = check(strategy, () -> RandomNumberPrograms.run("seeds")).getAssumption();
            assertTrue(assumption.contains("the static initializer of class " + SOURCE + " makes"), assumption);
            // The program reads the field in a class that the agent leaves out: the assumption is wrong, and stated.
            assertTrue(
                    check(strategy, () -> RandomNumberPrograms.run("source by an enum"))
                            .getAssumption()
                            .contains("the static initializer of class " + SOURCE + " makes"));
            assertRefused(strategy, "source", "the static initializer of class " + SOURCE);
            assertRefused(strategy, "source by reflection", "the static initializer of class " + SOURCE);
            assertRefused(strategy, "reader", "the static initializer of class " + SOURCE);
            assertRefused(strategy, "registry", "the static initializer of class " + GIVER);
            assertRefused(strategy, "last of the registry", "the static initializer of class " + GIVER);
            assertDoesNotThrow(() -> check("random", () -> RandomNumberPrograms.run("source")));
            assertDoesNotThrow(() -> check(strategy, () -> RandomNumberPrograms.run("seeds")), strategy);
        }
    }

    @Test
    void aClassThatOnlyAnEarlierCheckHasUsed() {
        assertDoesNotThrow(() -> check("random", () -> RandomNumberPrograms.run("used in a check")));
        for (String strategy : repeating()) {
            assertDoesNotThrow(() -> check(strategy, () -> RandomNumberPrograms.run("seeds")), strategy);
            assertRefused(strategy, "used in a check", "");
            assertDoesNotThrow(() -> check(strategy, () -> RandomNumberPrograms.run("seeds")), strategy);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "must", "mp-state"})
    void aClassThatTheRefusedCheckWasTheFirstToUse(String strategy) {
        assertRefused(strategy, "first use by " + strategy, "");
        assertDoesNotThrow(() -> check(strategy, () -> RandomNumberPrograms.run("seeds")));
    }
}
