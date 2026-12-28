package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;

/**
 * Every execution of every check starts with the static fields of the program in the state that
 * their static initialisers give. This includes the first execution of a check that runs after
 * another check in the same JVM, whatever that check has left in the fields.
 *
 * <p>The tests run several checks of one program after each other. They can share a JVM and run in
 * any order: each uses program classes of its own (see {@link InitOrderStatePrograms}), and expects
 * the initial state from the first check on.
 *
 * <p>An initialiser can use a class whose own initialiser is still running. JMC cannot repeat what
 * the JVM does then: from the first execution that runs the initialisers again on, a check that
 * uses such classes ends as not supported. What a program finds in that execution is no answer of
 * the check. The programs of these tests are in {@link InitOrderPrograms}.
 *
 * <p>The execution in which the JVM initialises a class runs the initialiser at the first use,
 * later ones at their start. The strategy {@code trust} can compare the two and end the check
 * because the execution was not repeated, also for a correct program. The tests allow this only in
 * the check that uses the classes first, and only where the two orders of the steps differ.
 *
 * <p>The tests are skipped if the agent of the JVM manages static initialisation: each class is
 * then initialised at its first use in an execution, and the initialisers are not run again at the
 * start of it.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class InitOrderBetweenChecksTest {

    /** How the message starts if {@code trust} finds that an execution was not repeated. */
    private static final String NOT_REPEATED =
            "This is no result about the program: it did not repeat an execution that trust ran"
                    + " again.";

    @BeforeEach
    void onlyWithoutManagedStatics() {
        assumeFalse(
                "on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY)),
                "the agent of this JVM initialises a class at its first use in an execution");
    }

    /** Runs a check with at most the given number of iterations. */
    private static void check(String strategy, int iterations, Runnable program)
            throws JmcCheckerException {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .seed(1L)
                        .numIterations(iterations)
                        .build();
        new JmcModelChecker(config).check(new JmcFunctionalTestTarget("statics", program::run));
    }

    /** Runs a check and returns what the program found in each execution, in their order. */
    private static <T> List<T> observe(String strategy, int iterations, Supplier<T> program)
            throws JmcCheckerException {
        List<T> seen = new ArrayList<>();
        check(strategy, iterations, () -> seen.add(program.get()));
        return seen;
    }

    /** Asserts that there was an execution, and that each one found the initial state. */
    private static <T> void assertAllInitial(T initial, List<T> seen, String where) {
        assertFalse(seen.isEmpty(), where + ": no execution");
        assertEquals(Collections.nCopies(seen.size(), initial), seen, where);
    }

    /** Runs two checks and asserts that each execution of both found the initial state. */
    private static <T> void assertTwoChecksInitial(
            String strategy, T initial, Supplier<T> program) throws JmcCheckerException {
        for (int i = 1; i <= 2; i++) {
            assertAllInitial(initial, observe(strategy, 3, program), strategy + ", check " + i);
        }
    }

    /** Two and three checks of a counter: each execution finds zero. */
    @ParameterizedTest
    @CsvSource({"random,2", "random,3", "pct,2", "pct,3", "trust,2", "trust,3"})
    void counterStartsFromZeroInEveryCheck(String strategy, int checks)
            throws JmcCheckerException {
        for (int i = 1; i <= checks; i++) {
            List<Integer> seen = observe(strategy, 5, InitOrderStatePrograms.Counter::run);
            assertAllInitial(0, seen, strategy + ", check " + i);
        }
    }

    /** A correct program passes in the second check as in the first. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void correctProgramPassesTwice(String strategy) throws JmcCheckerException {
        check(strategy, 3, InitOrderStatePrograms.Correct::run);
        check(strategy, 3, InitOrderStatePrograms.Correct::run);
    }

    /**
     * A program that fails from the initial state only fails in the second check as in the first.
     * One iteration: a later one must not make up for a first one that started from another state.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void wrongProgramFailsTwice(String strategy) {
        for (int i = 1; i <= 2; i++) {
            JmcCheckerException failure =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> check(strategy, 1, InitOrderStatePrograms.Wrong::run),
                            strategy + ", check " + i);
            assertFailedWith("x is 1 at the end", failure);
        }
    }

    /** Asserts that a check failed with the assertion of the program that has the given text. */
    private static void assertFailedWith(String text, JmcCheckerException failure) {
        assertTrue(failure.getCause() instanceof AssertionError, "cause: " + failure.getCause());
        assertEquals(text, failure.getCause().getMessage());
    }

    /** The objects of static final fields: an atomic integer, a list and an array. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void finalObjectsStartInitial(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "7 [3] 1,2", InitOrderStatePrograms.FinalObjects::run);
    }

    /** A static lock and a static monitor can be taken, and what they protect is initial. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void locksStartFree(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "0 0", InitOrderStatePrograms.Locks::run);
    }

    /** An initialiser that reads a class which the program has initialised before. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void derivedStaticAfterItsSource(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "10 11", InitOrderStatePrograms.BaseFirst::run);
    }

    /** An initialiser that reads a class which is initialised by this read. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void derivedStaticInitialisesItsSource(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "10 11", InitOrderStatePrograms.DerivedFirst::run);
    }

    /** The second check uses another strategy than the first. */
    @ParameterizedTest
    @CsvSource({"random,trust", "trust,random"})
    void strategyChangesBetweenChecks(String first, String second) throws JmcCheckerException {
        assertAllInitial(0, observe(first, 3, InitOrderStatePrograms.MixedCounter::run), first);
        assertAllInitial(
                0,
                observe(second, 3, InitOrderStatePrograms.MixedCounter::run),
                second + " after " + first);
    }

    /** A check that fails after the program has changed its static field, and a check after it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void checkAfterFailedCheckStartsInitial(String strategy) throws JmcCheckerException {
        JmcCheckerException failure =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(strategy, 3, () -> InitOrderStatePrograms.FailsHalfway.run(true)));
        assertFailedWith("planned failure", failure);
        List<Integer> seen =
                observe(strategy, 3, () -> InitOrderStatePrograms.FailsHalfway.run(false));
        assertAllInitial(0, seen, strategy + ", after the failed check");
    }

    /**
     * The executions of one check after its first one find zero. The first one is left to the
     * other tests. The program is racy, so that the strategy {@code trust} has more than one.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void laterExecutionsOfOneCheckStartInitial(String strategy) throws JmcCheckerException {
        List<Integer> seen = observe(strategy, 5, InitOrderStatePrograms.RacyCounter::run);
        assertTrue(seen.size() > 1, strategy + ": executions " + seen.size());
        assertAllInitial(0, seen.subList(1, seen.size()), strategy + ", later executions");
    }

    /** Runs a check of a racy program; asserts several executions, all from the initial state. */
    private static <T> void assertRacyCheckInitial(
            String strategy, T initial, Supplier<T> program, String where)
            throws JmcCheckerException {
        List<T> seen = observe(strategy, 5, program);
        assertTrue(seen.size() > 1, where + ": executions " + seen.size());
        assertAllInitial(initial, seen, where);
    }

    /** As {@link #assertTwoChecksInitial}, with several executions in each check. */
    private static <T> void assertTwoRacyChecksInitial(
            String strategy, T initial, Supplier<T> program) throws JmcCheckerException {
        for (int i = 1; i <= 2; i++) {
            assertRacyCheckInitial(strategy, initial, program, strategy + ", check " + i);
        }
    }

    /**
     * As {@link #assertTwoRacyChecksInitial}, for classes that the first check initialises and
     * whose initialisers take their steps in another order when they are run again. Under {@code
     * trust} the first check can end because of that; the second one has to find the initial state.
     */
    private static void assertInitialOnceRepeated(
            String strategy, String initial, Supplier<String> program)
            throws JmcCheckerException {
        String where = strategy + ", check 1";
        int[] started = new int[1];
        List<String> seen = new ArrayList<>();
        try {
            check(
                    strategy,
                    5,
                    () -> {
                        started[0]++;
                        seen.add(program.get());
                    });
            assertTrue(seen.size() > 1, where + ": executions " + seen.size());
            assertAllInitial(initial, seen, where);
        } catch (JmcCheckerException failure) {
            if (!isNotRepeated(strategy, failure)) {
                throw failure;
            }
            assertEndedInSecond(initial, started[0], seen, where);
        }
        assertRacyCheckInitial(strategy, initial, program, strategy + ", check 2");
    }

    /** Three classes, each initialised by the initialiser of the one before it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void chainOfInitialisers(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "12 11 10", InitOrderStatePrograms.ChainStart::run);
    }

    /**
     * A class and the class its initialiser reads: the order in which they are used is free. Each
     * order has classes of its own, since the first use in the JVM initialises them for good.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void orderOfUseDoesNotMatter(String strategy) throws JmcCheckerException {
        assertRacyCheckInitial(
                strategy,
                "10 11",
                InitOrderStatePrograms.Pair::sourceFirst,
                strategy + ", source used first");
        assertRacyCheckInitial(
                strategy,
                "10 11",
                InitOrderStatePrograms.Pair::derivedFirst,
                strategy + ", derived used first");
    }

    /** Two static fields of different classes that refer to one array. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aliasesStayOneObject(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "true 7", InitOrderStatePrograms.Alias::run);
    }

    /** The initialiser of an outer class reads its nested class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerReadsNested(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "10 11", InitOrderStatePrograms.OuterReadsNested::run);
    }

    /** The initialiser of a nested class reads its outer class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedReadsOuter(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy, "10 11", InitOrderStatePrograms.OuterReadByNested.Nested::run);
    }

    /** The initialiser of a subclass reads its superclass. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void subclassReadsSuperclass(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "10 11", InitOrderStatePrograms.Child::run);
    }

    /** An initialiser reads a constant of a class that has no initialiser. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserReadsConstant(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "5 6", InitOrderStatePrograms.ConstantReader::run);
    }

    /** Whether the check ended because the program is not supported. */
    private static boolean isRefusal(JmcCheckerException failure) {
        return failure.getCause() instanceof JmcUnsupportedFeatureException
                && failure.getMessage().startsWith("not supported: ");
    }

    /** Whether {@code trust} ended the check because an execution was not repeated. */
    private static boolean isNotRepeated(String strategy, JmcCheckerException failure) {
        return "trust".equals(strategy)
                && failure.getCause() instanceof JmcUnsupportedFeatureException
                && failure.getMessage().startsWith(NOT_REPEATED);
    }

    /**
     * Asserts that the first execution found the initial state and that the second one was the
     * last. That one can end while the initialisers are run again, before the program starts.
     */
    private static void assertEndedInSecond(
            String initial, int started, List<String> seen, String where) {
        assertTrue(started == 1 || started == 2, where + ": started " + started);
        assertFalse(seen.isEmpty(), where + ": the first execution did not end");
        assertEquals(initial, seen.get(0), where + ": first execution");
    }

    /**
     * Runs a check that has to end with an exception, and returns it. The program fails if it finds
     * another state than the initial one.
     *
     * @param started its first element counts the executions in which the program started
     * @param seen gets what the program found in each execution
     */
    private static JmcCheckerException failureOf(
            String strategy,
            String initial,
            Supplier<String> program,
            int[] started,
            List<String> seen) {
        return assertThrows(
                JmcCheckerException.class,
                () ->
                        check(
                                strategy,
                                5,
                                () -> {
                                    started[0]++;
                                    String found = program.get();
                                    seen.add(found);
                                    if (!initial.equals(found)) {
                                        throw new AssertionError("found " + found);
                                    }
                                }),
                () -> strategy + ": not refused, found " + seen);
    }

    /**
     * Asserts that a check is refused in the given execution, counted from 1, that the executions
     * before it found the initial state, and that the refusal names two classes. The program fails
     * if it finds another state, so that this failure must not be what the check reports.
     */
    private static void assertRefusedIn(
            int execution,
            String strategy,
            String initial,
            Supplier<String> program,
            String nested,
            String outer) {
        int[] started = new int[1];
        List<String> seen = new ArrayList<>();
        JmcCheckerException failure = failureOf(strategy, initial, program, started, seen);
        assertRefusal(execution, strategy, initial, failure, started[0], seen, nested, outer);
    }

    /** Asserts what {@link #assertRefusedIn} says of a check that has ended with the failure. */
    private static void assertRefusal(
            int execution,
            String strategy,
            String initial,
            JmcCheckerException failure,
            int started,
            List<String> seen,
            String nested,
            String outer) {
        assertTrue(isRefusal(failure), strategy + ": ended with " + failure);
        assertEquals(execution, started, strategy + ": executions, found " + seen);
        assertEquals(
                Collections.nCopies(execution - 1, initial),
                seen.subList(0, execution - 1),
                strategy + ": before the refusal");
        String classes = InitOrderPrograms.of(strategy).getClass().getName() + "$";
        assertNames(classes + nested, failure);
        assertNames(classes + outer, failure);
    }

    /** Asserts that the message has the name of the class, not only a longer name. */
    private static void assertNames(String className, JmcCheckerException failure) {
        List<String> words = List.of(failure.getMessage().split("[ ,;]+"));
        assertTrue(words.contains(className), className + " not in: " + failure.getMessage());
    }

    /**
     * Two checks of a program whose classes the JVM initialises in the first execution. The values
     * of that execution are the ones of the JVM. The second execution is the first one that runs
     * the initialisers again, so the first check is refused there, and the second check in its
     * first execution. Under {@code trust} the second execution of the first check can end before
     * that, because its steps are not those of the first one.
     */
    private static void assertRefusedOnceRunAgain(
            String strategy,
            String initial,
            Supplier<String> program,
            String nested,
            String outer) {
        int[] started = new int[1];
        List<String> seen = new ArrayList<>();
        JmcCheckerException failure = failureOf(strategy, initial, program, started, seen);
        if (isNotRepeated(strategy, failure)) {
            assertEndedInSecond(initial, started[0], seen, strategy + ", check 1");
        } else {
            assertRefusal(2, strategy, initial, failure, started[0], seen, nested, outer);
        }
        assertRefusedIn(1, strategy, initial, program, nested, outer);
    }

    /**
     * Asserts that neither of two checks gives a wrong answer: each execution finds the initial
     * state, or the check is refused. The execution that is refused may find anything.
     */
    private static void assertInitialOrRefused(
            String strategy, String initial, Supplier<String> program) {
        assertInitialOrRefused(strategy, initial, program, false);
    }

    /**
     * As {@link #assertInitialOrRefused(String, String, Supplier)}.
     *
     * @param otherOrder whether the initialisers take their steps in another order when they are
     *     run again, so that {@code trust} can end the first check because of that
     */
    private static void assertInitialOrRefused(
            String strategy, String initial, Supplier<String> program, boolean otherOrder) {
        for (int i = 1; i <= 2; i++) {
            String where = strategy + ", check " + i;
            int[] started = new int[1];
            List<String> seen = new ArrayList<>();
            boolean refused = false;
            try {
                check(
                        strategy,
                        5,
                        () -> {
                            started[0]++;
                            seen.add(program.get());
                        });
            } catch (JmcCheckerException failure) {
                if (otherOrder && i == 1 && isNotRepeated(strategy, failure)) {
                    assertEndedInSecond(initial, started[0], seen, where);
                    continue;
                }
                assertTrue(isRefusal(failure), where + ": ended with " + failure);
                refused = true;
            }
            int answered = refused ? started[0] - 1 : started[0];
            assertTrue(refused || answered > 1, where + ": executions " + answered);
            assertTrue(seen.size() >= answered, where + ": an execution did not end");
            assertEquals(
                    Collections.nCopies(answered, initial), seen.subList(0, answered), where);
        }
    }

    /**
     * The initialiser of an outer class assigns 10 to a field and then creates an object of its
     * nested class, whose initialiser reads the field and adds 1. The JVM gives 10 and 11. Run
     * again, the nested initialiser comes first and reads what the last execution left.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerAssignsBeforeNestedReads(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10 11",
                programs::outerCreatesNested,
                "OuterCreatesNested$Nested",
                "OuterCreatesNested");
    }

    /**
     * As {@link #outerAssignsBeforeNestedReads}, with a superclass whose initialiser creates an
     * object of its subclass.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void superclassCreatesItsSubclass(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10 11",
                programs::parentCreatesChild,
                "CreatedChild",
                "CreatingParent");
    }

    /**
     * The initialiser of a class creates a lock and then an object of another class, whose
     * initialiser copies the reference to the lock. In the JVM both fields refer to one object. Run
     * again, the copy is made first, of the lock of the last execution.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void sharedObjectOfCycleStaysOne(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "one object",
                programs::lockOwner,
                "LockSharer",
                "LockOwner");
    }

    /**
     * A check that uses no class of a cycle is not refused after one that was. Its own initialisers
     * are nested, but the inner one finishes before the outer one reads its class.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void acyclicPairAfterRefusedCycle(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10 11",
                programs::cyclicPair,
                "CyclicNested",
                "CyclicOuter");
        assertTwoRacyChecksInitial(strategy, "11 10", programs::acyclicPair);
    }

    /**
     * A class whose initialiser reads a class of a cycle after the cycle has finished. Run
     * again, it reads a value that can be wrong, so a check that uses only this class is refused
     * as well.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void readerOfCycleIsRefused(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertAllInitial("10 11 12", observe(strategy, 1, programs::cycleThenReader), strategy);
        assertRefusedIn(1, strategy, "12", programs::readerOnly, "ReadNested", "ReadOuter");
    }

    /** The program names the field of the outer class by a subclass that inherits it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void fieldOfCycleThroughSubclass(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10",
                programs::inheritedField,
                "NestedInDeclaring",
                "DeclaringOuter");
    }

    /**
     * The nested initialiser reads a final field of the outer class through a method of that
     * class.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedReadsThroughMethodOfOuter(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10 11",
                programs::nestedCallsGetter,
                "GetterNested",
                "GetterOuter");
    }

    /**
     * The nested initialiser calls a method of the outer class that reads no static field, and
     * creates an object of the outer class. The order of the two initialisers then does not matter
     * for the values. It does for {@code trust}, which can end the first check for it.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedUsesNoFieldOfOuter(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOnceRepeated(strategy, "10 11", programs::nestedUsesNoField);
    }

    /**
     * Three initialisers inside each other, of which the innermost reads the outermost class.
     * The one between them belongs to the cycle too: a check that uses only its class is
     * refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void classBetweenTheTwoOfCycle(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertAllInitial("10 5 11", observe(strategy, 1, programs::threeDeep), strategy);
        assertRefusedIn(1, strategy, "5", programs::middleOnly, "DeepInner", "DeepOuter");
    }

    /**
     * A check with one execution, in which the JVM runs the initialisers of a cycle: not
     * refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void cycleInOnlyExecution(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertEquals(
                List.of("10 11"), observe(strategy, 1, programs::pairOfOneExecution), strategy);
    }

    /**
     * The nested initialiser of a cycle throws, and with it the outer one; the program catches the
     * error. Classes that are initialised after that are not taken for a part of the cycle.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void acyclicPairAfterThrowingCycle(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertEquals(List.of("unusable"), observe(strategy, 1, programs::throwingPair), strategy);
        assertTwoRacyChecksInitial(strategy, "11 10", programs::pairAfterThrowing);
    }

    /**
     * The nested initialiser assigns 20 to the field of the outer class, which was 10. Run again,
     * the outer initialiser comes last and gives 10.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedAssignsFieldOfOuter(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "20 1",
                programs::nestedAssignsOuter,
                "AssigningNested",
                "AssignedOuter");
    }

    /**
     * The outer initialiser assigns 5 to the field of a third class, where it was 1, and then the
     * nested one reads it and adds 1: 6. Run again as third, nested, outer, the nested one reads 1
     * and gives 2. No initialiser uses a class whose initialiser is still running.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void orderThroughThirdClass(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy, "10 5 6", programs::outerSetsThird, "SetNested", "SetOuter");
    }

    /**
     * As {@link #orderThroughThirdClass}, with a third class that has no initialiser and whose
     * field the program changes. Run again, the nested initialiser reads what the program left.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void orderThroughThirdClassWithoutInitialiser(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10 5 6",
                programs::outerSetsThirdWithoutInitialiser,
                "BareNested",
                "BareOuter");
    }

    /**
     * The outer and then the nested initialiser add to the list of a third class. Run again, the
     * nested one adds first. Neither assigns a static field of another class.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void orderThroughObjectOfThirdClass(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10 [outer, nested]",
                programs::outerAndNestedAddToList,
                "AddingNested",
                "AddingOuter");
    }

    /**
     * The nested initialiser reads the field of the outer class by reflection: 10, and gives 11.
     * Run again, it comes first and reads what the last execution left.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedReadsOuterByReflection(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy,
                "10 11",
                programs::nestedReadsByReflection,
                "ReflectingNested",
                "ReflectedOuter");
    }

    /**
     * The nested class is an enum, which the agent leaves out: its initialiser is not run again,
     * and its field, which the program does not change, keeps the value 11 of the JVM.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedEnumReadsOuter(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOrRefused(
                strategy, "10 11", programs::nestedEnumReads);
    }

    /**
     * The nested class is an enum whose initialiser assigns 20 to the field of the outer class,
     * which was 10. Only the outer initialiser is run again, and gives 10.
     */
    @Disabled(
            "The agent leaves an enum out, so its initialiser is not run again and what it assigns "
                    + "to another class is missing: Java gives 20, the check reports 10.")
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedEnumAssignsOuter(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOrRefused(
                strategy, "20", programs::nestedEnumAssigns);
    }

    /**
     * The agent leaves the outer class out. Its field is 10 while the nested initialiser reads
     * it and gives 11, and 30 after that. Only the nested one is run again, and reads 30.
     */
    @Disabled(
            "The initialiser of a class that the agent leaves out is not seen and not run again, "
                    + "so a nested one reads its last value: Java gives 30 11, the check "
                    + "reports 30 31.")
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedReadsOuterThatIsLeftOut(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOrRefused(
                strategy, "30 11", programs::leftOutOuter);
    }

    /**
     * The outer initialiser assigns 5 to the field of a third class and the nested one then 6.
     * Run again, the outer one comes last and gives 5: a check that uses only the third class is
     * refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void thirdClassAloneSetByBoth(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertAllInitial("10 6", observe(strategy, 1, programs::bothSetThird), strategy);
        assertRefusedIn(
                1, strategy, "6", programs::onlyThirdSetByBoth, "TwiceNested", "TwiceOuter");
    }

    /**
     * Both initialisers add to the list of a third class. Run again, the nested one adds first: a
     * check that uses only the list is refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void listAloneChangedByBoth(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertAllInitial(
                "10 [outer, nested]", observe(strategy, 1, programs::bothAddToShared), strategy);
        assertRefusedIn(
                1, strategy, "[outer, nested]", programs::onlySharedList,
                "SharedNested", "SharedOuter");
    }

    /**
     * The nested initialiser computes 11 from the field of the outer class and assigns it to a
     * third class. Run again, it computes it from what the last execution left: a check that
     * uses only the third class is refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void thirdClassAloneSetFromOuter(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertAllInitial("10 11 11", observe(strategy, 1, programs::nestedPassesValueOn), strategy);
        assertRefusedIn(
                1, strategy, "11", programs::onlyPassedValue, "PassedNested", "PassedOuter");
    }

    /**
     * An initialiser that runs after a cycle assigns 6 to the field of a third class if the cycle
     * gave 11. The program leaves 20 in the outer class of the cycle. Run again, the cycle gives
     * 21, the assignment is not made, and the field is 1: a check that uses only the third class
     * is refused.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void thirdClassAloneWithMissingWrite(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertAllInitial(
                "10 11 6", observe(strategy, 1, programs::writeThatDependsOnCycle), strategy);
        assertRefusedIn(
                1, strategy, "6", programs::onlyFieldOfThatWrite, "ChoiceNested", "ChoiceOuter");
    }

    /**
     * The outer initialiser assigns 5 to the field of a third class by reflection, where it was 1,
     * and the nested one reads it and gives 6. Run again, the nested one reads 1 and gives 2.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerSetsThirdByReflection(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertRefusedOnceRunAgain(
                strategy, "10 5 6", programs::outerSetsByReflection, "MirrorNested", "MirrorOuter");
    }

    /**
     * Both initialisers only read an int and a String of a third class, which only the initialiser
     * of that class assigns. The order of the two does not matter for the values, and no check is
     * refused for it; {@code trust} can end the first check because its steps are not repeated.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void bothOnlyReadValues(String strategy) throws JmcCheckerException {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOnceRepeated(strategy, "5 6", programs::bothReadValues);
    }

    /**
     * Both initialisers only read a constant of an enum. The order of the two does not matter:
     * Java's values are right in every execution, and a refusal is more than is needed. {@code
     * trust} can also end the first check because its steps are not repeated.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void bothOnlyReadEnumConstant(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOrRefused(strategy, "10 11", programs::bothReadEnumConstant, true);
    }

    /**
     * The initialiser of an interface runs inside the one of a class and calls a method that
     * assigns 20 to the field of the class, which was 10. Only the class assigns its field
     * again: 10.
     */
    @Disabled(
            "The initialiser of an interface is not run again, so what it assigns to a class is "
                    + "missing: Java gives 20, the check reports 10.")
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void interfaceInsideAssignsOuter(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOrRefused(strategy, "20", programs::nestedInterface);
    }

    /**
     * The initialiser of an interface creates an object of a class, whose initialiser finds the
     * second field of the interface unassigned. Run again, it finds the object of the JVM there.
     */
    @Disabled(
            "The fields of an interface are not assigned again and keep their objects, so a nested "
                    + "initialiser finds them assigned: Java gives true false, the "
                    + "check reports true true.")
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedReadsOuterInterface(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOrRefused(strategy, "true false", programs::outerInterface);
    }

    /**
     * Both initialisers add to one list, each through another static field of a third class. Run
     * again, the nested one adds first.
     */
    @Disabled(
            "Two static fields that refer to one object are taken for two objects, so the changed "
                    + "order is not seen: Java gives [outer, nested], the check "
                    + "reports [nested, outer].")
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void orderThroughTwoFieldsOfOneObject(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        assertInitialOrRefused(strategy, "10 [outer, nested]", programs::oneListUnderTwoNames);
    }

    /**
     * Two classes whose initialisers read each other. The one used first makes the JVM initialise
     * the other one, which reads the default value 0 of the first and gives 1; the first gives 11.
     * Run again, the other one reads what the last execution left. The steps have the same order
     * then: the first class takes none before the other one has finished. So {@code trust} repeats
     * the execution, and the first check has to be refused for the initialisers.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void cycleOfInitialisers(String strategy) {
        InitOrderPrograms programs = InitOrderPrograms.of(strategy);
        for (int execution : new int[] {2, 1}) {
            assertRefusedIn(
                    execution,
                    strategy,
                    "11 1",
                    programs::mutualPair,
                    "MutualOther",
                    "MutualStart");
        }
    }

    /**
     * An initialiser that throws, in a program that catches the error. The execution in which it
     * throws runs to its end, and so do the later ones and the next check. The class stays
     * unusable, as in the JVM; the other class starts initial. The first check has one iteration,
     * so that later executions cannot make up for the one in which the initialiser throws.
     * An initialiser that throws leaves its start event without an end event, and the tasks other
     * than main are then never scheduled.
     */
    @Disabled(
            "An initialiser that throws leaves its start event without an end event, so the "
                    + "tasks other than main are never scheduled.")
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void failedInitialiserLeavesOthersInitial(String strategy) throws JmcCheckerException {
        Supplier<String> program = () -> InitOrderStatePrograms.FailingInitialiser.run(strategy);
        String initial = "unusable 3";
        assertAllInitial(
                initial, observe(strategy, 1, program), strategy + ", initialiser throws");
        assertTwoRacyChecksInitial(strategy, initial, program);
    }
}
