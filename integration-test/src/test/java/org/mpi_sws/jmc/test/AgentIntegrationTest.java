package org.mpi_sws.jmc.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcTestTarget;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.test.executor.*;

/**
 * The AgentIntegrationTest class is used to test the agent.
 */
public class AgentIntegrationTest {

    @Test
    public void testAgentWithFuture() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).debug(false).build();
        JmcModelChecker jmcModelChecker = new JmcModelChecker(config);

        JmcTestTarget target =
                new JmcFunctionalTestTarget(
                        "RandomFutureCounter",
                        () -> {
                            FutureCounterTestRunner.main(new String[0]);
                        });
        jmcModelChecker.check(target);
    }

    /** The program creates a FutureTask of the JDK. */
    @Test
    public void testAgentWithFutureTask() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).debug(false).build();
        JmcModelChecker jmcModelChecker = new JmcModelChecker(config);

        JmcTestTarget target =
                new JmcFunctionalTestTarget(
                        "RandomFutureTaskCounter",
                        () -> {
                            FutureTaskCounterTestRunner.main(new String[0]);
                        });
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> jmcModelChecker.check(target));
        assertEquals("not supported: new java.util.concurrent.FutureTask(Callable)", e.getMessage());
    }

    @Test
    public void testAgentWithExecutor() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).debug(false).build();
        JmcModelChecker jmcModelChecker = new JmcModelChecker(config);

        JmcTestTarget target =
                new JmcFunctionalTestTarget(
                        "RandomExecutorCounter",
                        () -> {
                            ExecutorTestRunner.main(new String[0]);
                        });
        jmcModelChecker.check(target);
    }

    /** Guava puts JMC's pool into a wrapper of the JDK, and JMC cannot see what is in it. */
    @Test
    public void testAgentWithGuavaMoreExecutor() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).debug(false).build();
        JmcModelChecker jmcModelChecker = new JmcModelChecker(config);

        JmcTestTarget target =
                new JmcFunctionalTestTarget(
                        "RandomGuavaMoreExecutorCounter",
                        () -> {
                            GuavaCounterTestRunner.main(new String[0]);
                        });
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> jmcModelChecker.check(target));
        assertEquals("not supported: java.util.concurrent.ExecutorService.submit(Callable)", e.getMessage());
    }

    @Test
    public void testAgentWithFutureList() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).debug(false).build();
        JmcModelChecker jmcModelChecker = new JmcModelChecker(config);

        JmcTestTarget target =
                new JmcFunctionalTestTarget(
                        "RandomFuturesList",
                        () -> {
                            FutureCounterListTest.main(new String[0]);
                        });
        jmcModelChecker.check(target);
    }

    @Test
    public void testAgentWithFutureDone() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).debug(false).build();
        JmcModelChecker jmcModelChecker = new JmcModelChecker(config);

        JmcTestTarget target =
                new JmcFunctionalTestTarget(
                        "RandomFuturesList",
                        () -> {
                            FutureDoneTestRunner.main(new String[0]);
                        });
        jmcModelChecker.check(target);
    }

    @Test
    public void testAgentWithFuturePoll() throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder().numIterations(10).debug(false).build();
        JmcModelChecker jmcModelChecker = new JmcModelChecker(config);

        JmcTestTarget target =
                new JmcFunctionalTestTarget(
                        "RandomFuturesList",
                        () -> {
                            FutureCounterPollTestRunner.main(new String[0]);
                        });
        jmcModelChecker.check(target);
    }
}
