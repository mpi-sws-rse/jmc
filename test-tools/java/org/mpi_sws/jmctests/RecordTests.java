package org.mpi_sws.jmctests;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;

/**
 * Appends the method of every test, parameterized test or test factory that starts to the file that the environment variable {@code
 * JMC_TESTS_RUN} names, one line per start, named as by {@link ListTests}. A test of the engine of JMC that
 * was planned, but neither started nor was skipped, is a line too: its name and {@code (did not start)}.
 * Without the variable it does nothing. JUnit finds this class through {@code META-INF/services}.
 */
public final class RecordTests implements TestExecutionListener {

    private static final String FILE = System.getenv("JMC_TESTS_RUN");

    private static final String JMC_ENGINE = "[engine:jmc-test-engine]";

    /** The unique ids of the tests that started and of the tests and containers that were skipped. */
    private final Set<String> startedOrSkipped = ConcurrentHashMap.newKeySet();

    private volatile TestPlan plan;

    @Override
    public void testPlanExecutionStarted(TestPlan testPlan) {
        plan = testPlan;
        startedOrSkipped.clear();
    }

    @Override
    public void executionSkipped(TestIdentifier test, String reason) {
        startedOrSkipped.add(test.getUniqueId());
        // The tests below a container that is skipped are not reported one by one.
        plan.getDescendants(test).forEach(below -> startedOrSkipped.add(below.getUniqueId()));
    }

    @Override
    public void testPlanExecutionFinished(TestPlan testPlan) {
        if (FILE == null) {
            return;
        }
        for (TestIdentifier root : testPlan.getRoots()) {
            for (TestIdentifier test : testPlan.getDescendants(root)) {
                if (test.isTest()
                        && test.getUniqueId().contains(JMC_ENGINE)
                        && !startedOrSkipped.contains(test.getUniqueId())) {
                    // The class of a JMC test is a test too, but has no name here and never starts.
                    ListTests.nameOf(testPlan, test).ifPresent(name -> append(name + " (did not start)"));
                }
            }
        }
    }

    @Override
    public void executionStarted(TestIdentifier test) {
        if (FILE == null) {
            return;
        }
        startedOrSkipped.add(test.getUniqueId());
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
