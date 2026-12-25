package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Tests of the strategy {@code jmt} on values that are numbers but not boxed primitives. The
 * strategy compares and names by their content only values whose class is exactly a boxed
 * primitive, {@code String}, {@code BigInteger} or {@code BigDecimal}; no method of a value of
 * another class is called.
 *
 * <p>Run with the task {@code testReadValues}.
 */
@JmcIgnoreInstrumentation
public class JmtPlainValueTest {

    private static JmcModelCheckerReport check(Consumer<JmtPlainValueProgram> program)
            throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        // The program is created inside the run, as its instrumented code needs it.
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "plain-value", () -> program.accept(new JmtPlainValueProgram()));
        return assertTimeoutPreemptively(
                Duration.ofSeconds(60), () -> new JmcModelChecker(config).check(target));
    }

    /**
     * A value written to a field is of a class of the program that extends {@code Number}; its
     * text and its equality read a field of the program. The program has no failure, and the
     * check ends without one: the strategy does not ask the value for its text or compare it.
     */
    @Test
    public void numberOfTheProgramWrittenToAFieldDoesNotStopTheCheck() throws Exception {
        JmcModelCheckerReport report = check(JmtPlainValueProgram::writesANumberOfTheProgram);
        assertTrue(report.getTotalIterations() > 0, "executions: " + report.getTotalIterations());
    }

    /**
     * As the first test with a field that is not volatile, where the strategy chooses the value
     * of the read and compares values.
     */
    @Test
    public void numberOfTheProgramWrittenToAPlainFieldDoesNotStopTheCheck() throws Exception {
        JmcModelCheckerReport report =
                check(JmtPlainValueProgram::writesANumberOfTheProgramToAPlainField);
        assertTrue(report.getTotalIterations() > 1, "executions: " + report.getTotalIterations());
    }

    /**
     * Two different numbers are two values between runs as well: a run in which a thread writes
     * another number than in the execution it extends is not that execution. The program has no
     * failure.
     */
    @Test
    public void differentNumbersAreDifferentValuesBetweenRuns() throws Exception {
        JmcModelCheckerReport report =
                check(JmtPlainValueProgram::writesANumberThatDependsOnARead);
        assertTrue(report.getTotalIterations() > 1, "executions: " + report.getTotalIterations());
    }

    /**
     * The same number is the same value between runs, whatever was written before it: the
     * execution in which the first thread reads 1 is found.
     */
    @Test
    public void sameNumberIsTheSameValueBetweenRuns() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(JmtPlainValueProgram::writesTheSameNumberAfterAnotherWrite));
        assertTrue(
                String.valueOf(thrown.getMessage()).contains("read 1 from px"),
                thrown.toString());
    }

    /**
     * A number written before an object does not change the name of that object between runs:
     * the execution in which the first thread reads 1 is found.
     */
    @Test
    public void numberWrittenBeforeAnObjectDoesNotRenameIt() {
        JmcCheckerException thrown =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(JmtPlainValueProgram::writesTheSameObjectAfterANumber));
        assertTrue(
                String.valueOf(thrown.getMessage()).contains("read 1 from px"),
                thrown.toString());
    }
}
