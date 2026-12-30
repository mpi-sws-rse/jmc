package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRacyCheckInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefusedOnceRunAgain;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.checkCannotGoOn;
import static org.mpi_sws.jmc.test.statics.StaticChecks.checkCannotGoOnAfterAStop;
import static org.mpi_sws.jmc.test.statics.StaticChecks.failedWhenRunAgain;
import static org.mpi_sws.jmc.test.statics.StaticChecks.initialiserFailed;
import static org.mpi_sws.jmc.test.statics.StaticChecks.initialiserStopped;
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
 * JVM's and counts, and the next one of the same check is refused, whatever it uses. A later
 * check is refused if it uses a static field of a class of which the initialiser has written a
 * field or read one that holds an object. A number or a text that was only read stays right.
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
     * nothing sets it to 7, so the program finds 0, which Java never gives. The check is refused
     * when this execution starts, so also before trust can miss a repeated step.
     * A later check that reads only the table is refused too; checks of other classes pass.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void caught(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        assertEquals(
                checkCannotGoOn(programs.bad()),
                refusalIn(2, strategy, List.of(7), programs::catchesTheError));
        assertEquals(
                initialiserFailed(programs.bad()),
                refusalIn(1, strategy, List.of(), programs::readsTable));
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
     * The outer initialiser catches the error of the inner one and gives 5. Run again in a later
     * check, it catches the error of a later use and gives 5 too. It has seen no field of the
     * inner class, whose failed read is no access, so nothing is refused there.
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
     * The failing initialiser has only read the number 10. The class of the number is set again
     * in every execution of a later check, which finds 10 as in Java, also if it uses the failed
     * class: the JVM gives the error of a later use, and the program catches both errors.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void onlyReadBeforeTheFailure(String strategy) throws JmcCheckerException {
        FailedInitialiserPrograms programs = FailedInitialiserPrograms.of(strategy);
        assertEquals(List.of(10), observe(strategy, 1, programs::catchesAfterRead));
        StaticChecks.assertTwoChecksInitial(strategy, 10, programs::readsSource);
        StaticChecks.assertTwoChecksInitial(strategy, 10, programs::catchesAfterRead);
    }

    /** As the test before, with a text: "ab" in every execution, as in Java. */
    @Test
    void onlyReadATextBeforeTheFailure() throws JmcCheckerException {
        assertEquals(
                List.of("ab"),
                observe("random", 1, FailedInitialiserPrograms::catchesAfterReadOfText));
        StaticChecks.assertTwoChecksInitial(
                "random", "ab", FailedInitialiserPrograms::readsText);
    }

    /**
     * The failing initialiser reads a static field and adds to the list in it: size 1. In a later
     * execution the list is a new one and nothing adds to it. The field holds an object, so the
     * read makes the class count.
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
     * Pins that a correct program is refused which has the same result in every execution: its
     * outer initialiser gives 5 at the first and at each later error of the inner class. The
     * check ends for the failure alone. A later check of the same program passes.
     */
    @Test
    void caughtFailureEndsTheCheckOfACorrectProgram() throws JmcCheckerException {
        assertEquals(
                checkCannotGoOn(FailedInitialiserPrograms.OptionalPart.class),
                refusalIn(2, "random", List.of(5), FailedInitialiserPrograms::fallback));
        assertEquals(
                List.of(5, 5, 5), observe("random", 3, FailedInitialiserPrograms::fallback));
    }

    /**
     * A class that is initialised after the failure copies the 7. Run again in a later check it
     * copies 0 from a table with a wrong value, which makes the copy wrong: its read is refused.
     */
    @Test
    void copyOfAValueAfterTheFailure() throws JmcCheckerException {
        assertEquals(
                List.of(7),
                observe("random", 1, FailedInitialiserPrograms::copiesAfterTheError));
        assertEquals(
                initialiserFailed(FailedInitialiserPrograms.FailsBeforeLate.class),
                refusalIn(
                        1, "random", List.of(), FailedInitialiserPrograms::copiesAfterTheError));
    }

    /**
     * Each execution is a new run of the program, in which Java gives the error of the first use.
     * The JVM gives it once, and the check ends after that. The second part pins a limit: in a
     * later check the JVM gives the error of a later use, before JMC is told of the access.
     */
    @Test
    void useOfTheFailedClassItself() throws JmcCheckerException {
        assertEquals(
                checkCannotGoOn(FailedInitialiserPrograms.Lone.class),
                refusalIn(2, "random", List.of("first"), FailedInitialiserPrograms::whichError));
        assertEquals(
                List.of("later", "later", "later"),
                observe("random", 3, FailedInitialiserPrograms::whichError));
    }

    /**
     * Java gives 5 in every execution. Run again in the second check, the outer initialiser gets
     * the error of a later use, does not catch it and ends before it sets its field, which keeps
     * the 6 of the first check. The use of the field is refused.
     */
    @Test
    void outerInitialiserFailsWhenRunAgain() throws JmcCheckerException {
        assertEquals(
                List.of(5),
                observe("random", 1, FailedInitialiserPrograms::outerCatchesTheFirstErrorOnly));
        assertEquals(
                failedWhenRunAgain(
                        FailedInitialiserPrograms.OuterOnce.class, NoClassDefFoundError.class),
                refusalIn(
                        1,
                        "random",
                        List.of(),
                        FailedInitialiserPrograms::outerCatchesTheFirstErrorOnly));
    }

    /**
     * No initialiser fails in the JVM. Run again in execution 2, the one here throws before it
     * sets its field, which keeps the 6 of execution 1. A check without the class passes.
     */
    @Test
    void initialiserFailsOnlyWhenRunAgain() throws JmcCheckerException {
        assertRefusedOnceRunAgain(
                "random",
                5,
                FailedInitialiserPrograms::callsOnce,
                failedWhenRunAgain(
                        FailedInitialiserPrograms.CallsOnce.class, IllegalStateException.class));
        assertTwoRacyChecksInitial("random", 1, FailedInitialiserPrograms::harmless);
    }

    /**
     * No initialiser fails in the JVM: the one here adds to the list of another class, size 1. In
     * execution 2 the list is a new one, and the initialiser throws before it adds to it: size 0.
     * It has read the field with the list in its first run, so the read is refused, also in a
     * later check that does not use the class of the initialiser.
     */
    @Test
    void listOfAnotherClassWhenTheInitialiserFailsRunAgain() throws JmcCheckerException {
        String message =
                failedWhenRunAgain(
                        FailedInitialiserPrograms.Registers.class, IllegalStateException.class);
        assertRefusedOnceRunAgain(
                "random", 1, FailedInitialiserPrograms::registersOnce, message);
        assertEquals(
                message,
                refusalIn(1, "random", List.of(), FailedInitialiserPrograms::readsRegistry));
        assertTwoRacyChecksInitial("random", 1, FailedInitialiserPrograms::harmless);
    }

    /**
     * No initialiser fails in the JVM. Run again in execution 2, the one here reads the number 4
     * of another class and throws before it sets its own field, whose read is refused. It never
     * changes the other class, so a later check that reads only the number finds 4, as in Java.
     */
    @Test
    void numberOfAnotherClassWhenTheInitialiserFailsRunAgain() throws JmcCheckerException {
        assertRefusedOnceRunAgain(
                "random",
                4,
                FailedInitialiserPrograms::readsWidthOnce,
                failedWhenRunAgain(
                        FailedInitialiserPrograms.ReadsWidth.class, IllegalStateException.class));
        StaticChecks.assertTwoChecksInitial("random", 4, FailedInitialiserPrograms::readsWidth);
    }

    /**
     * JMC refuses a call in the inner initialiser, which ends the check. The JVM wraps the
     * exception of JMC in an error, with which the outer initialiser ends. Only the outer one has
     * set the table, so a later check that reads the table names the outer class, and JMC as
     * what ended it.
     */
    @Test
    void outerInitialiserOfOneThatJmcEnds() {
        assertEquals(
                "not supported: new java.util.concurrent.Semaphore(int)",
                refusalIn(
                        1, "random", List.of(), FailedInitialiserPrograms::usesOuterOfRefused));
        assertEquals(
                initialiserStopped(FailedInitialiserPrograms.OuterOfRefused.class),
                refusalIn(
                        1, "random", List.of(), FailedInitialiserPrograms::readsTableOfOuter));
    }

    /**
     * An assumption that does not hold halts main inside the initialiser. The exception that then
     * leaves it is a NumberFormatException of its {@code finally} block, which the program throws
     * only because JMC has halted it: the messages name JMC.
     */
    @Test
    void initialiserThrowsAfterJmcHasHaltedIt() {
        Class<?> type = FailedInitialiserPrograms.ThrowsWhenHalted.class;
        assertEquals(
                checkCannotGoOnAfterAStop(type),
                refusalIn(
                        2,
                        "random",
                        List.of(0),
                        FailedInitialiserPrograms::haltedInAnInitialiser));
        assertEquals(
                initialiserStopped(type),
                refusalIn(
                        1, "random", List.of(), FailedInitialiserPrograms::readsTableOfHalted));
    }

    /**
     * Execution 1 leaves a thread behind, which would use a class during execution 2. The class
     * would then be unusable in the JVM, so execution 2 does not start: the check waits for the
     * thread and is refused.
     */
    @Test
    void initialiserOnAThreadOfAnEarlierExecution() {
        FailedInitialiserPrograms.LeftBehind behind =
                new FailedInitialiserPrograms.LeftBehind(
                        FailedInitialiserPrograms.UsedBySameCheck::use);
        assertThreadLeftBehind(
                behind,
                refusalIn(
                        1,
                        "random",
                        List.of(0),
                        () -> FailedInitialiserPrograms.leavesAThreadBehind(behind)));
    }

    /**
     * As the test before, but the thread is left behind by an earlier check. The next check waits
     * for it and is refused before its first execution.
     */
    @Test
    void initialiserOnAThreadOfAnEarlierCheck() throws JmcCheckerException {
        FailedInitialiserPrograms.LeftBehind behind =
                new FailedInitialiserPrograms.LeftBehind(
                        FailedInitialiserPrograms.UsedByEarlierCheck::use);
        assertEquals(
                List.of(0),
                observe(
                        "random",
                        1,
                        () -> FailedInitialiserPrograms.leavesAThreadBehind(behind)));
        assertThreadLeftBehind(
                behind,
                refusalIn(
                        0,
                        "random",
                        List.of(),
                        () -> FailedInitialiserPrograms.leavesAThreadBehind(behind)));
        assertThrows(NoClassDefFoundError.class, FailedInitialiserPrograms.UsedByEarlierCheck::use);
    }

    /**
     * The thread that execution 1 leaves behind ends while the check waits for it before execution
     * 2. In its clean-up it is the first to use a class; JMC ends it at the first event of the
     * initialiser, and the class is unusable in the JVM. Execution 2 uses it and gets an error that
     * the program does not have in Java; the check reports the refusal, which came first.
     *
     * <p>The thread goes on 2 seconds after the start, and the check waits 10 seconds for it. If it
     * is faster than the check, the class breaks at the end of execution 1, with the same result.
     * That the class stays unusable after the check is not intended: a later check cannot use it.
     */
    @Test
    void initialiserDuringTheWaitForTheThread() {
        FailedInitialiserPrograms.LeftBehind behind =
                new FailedInitialiserPrograms.LeftBehind(
                        FailedInitialiserPrograms.UsedDuringTheWait::use);
        assertEquals(
                checkCannotGoOnAfterAStop(FailedInitialiserPrograms.UsedDuringTheWait.class),
                refusalIn(
                        2,
                        "random",
                        List.of(0),
                        () -> {
                            if (behind.isNew()) {
                                behind.finishLater();
                            }
                            int ended = FailedInitialiserPrograms.leavesAThreadBehind(behind);
                            if (ended == 1) {
                                FailedInitialiserPrograms.UsedDuringTheWait.use();
                            }
                            return ended;
                        }));
        assertThrows(NoClassDefFoundError.class, FailedInitialiserPrograms.UsedDuringTheWait::use);
    }

    /**
     * As the test before, but the thread is one of an earlier check, and the next one waits for it.
     * That check does not use the class, and nothing is refused.
     *
     * <p>The next check waits 10 seconds for the thread, which goes on after 2 seconds. That the
     * class stays unusable after the checks is not intended: a later check cannot use it.
     */
    @Test
    void initialiserDuringTheWaitForAThreadOfAnEarlierCheck() throws JmcCheckerException {
        FailedInitialiserPrograms.LeftBehind behind =
                new FailedInitialiserPrograms.LeftBehind(
                        FailedInitialiserPrograms.UsedDuringTheWaitOfACheck::use);
        assertEquals(
                List.of(0),
                observe(
                        "random",
                        1,
                        () -> FailedInitialiserPrograms.leavesAThreadBehind(behind)));
        behind.finishLater();
        assertEquals(
                List.of(1, 1, 1),
                observe(
                        "random",
                        3,
                        () -> FailedInitialiserPrograms.leavesAThreadBehind(behind)));
        assertThrows(
                NoClassDefFoundError.class, FailedInitialiserPrograms.UsedDuringTheWaitOfACheck::use);
    }

    /**
     * As the first of these tests, but execution 2 would use the class too. It would fail with an
     * error that the program does not have in Java, so it must not start.
     */
    @Test
    void useInTheExecutionInWhichAnEarlierThreadFails() {
        FailedInitialiserPrograms.LeftBehind behind =
                new FailedInitialiserPrograms.LeftBehind(
                        FailedInitialiserPrograms.UsedAtOnce::use);
        assertThreadLeftBehind(
                behind,
                refusalIn(
                        1,
                        "random",
                        List.of(0),
                        () -> {
                            int ended = FailedInitialiserPrograms.leavesAThreadBehind(behind);
                            if (ended == 1) {
                                FailedInitialiserPrograms.UsedAtOnce.use();
                            }
                            return ended;
                        }));
    }

    /** Then lets the thread go on, because the next check in this JVM waits for it. */
    private static void assertThreadLeftBehind(
            FailedInitialiserPrograms.LeftBehind behind, String refusal) {
        behind.finish();
        assertTrue(
                refusal.startsWith(
                        "not supported: a thread that main has not joined and that does not end with"
                                + " its execution: thread ")
                        && refusal.contains(" still runs after the time limit of "),
                refusal);
    }

    /**
     * Pins a wrong result of a later check. Java gives 1 in every execution. The failing
     * initialiser gets the list from a class that the agent leaves out, so the class with the
     * static field does not count. In the later check the list is new and nothing adds to it.
     */
    @Test
    void effectOnAGivenListIsNotSeenInALaterCheck() throws JmcCheckerException {
        assertEquals(
                checkCannotGoOn(FailedInitialiserPrograms.AddsToGiven.class),
                refusalIn(2, "random", List.of(1), FailedInitialiserPrograms::addsToGivenList));
        assertEquals(
                List.of(0, 0, 0),
                observe("random", 3, FailedInitialiserPrograms::addsToGivenList));
    }
}
