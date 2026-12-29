package org.mpi_sws.jmc.test.statics;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The program of {@link FailedInitialiserTest} under an agent that manages static initialisation:
 * the initialiser runs, and fails, at the first use in every execution. Nothing is refused.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class FailedInitialiserManagedTest {

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    /** In each execution of two checks: Table is 0, Bad sets it to 7 and throws, 7 is found. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void everyExecutionFindsTheWrite(String strategy) throws JmcCheckerException {
        StaticChecks.assertTwoRacyChecksInitial(
                strategy,
                7,
                FailedInitialiserPrograms.of(strategy)::catchesTheErrorThenRaces);
    }
}
