package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.test.statics.StaticChecks.fieldOfInterface;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;
import static org.mpi_sws.jmc.test.statics.StaticChecks.refusalIn;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Static initialisers of instrumented classes that run before the first check of the JVM, under an
 * agent that does not manage static initialisation. They run as in plain Java, and the class
 * registers. A later check sets the fields of a class again in every execution; those of an
 * interface it cannot set again, so it refuses their use.
 *
 * <p>Each method needs a JVM of its own, in which no check has run.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class StaticsOutsideACheckTest {

    @BeforeEach
    void onlyWithoutManagedStatics() {
        StaticChecks.assumeNoManagedStatics();
    }

    /**
     * Java gives 1, before a check and in every execution. The code before the check has only read
     * a number, which a check does not lose, so nothing is refused.
     */
    @Test
    void initialiserOfAClass() throws JmcCheckerException {
        assertEquals(1, FailedInitialiserPrograms.readsUsedOutside());
        assertEquals(
                List.of(1, 1, 1), observe("random", 3, FailedInitialiserPrograms::harmless));
        assertEquals(
                List.of(1, 1, 1),
                observe("random", 3, FailedInitialiserPrograms::readsUsedOutside));
    }

    /**
     * Before a check the program finds the empty list, as in Java, and nothing is refused. That use
     * is not one of a check: a program without the interface passes. The first execution that
     * reads the field itself ends the check.
     */
    @Test
    void interfaceField() throws JmcCheckerException {
        assertEquals(0, InterfaceFieldPrograms.outside());
        assertEquals(
                List.of(1, 1, 1), observe("random", 3, InterfaceFieldPrograms::harmless));
        assertEquals(
                fieldOfInterface(InterfaceFieldPrograms.Outside.class),
                refusalIn(1, "random", List.of(), InterfaceFieldPrograms::outside));
    }
}
