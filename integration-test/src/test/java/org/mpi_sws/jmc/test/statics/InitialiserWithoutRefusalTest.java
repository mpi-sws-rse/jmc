package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Initialisers after which no check is refused, under an agent that does not manage static
 * initialisation: one that completes, and those of an enum and an interface, whose failure is not
 * watched. The methods can share a JVM.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InitialiserWithoutRefusalTest {

    @BeforeEach
    void onlyWithoutManagedStatics() {
        StaticChecks.assumeNoManagedStatics();
    }

    /**
     * The exception does not leave the initialiser. Run again as CarefulTable, Careful, the two
     * initialisers give 0, 7 and 8, so every execution finds 8.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserThatCatchesItsException(String strategy) throws JmcCheckerException {
        StaticChecks.assertTwoRacyChecksInitial(
                strategy, 8, FailedInitialiserPrograms::completes);
    }

    /**
     * Pins a documented limit. Java gives 7 in every execution. The agent leaves an enum out, so
     * its failure is not seen; from execution 2 on the table is 0 again and nothing sets it to 7.
     */
    @Test
    void failureInAnEnumIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(7, 0, 0), observe("random", 3, FailedInitialiserPrograms::enumFails));
    }

    /** Pins the same limit for an interface, whose initialiser does not report its end. */
    @Test
    void failureInAnInterfaceIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(7, 0, 0),
                observe("random", 3, FailedInitialiserPrograms::interfaceFails));
    }
}
