package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The first use of a class through a handle of {@code java.lang.invoke}. JMC does not initialise the class
 * for it, so the program would find values that Java does not give; the check refuses the handle.
 *
 * <p>The tests are skipped if the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class HandleLimitsTest {

    private static final String GETTER = "MethodHandle.invokeExact on a handle to a field";

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    private static void refused(String call, String strategy, JmcFunctionalTestTarget.Target program) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                new JmcModelChecker(
                                                new JmcCheckerConfiguration.Builder()
                                                        .strategyType(strategy)
                                                        .numIterations(20)
                                                        .seed(1L)
                                                        .reportPath("build/test-results/jmc-report")
                                                        .build())
                                        .check(new JmcFunctionalTestTarget("handle", program)));
        assertEquals("not supported: java.lang.invoke." + call, e.getMessage());
    }

    /** The read by a handle is the only use of the class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void readOnlyByHandle(String strategy) {
        refused(GETTER, strategy, HandlePrograms::readsOnlyByHandle);
    }

    /** The read by a handle is the first use of the class, and a direct write follows. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void readByHandleBeforeAWrite(String strategy) {
        refused(GETTER, strategy, HandlePrograms::readsByHandleAndWrites);
    }

    /** The write by a handle is the first use of the class, and a direct read follows. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void writeByHandleBeforeARead(String strategy) {
        refused("VarHandle.set", strategy, HandlePrograms::writesByHandle);
    }
}
