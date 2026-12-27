package org.mpi_sws.jmctests;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Appends the method of every test, parameterized test or test factory that starts to the file that the environment variable {@code
 * JMC_TESTS_RUN} names, one line per start, named as by {@link ListTests}. Without the variable it does
 * nothing. JUnit finds this class through {@code META-INF/services}.
 */
public final class RecordTests implements TestExecutionListener {

    private static final String FILE = System.getenv("JMC_TESTS_RUN");

    private volatile TestPlan plan;

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        plan = testPlan;
    }

    @Override
    public void executionStarted(TestIdentifier test) {
        if (FILE == null) {
            return;
        }
        ListTests.nameOf(plan, test).ifPresent(RecordTests::append);
    }

    private static void append(String name) {
        try {
            Files.writeString(
                    Path.of(FILE),
                    name + System.lineSeparator(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
