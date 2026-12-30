package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/** {@code must} does not say that it has explored every execution if main has ended the check itself. */
class EndedByTheProgramExhaustedTest {

    private static final String REPORT = "build/test-results/ended-by-the-program-exhausted";

    private static void check(MustStrategy strategy, Runnable program) throws JmcCheckerException {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyConstructor(c -> strategy).numIterations(5).seed(1L).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("end", program::run));
    }

    @Test
    void withoutAHalt() throws Exception {
        MustStrategy strategy = new MustStrategy(1L, REPORT);
        check(strategy, () -> {});
        assertTrue(strategy.exhausted());
    }

    @Test
    void afterAHalt() throws Exception {
        MustStrategy strategy = new MustStrategy(1L, REPORT);
        check(strategy, () -> {
            throw HaltCheckerException.ok();
        });
        assertEquals(false, strategy.exhausted());
    }

    /** The refusal is what the check reports; the strategy is told of the end all the same. */
    @Test
    void afterARefusalThatMainCatches() {
        MustStrategy strategy = new MustStrategy(1L, REPORT);
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(strategy, () -> {
            try {
                JmcRefusal.refuse("a call");
            } catch (JmcUnsupportedFeatureException refused) {
                throw HaltCheckerException.ok();
            }
        }));
        assertTrue(e.getMessage().contains("not supported: a call"), e.getMessage());
        assertEquals(false, strategy.exhausted());
    }
}
