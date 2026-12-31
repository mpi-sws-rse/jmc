package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

/** A strategy that repeats executions refuses random numbers of Java that no seed determines, by name. */
class RandomNumbersTest {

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

    @ParameterizedTest
    @CsvSource(
            delimiter = '|',
            value = {
                "Random | new java.util.Random()",
                "own Random | new java.util.Random()",
                "Random::new | new java.util.Random()",
                "serializable Random::new | new java.util.Random()",
                "Math.random | java.lang.Math.random()",
                "StrictMath.random | java.lang.StrictMath.random()",
                "Math::random | java.lang.Math.random()",
                "SecureRandom | new java.security.SecureRandom()",
                "SecureRandom with a seed | new java.security.SecureRandom(byte[])",
                "SplittableRandom | new java.util.SplittableRandom()",
                "shuffle | java.util.Collections.shuffle(List)",
                "::shuffle | java.util.Collections.shuffle(List)",
                "RandomGenerator.getDefault | java.util.random.RandomGenerator.getDefault()",
                "RandomGenerator.of | java.util.random.RandomGenerator.of(String)",
                "SplittableGenerator.of | java.util.random.RandomGenerator$SplittableGenerator.of(String)",
                "caught | new java.util.Random()"
            })
    void isRefused(String program, String name) {
        for (String strategy : List.of("trust", "must", "mp-state")) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> check(strategy, () -> RandomNumberPrograms.run(program)),
                            strategy);
            assertTrue(
                    e.getMessage().contains("not supported: " + name + ": its random numbers differ"),
                    strategy + ": " + e.getMessage());
        }
        for (String strategy : List.of("random", "pct", "fair-pct", "mp-random")) {
            assertDoesNotThrow(() -> check(strategy, () -> RandomNumberPrograms.run(program)), strategy);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "must", "mp-state", "random"})
    void aFixedSeedIsAllowed(String strategy) throws JmcCheckerException {
        JmcModelCheckerReport report = check(strategy, () -> RandomNumberPrograms.run("seeds"));
        assertEquals(List.of(), report.getLimits());
        assertNull(report.getAssumption());
    }

    @Test
    void aRandomIdIsAllowedAndTheReportNamesTheAssumption() throws JmcCheckerException {
        for (String program : List.of("randomUUID", "::randomUUID")) {
            for (String strategy : List.of("trust", "must", "mp-state")) {
                JmcModelCheckerReport report = check(strategy, () -> RandomNumberPrograms.run(program));
                assertEquals(
                        List.of(
                                "The program uses UUID.randomUUID(); the result assumes that the values of"
                                        + " random UUIDs do not matter."),
                        report.getLimits());
                assertEquals("the values of random UUIDs do not matter", report.getAssumption());
            }
            JmcModelCheckerReport report = check("random", () -> RandomNumberPrograms.run(program));
            assertEquals(List.of(), report.getLimits());
            assertNull(report.getAssumption());
        }
    }

    @Test
    void aThreadOfALibrary() {
        Runnable program = () -> RandomNumberPrograms.run("thread of a library");
        assertDoesNotThrow(() -> check("random", program));
        String message = assertThrows(JmcCheckerException.class, () -> check("trust", program)).getMessage();
        assertTrue(message.contains("code of the program on a thread that JMC does not control"), message);
    }

    // No constant: a static initializer of this class would be refused with managed statics.
    private static List<String> repeating() {
        return List.of("trust", "must", "mp-state");
    }

    private static void assertRefused(String strategy, String program, String ofClass) {
        String message =
                assertThrows(
                                JmcCheckerException.class,
                                () -> check(strategy, () -> RandomNumberPrograms.run(program)),
                                strategy + ", " + program)
                        .getMessage();
        assertTrue(message.contains("not supported: new java.util.Random(): its random numbers differ"), message);
        assertTrue(message.contains(ofClass), strategy + ", " + program + ": " + message);
    }

    @Test
    void aClassThatOnlyAnEarlierTestHasUsed() {
        assumeFalse(
                "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY)),
                "a class that a test has used outside a check is refused by another rule");
        // The JVM initializes three classes here, outside a check; each check runs the initializers again.
        for (String program : List.of("reader", "giver")) {
            RandomNumberPrograms.run(program);
        }
        for (String strategy : repeating()) {
            assertDoesNotThrow(() -> check(strategy, () -> RandomNumberPrograms.run("seeds")), strategy);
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

    @Test
    void nothingIsRefusedOutsideACheck() {
        assertDoesNotThrow(() -> RandomNumberPrograms.run("Random"));
    }
}
