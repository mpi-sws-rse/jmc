package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefusedOnceRunAgain;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.fieldOfInterface;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;
import static org.mpi_sws.jmc.test.statics.StaticChecks.refusalIn;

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
 * A field of an interface that the static initialiser of a class reads, under an agent that does
 * not manage static initialisation. The object in the field is that of earlier executions, and so
 * is what the initialiser makes of it when it is run again. From then on a check that uses a
 * static field of the class is refused; one that does not is not, although the initialiser runs
 * before each of its executions.
 *
 * <p>The methods can share a JVM.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InterfaceReadByInitialiserTest {

    @BeforeEach
    void onlyWithoutManagedStatics() {
        StaticChecks.assumeNoManagedStatics();
    }

    /**
     * Execution 1 finds the new list: 1. Execution 2 copies the same list again and would find 2;
     * the use of the copy is refused. Checks that do not use the class pass before and after a
     * further refused one.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void copyOfTheField(String strategy) throws JmcCheckerException {
        InterfaceReadByInitialiserPrograms programs =
                InterfaceReadByInitialiserPrograms.of(strategy);
        String message = fieldOfInterface(programs.lists());
        assertRefusedOnceRunAgain(strategy, 1, programs::addsThroughTheCopy, message);
        assertTwoRacyChecksInitial(strategy, 1, InterfaceReadByInitialiserPrograms::harmless);
        assertEquals(message, refusalIn(1, strategy, List.of(), programs::addsThroughTheCopy));
        assertTwoRacyChecksInitial(strategy, 1, InterfaceReadByInitialiserPrograms::harmless);
        // The JVM initialises the second class from the first one, whose field is wrong already.
        assertEquals(
                message, refusalIn(1, strategy, List.of(), programs::addsThroughTheSecondCopy));
        // Now its initialiser is run again, and reads the wrong field.
        assertEquals(
                message, refusalIn(1, strategy, List.of(), programs::addsThroughTheSecondCopy));
    }

    /** The initialiser itself adds: 1, and 2 when it is run again. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void changeByTheInitialiser(String strategy) throws JmcCheckerException {
        InterfaceReadByInitialiserPrograms programs =
                InterfaceReadByInitialiserPrograms.of(strategy);
        String message = fieldOfInterface(programs.filled());
        assertRefusedOnceRunAgain(strategy, 1, programs::addedByTheInitialiser, message);
        assertTwoRacyChecksInitial(strategy, 1, InterfaceReadByInitialiserPrograms::harmless);
        assertEquals(message, refusalIn(1, strategy, List.of(), programs::addedByTheInitialiser));
    }

    /**
     * The first check adds to the list and is refused. In the second one the JVM initialises a
     * class that adds to it too and finds 2, where Java gives 1. The interface is one of an
     * earlier execution, so the read in the initialiser is refused at once.
     */
    @Test
    void firstInitialisationFromAUsedList() {
        String message =
                fieldOfInterface(InterfaceReadByInitialiserPrograms.UsedBefore.class);
        assertEquals(
                message,
                refusalIn(
                        1,
                        "random",
                        List.of(),
                        InterfaceReadByInitialiserPrograms::addsDirectly));
        assertEquals(
                message,
                refusalIn(
                        1,
                        "random",
                        List.of(),
                        InterfaceReadByInitialiserPrograms::usesInitialisedLater));
    }

    /**
     * Pins a wrong result. Java gives 1 in every execution. The initialiser puts the list of the
     * interface into a list of another class, of which it only reads the field. The program uses
     * no static field of the class with the initialiser, and the other class does not count, so
     * nothing is refused and the list keeps its elements.
     */
    @Test
    void listHandedOnToAnotherClassIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(1, 2, 3),
                observe("random", 3, InterfaceReadByInitialiserPrograms::addsToHandedOn));
    }
}
