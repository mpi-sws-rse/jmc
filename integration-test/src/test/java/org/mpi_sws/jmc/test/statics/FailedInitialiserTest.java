package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRacyCheckInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefusedOnceRunAgain;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.initialiserFailed;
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
 * Static initialisers that end with a throwable, under an agent that does not manage static
 * initialisation. The JVM runs such an initialiser once and JMC does not run it again, while the
 * classes that it wrote get their initial values again. So the execution in which it fails is the
 * JVM's and counts, and every later one that uses a static field which the initialiser has read
 * or written is refused. A check without such a use is not.
 *
 * <p>The methods can share a JVM: each has classes of its own, for each strategy.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class FailedInitialiserTest {

    @BeforeEach
    void onlyWithoutManagedStatics() {
        StaticChecks.assumeNoManagedStatics();
    }

    /**
     * Execution 1: the JVM initialises the table (0), the failing class sets it to 7 and throws,
     * the program catches the error and finds 7. Execution 2: the table is set to 0 again and
     * nothing sets it to 7, so the program finds 0, which Java never gives; that read is refused.
     * A later check that reads only the table is refused too; checks of other classes pass.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void caught(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        String message = initialiserFailed(programs.bad());
        assertRefusedOnceRunAgain(strategy, 7, programs::catchesTheError, message);
        assertEquals(message, refusalIn(1, strategy, List.of(), programs::readsTable));
        assertTwoRacyChecksInitial(strategy, 1, FailedInitialiserPrograms::harmless);
        StaticChecks.assertTwoChecksInitial(strategy, 1, FailedInitialiserPrograms::readsHealthy);
    }

    /**
     * The error ends main in execution 1. It is neither an assertion failure nor a halt nor an
     * {@code Exception}, so the checker passes it on as it is. In a later check the use of the
     * class gives the error of a later use, before JMC sees an access; Java gives the first error
     * again.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void uncaught(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        ExceptionInInitializerError thrown =
                assertThrows(
                        ExceptionInInitializerError.class,
                        () -> observe(strategy, 5, programs::doesNotCatchTheError));
        assertEquals(NumberFormatException.class, thrown.getCause().getClass());
        assertTwoRacyChecksInitial(strategy, 1, FailedInitialiserPrograms::harmless);
        assertThrows(
                NoClassDefFoundError.class,
                () -> observe(strategy, 5, programs::doesNotCatchTheError));
        assertEquals(
                initialiserFailed(programs.uncaught()),
                refusalIn(1, strategy, List.of(), programs::readsTableOfUncaught));
    }

    /**
     * The outer initialiser catches the error of the inner one and gives 5. Run again, it catches
     * the error of a later use and gives 5 too. It has seen no field of the inner class, whose
     * failed read is no access, so nothing is refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerCatches(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        assertEquals(List.of(5), observe(strategy, 1, programs::outerCatches));
        assertRacyCheckInitial(strategy, 5, programs::outerCatches, strategy + ", check 2");
    }

    /** Both classes stay unusable, and the program finds 3 at the first use and at a later one. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void bothFail(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        assertEquals(List.of(3), observe(strategy, 1, programs::bothFail));
        assertRacyCheckInitial(strategy, 3, programs::bothFail, strategy + ", check 2");
    }

    /**
     * Pins that a class counts as used if the failing initialiser has only read its field. The
     * field is 10 in every execution, as in Java, and the check is refused all the same.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void onlyReadBeforeTheFailure(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        assertEquals(List.of(10), observe(strategy, 1, programs::catchesAfterRead));
        assertEquals(
                initialiserFailed(programs.onlyReads()),
                refusalIn(1, strategy, List.of(), programs::readsSource));
    }

    /**
     * The failing initialiser reads a static field and adds to the list in it: size 1. In a later
     * execution the list is a new one and nothing adds to it. The read makes the class count.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void addsToAListBeforeTheFailure(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        assertEquals(List.of(1), observe(strategy, 1, programs::catchesAfterAdd));
        String message = initialiserFailed(programs.adds());
        assertEquals(message, refusalIn(1, strategy, List.of(), programs::catchesAfterAdd));
        assertEquals(message, refusalIn(1, strategy, List.of(), programs::readsList));
    }

    /**
     * A class that is initialised after the failure copies the 7. Run again it copies 0 from a
     * table with a wrong value, which makes the copy wrong: its read is refused.
     */
    @Test
    void copyOfAValueAfterTheFailure() {
        assertRefusedOnceRunAgain(
                "random",
                7,
                FailedInitialiserPrograms::copiesAfterTheError,
                initialiserFailed(FailedInitialiserPrograms.FailsBeforeLate.class));
    }

    /**
     * Pins a wrong result. Each execution is a new run of the program, in which Java gives the
     * error of the first use. The JVM gives it once and then the error of a later use. That read
     * ends before JMC is told of it, so nothing is refused.
     */
    @Test
    void useOfTheFailedClassItselfIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of("first", "later", "later"),
                observe("random", 3, FailedInitialiserPrograms::whichError));
    }

    /**
     * Pins a wrong result. Java gives 5 in every execution. Run again, the outer initialiser gets
     * the error of a later use, does not catch it and ends before it sets its field. That is only
     * logged, so the field keeps the 6, and then the 7, of the execution before.
     */
    @Test
    void initialiserThatFailsWhenRunAgainIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(5, 6, 7),
                observe(
                        "random",
                        3,
                        FailedInitialiserPrograms::outerCatchesTheFirstErrorOnly));
    }

    /**
     * Pins a wrong result. Java gives 1 in every execution. The failing initialiser gets the list
     * from a class that the agent leaves out, so the class with the static field does not count.
     * From execution 2 on the list is new and nothing adds to it.
     */
    @Test
    void effectOnAGivenListIsNotSeen() throws JmcCheckerException {
        assertEquals(
                List.of(1, 0, 0),
                observe("random", 3, FailedInitialiserPrograms::addsToGivenList));
    }
}
