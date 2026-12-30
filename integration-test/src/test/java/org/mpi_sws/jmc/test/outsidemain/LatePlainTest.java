package org.mpi_sws.jmc.test.outsidemain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/** A check does not pass while a thread that JMC does not control can still call the program. */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LatePlainTest {

    private static final String[] STRATEGIES = {"random", "trust"};

    private static void check(String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        assertEquals(
                1,
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .numIterations(1)
                                        .seed(1L)
                                        .reportPath("build/test-results/jmc-report")
                                        .build())
                        .check(new JmcFunctionalTestTarget("late", program))
                        .getTotalIterations());
    }

    @AfterEach
    void close() throws Exception {
        LateLibrary.close();
    }

    private static void refused(String how, boolean before, String text) throws Exception {
        for (String strategy : STRATEGIES) {
            if (before) {
                LateLibrary.use(how, LatePlainPrograms::write);
            }
            JmcFunctionalTestTarget.Target program =
                    before ? LatePlainPrograms::runWithout : () -> LatePlainPrograms.run(how);
            String message = assertThrows(JmcCheckerException.class, () -> check(strategy, program)).getMessage();
            assertTrue(message.contains(text), strategy + ": " + message);
            LateLibrary.close();
        }
    }

    /** The call comes after the last execution, while the check still looks. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCallShortlyAfterTheEndIsRefused(boolean before) throws Exception {
        refused("calls soon", before, "not supported: code of the program on a thread that JMC does not control");
    }

    /** The call would come after the check; an older thread counts as well. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aThreadThatWouldCallLaterIsRefused(boolean before) throws Exception {
        refused("calls late", before, "still runs at the end of the check (java.lang.Thread \"library\")");
    }

    @ParameterizedTest
    @CsvSource({"timer, false", "timer, true", "server, false", "server, true"})
    void aThreadThatCanStillCallIsRefused(String how, boolean before) throws Exception {
        refused(how, before, "still runs at the end of the check");
    }

    @ParameterizedTest
    @CsvSource({"virtual sleeps, false", "virtual sleeps, true", "virtual computes, false"})
    @EnabledForJreRange(min = JRE.JAVA_21)
    void aVirtualThreadThatCanStillCallIsRefused(String how, boolean before) throws Exception {
        refused(how, before, "still runs at the end of the check (virtual thread ");
    }

    @Test
    @EnabledForJreRange(min = JRE.JAVA_21)
    void aVirtualThreadAtRestIsNoReason() throws Exception {
        passes("virtual waits", false);
        passes("virtual waits", true);
    }

    /** Only another thread can make these go on. */
    @ParameterizedTest
    @ValueSource(strings = {"idle worker", "idle worker with a limit", "common pool", "waits"})
    void aThreadAtRestIsNoReason(String how) throws Exception {
        passes(how, false);
        passes(how, true);
    }

    private static void passes(String how, boolean before) throws Exception {
        for (String strategy : STRATEGIES) {
            if (before) {
                LateLibrary.use(how, LatePlainPrograms::write);
            }
            check(strategy, before ? LatePlainPrograms::runWithout : () -> LatePlainPrograms.run(how));
            LateLibrary.close();
        }
    }
}
