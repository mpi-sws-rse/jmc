package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** {@link JmtMapKeysProgram} under {@code jmt}. Run with the task {@code testReadValues}. */
@JmcIgnoreInstrumentation
public class JmtMapKeysTest {

    private interface Program {
        void run() throws InterruptedException;
    }

    private static int executions(Program program) throws Exception {
        return executions("jmt", program);
    }

    private static void refused(String text, String strategy, Program program) {
        JmcCheckerException thrown =
                assertThrows(JmcCheckerException.class, () -> executions(strategy, program));
        String message = String.valueOf(thrown.getMessage());
        assertTrue(message.contains("not supported") && message.contains(text), message);
    }

    private static int executions(String strategy, Program program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(1000)
                        .seed(1L)
                        .build();
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "map-keys",
                        () -> {
                            try {
                                program.run();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                        });
        return new JmcModelChecker(config).check(target).getTotalIterations();
    }

    @Test
    public void kinds() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::kinds));
    }

    @Test
    public void nulls() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::nulls));
    }

    @Test
    public void changedAfterALookup() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::changedAfterALookup));
    }

    @Test
    public void callsOfGet() throws Exception {
        assertEquals(1, executions(JmtMapKeysProgram::callsOfGet));
    }

    @Test
    public void newKeyInAThread() {
        refused("main has not put into the map", "jmt", JmtMapKeysProgram::newKeyInAThread);
    }

    /** The map has one location for all keys, which this strategy must not use. */
    @Test
    public void mapOfAnEarlierCheck() throws Exception {
        executions("random", JmtMapKeysProgram::keptMap);
        refused("a map from an earlier check", "jmt", JmtMapKeysProgram::keptMap);
    }

    /** The two threads put in one order or the other. */
    @Test
    public void usedByMainBefore() throws Exception {
        assertEquals(2, executions(JmtMapKeysProgram::usedByMainBefore));
    }
}
