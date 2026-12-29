package org.mpi_sws.jmc.test.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * The initialisers of the classes that an earlier check in the JVM has used run at the start of
 * every execution, the first one included: trust repeats it, and needs the same steps for that. With
 * the agent option {@code jmcManagedStatics=on} they run at the first use in every execution.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InitialisedByAnEarlierCheckTest {

    @BeforeEach
    void activate() {
        System.setProperty(InitialisedByAnEarlierCheckProgram.ACTIVE, "true");
    }

    @AfterEach
    void deactivate() {
        System.clearProperty(InitialisedByAnEarlierCheckProgram.ACTIVE);
    }

    private static JmcModelCheckerReport check(
            JmcCheckerConfiguration.Builder configuration, String use, List<Integer> results)
            throws Exception {
        return new JmcModelChecker(configuration.seed(1L).build())
                .check(
                        new JmcFunctionalTestTarget(
                                "initialiser",
                                () -> results.add(InitialisedByAnEarlierCheckProgram.run(use))));
    }

    @ParameterizedTest
    @CsvSource({"FIFO, FIFO", "LIFO, LIFO", "RANDOM, RANDOM", "FIFO, a lock"})
    public void bothOrdersOfTheLock(SchedulingPolicy policy, String use) throws Exception {
        List<Integer> results = new ArrayList<>();
        check(
                new JmcCheckerConfiguration.Builder().strategyType("random").numIterations(1),
                use,
                results);
        assertEquals(List.of(2), results);

        results.clear();
        JmcModelCheckerReport report =
                check(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(20),
                        use,
                        results);
        assertEquals(2, report.getTotalIterations());
        assertEquals(0, report.getBlockedIterations());
        assertEquals(List.of(2, 2), results);
    }

    /** What an initialiser leaves behind does not change the verdict of a check without it. */
    @ParameterizedTest
    @ValueSource(strings = {"a held lock", "a thread", "a pool"})
    public void lastingEffect(String use) throws Exception {
        List<Integer> results = new ArrayList<>();
        check(random(1), use, results);
        for (int iterations : new int[] {1, 4}) {
            JmcModelCheckerReport report = check(random(iterations), "nothing", results);
            assertEquals(iterations, report.getTotalIterations());
            assertEquals(0, report.getBlockedIterations());
        }
        results.clear();
        JmcModelCheckerReport report =
                check(trust(SchedulingPolicy.FIFO, Files.createTempDirectory("jmc-init")),
                        "nothing", results);
        assertEquals(2, report.getTotalIterations());
        assertEquals(0, report.getBlockedIterations());
        assertEquals(List.of(2, 2), results);
    }

    /** The first execution of a later check does not see what the earlier check has written. */
    @Test
    public void fieldsAreSetAgain() throws Exception {
        List<Integer> values = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            new JmcModelChecker(random(2).seed(1L).build())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "counter",
                                    () ->
                                            values.add(
                                                    InitialisedByAnEarlierCheckProgram
                                                            .counter())));
        }
        assertEquals(List.of(0, 0, 0, 0), values);
    }

    /**
     * After an initialiser has failed in an earlier check, every check is refused, also one that
     * does not use the class. If every execution runs the initialiser again, a check that uses the
     * class fails with the error of the initialiser and another one passes. The failure is kept
     * for the life of the JVM, so the other methods of this class need another one.
     */
    @Test
    public void failedInitialiser() throws Exception {
        assertTrue(failure(random(1), false).contains("no number"));
        boolean runsAgain = "on".equals(System.getProperty("jmc.managedStatics"));
        for (int iterations : new int[] {1, 3}) {
            for (boolean inAThread : new boolean[] {false, true}) {
                String failure = failure(random(iterations), inAThread);
                assertInitialiserFailed(runsAgain, failure);
                failure =
                        failure(
                                trust(
                                        SchedulingPolicy.FIFO,
                                        Files.createTempDirectory("jmc-init")),
                                inAThread);
                assertInitialiserFailed(runsAgain, failure);
            }
            if (runsAgain) {
                JmcModelCheckerReport report =
                        check(random(iterations), "nothing", new ArrayList<>());
                assertEquals(iterations, report.getTotalIterations());
            } else {
                JmcCheckerConfiguration.Builder later = random(iterations);
                JmcCheckerException refusal =
                        assertThrows(
                                JmcCheckerException.class,
                                () -> check(later, "nothing", new ArrayList<>()));
                assertEquals("not supported: " + INITIALISER_FAILED, refusal.getMessage());
            }
        }
    }

    private static final String INITIALISER_FAILED =
            "the static initializer of class"
                    + " org.mpi_sws.jmc.test.trust.InitialisedByAnEarlierCheckProgram$Failing has"
                    + " ended with an exception; JMC cannot repeat what it did before, so no"
                    + " further execution in this JVM is checked";

    private static void assertInitialiserFailed(boolean runsAgain, String failure) {
        assertEquals(!runsAgain, failure.contains(INITIALISER_FAILED), failure);
        assertTrue(!runsAgain || failure.contains("no number"), failure);
    }

    private static String failure(
            JmcCheckerConfiguration.Builder configuration, boolean inAThread) {
        Throwable failure =
                assertThrows(
                        Throwable.class,
                        () ->
                                new JmcModelChecker(configuration.seed(1L).build())
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "failing",
                                                        () ->
                                                                InitialisedByAnEarlierCheckProgram
                                                                        .useFailing(inAThread))));
        StringWriter text = new StringWriter();
        failure.printStackTrace(new PrintWriter(text));
        return text.toString();
    }

    /** A replay runs the initialisers as the recorded execution did. */
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 4})
    public void replay(int failing) throws Exception {
        new JmcModelChecker(random(1).seed(1L).build())
                .check(
                        new JmcFunctionalTestTarget(
                                "first", () -> InitialisedByAnEarlierCheckProgram.order()));
        Path reports = Files.createTempDirectory("jmc-init");
        List<String> orders = new ArrayList<>();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "replay",
                        () -> {
                            orders.add(InitialisedByAnEarlierCheckProgram.order());
                            if (orders.size() > failing) {
                                throw new AssertionError("deliberate");
                            }
                        });
        JmcModelChecker checker =
                new JmcModelChecker(trust(SchedulingPolicy.FIFO, reports).seed(1L).build());
        assertThrows(JmcCheckerException.class, () -> checker.check(target));
        assertEquals(failing + 1, orders.size());
        new JmcModelChecker(trust(SchedulingPolicy.FIFO, reports).seed(1L).build()).replay(target);
        assertEquals(failing + 2, orders.size());
        assertEquals(orders.get(failing), orders.get(failing + 1));
    }

    private static JmcCheckerConfiguration.Builder random(int iterations) {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("random")
                .numIterations(iterations);
    }

    private static JmcCheckerConfiguration.Builder trust(SchedulingPolicy policy, Path reports) {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("trust")
                .schedulingPolicy(policy)
                .reportPath(reports.toString())
                .debug(true)
                .numIterations(20);
    }
}
