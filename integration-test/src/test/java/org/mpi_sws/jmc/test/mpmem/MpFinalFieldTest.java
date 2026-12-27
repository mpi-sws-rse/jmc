package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

/**
 * Fields whose first value JMC has not seen written, under {@code must} with shared memory: a read takes its
 * value from the strategy, which must give the value that the field has. By hand: one graph for each value.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class MpFinalFieldTest {

    @TempDir Path reports;

    private void shows(List<String> expected, Consumer<List<String>> program) throws Exception {
        List<String> seen = Collections.synchronizedList(new ArrayList<>());
        MustStrategy strategy = MustStrategy.create(1L, reports.toString());
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("must")
                                .strategyConstructor(config -> strategy)
                                .numIterations(0)
                                .timeout(Duration.ofSeconds(60))
                                .seed(1L)
                                .reportPath(reports.toString())
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "final-field", () -> MpProcess.runMain(() -> program.accept(seen))));
        assertTrue(strategy.exhausted());
        seen.sort(null);
        assertEquals(expected, seen);
        assertEquals(expected.size(), strategy.distinctCompleteGraphs());
    }

    /** The fields are written before anyone else has the object, and nobody writes them again. */
    @Test
    void publishedBeforeTheProcessStarts() throws Exception {
        shows(List.of("5a"), MpFinalFieldProgram::publishedBeforeTheProcessStarts);
    }

    /** The constructor lets the process start before it writes the field. */
    @Test
    void readEarly() throws Exception {
        shows(List.of("0", "1"), MpFinalFieldProgram::readEarly);
    }

    /** The constructor belongs to the JDK, which JMC does not instrument. */
    @Test
    void writtenByTheJdk() throws Exception {
        shows(List.of("3", "7"), MpFinalFieldProgram::writtenByTheJdk);
    }

    /** The elements are written by the JDK, one of them again by main. */
    @Test
    void anArrayFilledByTheJdk() throws Exception {
        shows(List.of("3", "7"), MpFinalFieldProgram::anArrayFilledByTheJdk);
    }

    /** The reader starts first, so that the write is there already when the strategy looks at the read. */
    @Test
    void theReaderBeforeTheWriter() throws Exception {
        shows(List.of("0", "1"), MpFinalFieldProgram::readsAFieldWithoutInitializer);
        shows(List.of("3", "7"), MpFinalFieldProgram::readsWhatTheJdkHasWritten);
        shows(List.of("3", "7"), MpFinalFieldProgram::readsAnElementThatTheJdkHasWritten);
    }

    /** Reflection cannot read a protected field of a class of java.util. That matters only if its value does. */
    @Test
    void aFieldThatReflectionCannotRead() throws Exception {
        shows(List.of("5"), MpFinalFieldProgram::writesAFieldOfAClosedClass);
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> shows(List.of(), MpFinalFieldProgram::readsAFieldOfAClosedClass));
        assertTrue(
                e.getMessage().contains("AbstractList.modCount, which JMC has not seen written"),
                e.getMessage());
    }
}
