package org.mpi_sws.jmc.test.outsidemain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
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

    /** The call would come after the check; an older thread is in code of the program then. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aThreadThatWouldCallLaterIsRefused(boolean before) throws Exception {
        refused("calls late", before, "still runs at the end of the check (java.lang.Thread \"library\")");
    }

    @ParameterizedTest
    @ValueSource(strings = {"timer", "server"})
    void aThreadThatCanStillCallIsRefused(String how) throws Exception {
        refused(how, false, "still runs at the end of the check");
    }

    /** These threads cannot go on by themselves. */
    @ParameterizedTest
    @ValueSource(strings = {"idle worker", "idle worker with a limit", "common pool", "waits"})
    void aThreadAtRestIsNoReason(String how) throws Exception {
        for (String strategy : STRATEGIES) {
            check(strategy, () -> LatePlainPrograms.run(how));
            LateLibrary.close();
        }
    }

    /** What a set-up has started and what waits in the JDK or in a native method is no reason either. */
    @ParameterizedTest
    @ValueSource(strings = {"timer", "server", "idle worker", "idle worker with a limit", "waits"})
    void anOlderThreadOutsideTheProgramIsNoReason(String how) throws Exception {
        for (String strategy : STRATEGIES) {
            LateLibrary.use(how, LatePlainPrograms::write);
            check(strategy, LatePlainPrograms::runWithout);
            LateLibrary.close();
        }
    }
}
