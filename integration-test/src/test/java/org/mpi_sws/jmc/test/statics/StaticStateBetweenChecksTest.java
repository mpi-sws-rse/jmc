package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertAllInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRacyCheckInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.check;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * Every execution of every check starts with the static fields of the program in the state that
 * their static initialisers give. This includes the first execution of a check that runs after
 * another check in the same JVM, whatever that check has left in the fields.
 *
 * <p>The tests run several checks of one program after each other. They can share a JVM and run in
 * any order: each uses program classes of its own (see {@link StaticStatePrograms}), and expects
 * the initial state from the first check on. They are skipped if the agent of the JVM does not
 * manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class StaticStateBetweenChecksTest {

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    /** Two and three checks of a counter: each execution finds zero. */
    @ParameterizedTest
    @CsvSource({"random,2", "random,3", "pct,2", "pct,3", "trust,2", "trust,3", "fair-pct,2"})
    void counterStartsFromZeroInEveryCheck(String strategy, int checks)
            throws JmcCheckerException {
        for (int i = 1; i <= checks; i++) {
            List<Integer> seen = observe(strategy, 5, StaticStatePrograms.Counter::run);
            assertAllInitial(0, seen, strategy + ", check " + i);
        }
    }

    /** A correct program passes in the second check as in the first. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void correctProgramPassesTwice(String strategy) throws JmcCheckerException {
        check(strategy, 3, StaticStatePrograms.Correct::run);
        check(strategy, 3, StaticStatePrograms.Correct::run);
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
                            () -> check(strategy, 1, StaticStatePrograms.Wrong::run),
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
        assertTwoChecksInitial(strategy, "7 [3] 1,2", StaticStatePrograms.FinalObjects::run);
    }

    /** A static lock and a static monitor can be taken, and what they protect is initial. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void locksStartFree(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "0 0", StaticStatePrograms.Locks::run);
    }

    /** An initialiser that reads a class which the program has initialised before. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void derivedStaticAfterItsSource(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "10 11", StaticStatePrograms.BaseFirst::run);
    }

    /** An initialiser that reads a class which is initialised by this read. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void derivedStaticInitialisesItsSource(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "10 11", StaticStatePrograms.DerivedFirst::run);
    }

    /** The second check uses another strategy than the first. */
    @ParameterizedTest
    @CsvSource({"random,trust", "trust,random"})
    void strategyChangesBetweenChecks(String first, String second) throws JmcCheckerException {
        assertAllInitial(0, observe(first, 3, StaticStatePrograms.MixedCounter::run), first);
        assertAllInitial(
                0,
                observe(second, 3, StaticStatePrograms.MixedCounter::run),
                second + " after " + first);
    }

    /** A check that fails after the program has changed its static field, and a check after it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void checkAfterFailedCheckStartsInitial(String strategy) throws JmcCheckerException {
        JmcCheckerException failure =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(strategy, 3, () -> StaticStatePrograms.FailsHalfway.run(true)));
        assertFailedWith("planned failure", failure);
        List<Integer> seen =
                observe(strategy, 3, () -> StaticStatePrograms.FailsHalfway.run(false));
        assertAllInitial(0, seen, strategy + ", after the failed check");
    }

    /**
     * Every execution of one check finds zero. The program is racy, so that the strategy {@code
     * trust} has more than one.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void everyExecutionOfOneCheckStartsInitial(String strategy) throws JmcCheckerException {
        assertRacyCheckInitial(strategy, 0, StaticStatePrograms.RacyCounter::run, strategy);
    }

    /** Three classes, each initialised by the initialiser of the one before it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void chainOfInitialisers(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "12 11 10", StaticStatePrograms.ChainStart::run);
    }

    /**
     * A class and the class its initialiser reads: the order in which a program uses them is
     * free, and may differ between the checks of one JVM.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void orderOfUseDoesNotMatter(String strategy) throws JmcCheckerException {
        for (int i = 1; i <= 2; i++) {
            assertRacyCheckInitial(
                    strategy,
                    "10 11",
                    StaticStatePrograms.Pair::sourceFirst,
                    strategy + ", source used first, " + i);
            assertRacyCheckInitial(
                    strategy,
                    "10 11",
                    StaticStatePrograms.Pair::derivedFirst,
                    strategy + ", derived used first, " + i);
        }
    }

    /** Two static fields of different classes that refer to one array. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aliasesStayOneObject(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "true 7", StaticStatePrograms.Alias::run);
    }

    /** The initialiser of an outer class reads its nested class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerReadsNested(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "10 11", StaticStatePrograms.OuterReadsNested::run);
    }

    /** The initialiser of a nested class reads its outer class. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void nestedReadsOuter(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy, "10 11", StaticStatePrograms.OuterReadByNested.Nested::run);
    }

    /** The initialiser of a subclass reads its superclass. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void subclassReadsSuperclass(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "10 11", StaticStatePrograms.Child::run);
    }

    /** An initialiser reads a constant of a class that has no initialiser. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserReadsConstant(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "5 6", StaticStatePrograms.ConstantReader::run);
    }

    /**
     * The initialiser of an outer class assigns 10 to a field and then creates an object of its
     * nested class, whose initialiser reads the field and adds 1. The outer class is used first,
     * so the nested one is initialised after the assignment: 10 and 11.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerAssignsBeforeNestedReads(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy, "10 11", StaticStatePrograms.OuterCreatesNested::run);
    }

    /**
     * The initialiser of a superclass assigns 10 to a field and then creates an object of its
     * subclass, whose initialiser reads the field and adds 1. The superclass is used first, so the
     * subclass is initialised after the assignment: 10 and 11.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void superclassCreatesItsSubclass(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "10 11", StaticStatePrograms.CreatingParent::run);
    }

    /**
     * The initialiser of a class creates a lock and then an object of another class, whose
     * initialiser copies the reference to the lock. The class with the lock is used first, so the
     * other one is initialised after the lock exists: both fields refer to one object.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void sharedObjectOfCycleStaysOne(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, true, StaticStatePrograms.LockOwner::run);
    }

    /**
     * Two classes whose initialisers read each other. Each execution finds what the JVM gives when
     * the first of them is used first (see {@link StaticStatePrograms.CycleStart}).
     * A class of the cycle reads the default value of the other one, not what an earlier execution
     * left there.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void cycleOfInitialisers(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "11 1", StaticStatePrograms.CycleStart::run);
    }

    /**
     * An initialiser that throws, in a program that catches the error. Each execution runs to its
     * end, with both of its tasks, and the other class starts initial. The first check has one
     * iteration, so that later executions cannot make up for the first one.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void failedInitialiserLeavesOthersInitial(String strategy) throws JmcCheckerException {
        Supplier<String> program = StaticStatePrograms.FailingInitialiser::run;
        String initial = "unusable 3";
        assertAllInitial(
                initial, observe(strategy, 1, program), strategy + ", initialiser throws");
        assertTwoRacyChecksInitial(strategy, initial, program);
    }
}
