package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/**
 * Reads of final fields when a read takes its value from the strategy. The strategy knows no write of a
 * field that is written before anyone else has the object; the read has to give its value all the same.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JmtFinalFieldTest {

    @TempDir Path reports;

    private void shows(String strategy, Set<String> expected, Supplier<String> program)
            throws Exception {
        Set<String> seen = new TreeSet<>();
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(200)
                                .seed(1L)
                                .reportPath(reports.toString())
                                .build())
                .check(new JmcFunctionalTestTarget("final-field", () -> seen.add(program.get())));
        assertEquals(new TreeSet<>(expected), seen);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jmt", "trust", "random"})
    void publishedByARace(String strategy) throws Exception {
        shows(strategy, Set.of("none", "5a"), JmtFinalFieldProgram::publishedByARace);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jmt", "trust", "random"})
    void publishedByAStart(String strategy) throws Exception {
        shows(strategy, Set.of("5a"), JmtFinalFieldProgram::publishedByAStart);
    }

    @ParameterizedTest
    @ValueSource(strings = {"jmt", "trust", "random"})
    void readEarly(String strategy) throws Exception {
        shows(strategy, Set.of("0", "5"), JmtFinalFieldProgram::readEarly);
    }
}
