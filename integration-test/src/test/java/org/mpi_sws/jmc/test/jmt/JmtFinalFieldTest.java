package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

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

    private JmcModelCheckerReport shows(String strategy, Set<String> expected, Supplier<String> program)
            throws Exception {
        Set<String> seen = new TreeSet<>();
        JmcModelCheckerReport report =
                new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(200)
                                .seed(1L)
                                .reportPath(reports.toString())
                                .build())
                .check(new JmcFunctionalTestTarget("final-field", () -> seen.add(program.get())));
        assertEquals(new TreeSet<>(expected), seen);
        return report;
    }

    private static final String HANDS_OUT =
            "the constructor of org.mpi_sws.jmc.test.jmt.JmtFinalFieldProgram$HandsOut writes a final field and then"
                    + " hands out its object before it ends: executions in which another thread reads the default"
                    + " value of that field are not explored";

    /** Whether the check names a constructor. With a race on the object jmt can have another reason as well. */
    private static boolean namesAConstructor(JmcModelCheckerReport report) {
        String incomplete = report.getIncomplete();
        return incomplete != null && incomplete.contains("the constructor of");
    }

    /** Under {@code jmt} the check says that it misses an execution; with sequential consistency there is none. */
    @ParameterizedTest
    @ValueSource(strings = {"jmt", "trust", "random"})
    void handedOutByARace(String strategy) throws Exception {
        JmcModelCheckerReport report =
                shows(strategy, Set.of("none", "5"), JmtFinalFieldProgram::handedOutByARace);
        if (strategy.equals("jmt")) {
            assertTrue(report.getIncomplete().contains(HANDS_OUT), report.getIncomplete());
        } else {
            assertFalse(namesAConstructor(report), report.getIncomplete());
        }
    }

    /** Not named: the object is out only after the constructor, or the field is written after the object is out. */
    @Test
    void otherConstructorsAreNotNamed() throws Exception {
        assertFalse(namesAConstructor(shows("jmt", Set.of("none", "5a"), JmtFinalFieldProgram::publishedByARace)));
        assertFalse(namesAConstructor(shows("jmt", Set.of("0", "5"), JmtFinalFieldProgram::readEarly)));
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
