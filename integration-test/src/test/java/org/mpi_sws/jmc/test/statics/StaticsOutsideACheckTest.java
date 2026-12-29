package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Static initialisers of instrumented classes that run before the first check of the JVM, under an
 * agent that does not manage static initialisation. An initialiser reports its start as an event,
 * and without a check there is no scheduler to take it: every such initialiser fails, also one
 * that completes in Java.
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
     * Pins that an initialiser which completes in Java fails here for JMC's own reason. It has used
     * no static field before that, so a check without the class passes. In a check the class stays
     * unusable, with an error that Java does not give; that use is not refused.
     */
    @Test
    void initialiserOfAClass() throws JmcCheckerException {
        assertThrows(LinkageError.class, FailedInitialiserPrograms::readsUsedOutside);
        assertEquals(
                List.of(1, 1, 1), observe("random", 3, FailedInitialiserPrograms::harmless));
        assertThrows(
                NoClassDefFoundError.class,
                () -> observe("random", 3, FailedInitialiserPrograms::readsUsedOutside));
    }

    /**
     * An interface registers before its initialiser fails, and its failure is not watched. The use
     * outside a check is not one of the check: a program without the interface passes.
     */
    @Test
    void interfaceField() throws JmcCheckerException {
        assertThrows(LinkageError.class, InterfaceFieldPrograms::outside);
        assertEquals(
                List.of(1, 1, 1), observe("random", 3, InterfaceFieldPrograms::harmless));
    }
}
