package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

/** {@link JmtMapKeysProgram} under {@code jmt}. Run with the task {@code testReadValues}. */
@JmcIgnoreInstrumentation
public class JmtMapKeysTest {

    private interface Program {
        void run() throws InterruptedException;
    }

    private static int executions(Program program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType("jmt")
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

    /** The two threads add in one order or the other. */
    @Test
    public void usedByMainBefore() throws Exception {
        assertEquals(2, executions(JmtMapKeysProgram::usedByMainBefore));
    }
}
