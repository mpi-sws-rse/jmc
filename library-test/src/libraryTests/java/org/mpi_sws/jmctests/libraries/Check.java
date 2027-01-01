package org.mpi_sws.jmctests.libraries;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

/**
 * Checks a program and compares the outcomes that it reports in all executions with those that it may have.
 *
 * <p>An expected race can also fail a program that JMC does not control: often with random, now and then with trust,
 * which then runs it once. A test that demands more than one execution under trust does not pass without JMC, so there
 * is at least one for each library.
 */
final class Check {
    private Check() {}

    /**
     * The trust strategy ends the search after the given number of executions and has seen exactly these outcomes. In
     * {@code blocked} of the executions a thread waits for ever.
     */
    static void trust(Class<? extends Program> program, int executions, int blocked, Set<String> outcomes)
            throws Exception {
        JmcModelCheckerReport report = run(program, "trust", 5000);
        assertEquals(outcomes, Outcomes.take());
        assertNull(report.getIncomplete());
        assertEquals(blocked, report.getBlockedIterations());
        assertEquals(executions, report.getTotalIterations());
    }

    /** The random strategy sees some of these outcomes, and no other, in 300 executions without a deadlock. */
    static void random(Class<? extends Program> program, Set<String> outcomes) throws Exception {
        JmcModelCheckerReport report = run(program, "random", 300);
        Set<String> seen = Outcomes.take();
        assertFalse(seen.isEmpty());
        assertTrue(outcomes.containsAll(seen), () -> "random saw " + seen);
        assertEquals(0, report.getBlockedIterations());
        assertEquals(300, report.getTotalIterations());
    }

    static JmcModelCheckerReport run(Class<? extends Program> program, String strategy, int iterations)
            throws Exception {
        Outcomes.take();
        JmcCheckerConfiguration configuration =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(iterations)
                        .seed(1L)
                        .reportPath("build/test-results/reports/" + program.getSimpleName() + "-" + strategy)
                        .build();
        return new JmcModelChecker(configuration)
                .check(new JmcFunctionalTestTarget(program.getSimpleName(), () -> execute(program)));
    }

    private static void execute(Class<? extends Program> program) {
        try {
            program.getDeclaredConstructor().newInstance().run();
        } catch (Throwable t) {
            Check.<RuntimeException>rethrow(t);
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> void rethrow(Throwable t) throws T {
        throw (T) t;
    }
}
