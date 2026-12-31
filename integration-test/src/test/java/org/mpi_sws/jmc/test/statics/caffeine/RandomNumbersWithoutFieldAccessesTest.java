package org.mpi_sws.jmc.test.statics.caffeine;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.test.unmodelled.RandomNumberPrograms;

/**
 * Random numbers in a static initialiser that only an earlier test has used, with an agent that does not instrument
 * field accesses: JMC does not see whether a check uses them, and refuses every check. For the Gradle task {@code
 * testSyncPointsOnly}, see {@link StaticInitWithoutFieldAccessesTest}.
 */
@JmcIgnoreInstrumentation
public class RandomNumbersWithoutFieldAccessesTest {

    /** The initializers of these classes would run again in each later check of the JVM, which would be refused. */
    @AfterAll
    static void forgetTheClasses() throws ClassNotFoundException {
        for (String name : new String[] {"Source", "Reader"}) {
            JmcRuntimeUtils.forgetStaticInitializedClassForTest(
                    Class.forName(
                            RandomNumberPrograms.class.getName() + "$" + name,
                            false,
                            RandomNumberPrograms.class.getClassLoader()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"trust", "must"})
    void areRefusedAlsoAfterASwitchOnAnEnum(String strategy) {
        assumeTrue(
                StaticInitWithoutFieldAccessesTest.fieldAccessesAreLeftOut(), "the agent instruments field accesses");
        RandomNumberPrograms.run("switch on an enum");
        RandomNumberPrograms.run("reader");
        JmcCheckerConfiguration.Builder config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .seed(1L)
                        .numIterations(3)
                        .reportPath("build/test-results/random-numbers-without-field-accesses");
        String message =
                assertThrows(
                                JmcCheckerException.class,
                                () ->
                                        new JmcModelChecker(config.build())
                                                .check(
                                                        new JmcFunctionalTestTarget(
                                                                "source", () -> RandomNumberPrograms.run("source"))))
                        .getMessage();
        assertTrue(message.contains("not supported: new java.util.Random(): its random numbers differ"), message);
    }
}
