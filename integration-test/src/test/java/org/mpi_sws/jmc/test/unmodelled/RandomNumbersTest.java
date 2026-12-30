package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

/** A strategy that repeats executions refuses random numbers of Java that no seed determines, by name. */
class RandomNumbersTest {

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

    @Test
    void nothingIsRefusedOutsideACheck() {
        assertDoesNotThrow(() -> RandomNumberPrograms.run("Random"));
    }
}
