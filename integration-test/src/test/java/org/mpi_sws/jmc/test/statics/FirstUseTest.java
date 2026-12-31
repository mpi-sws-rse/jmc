package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertAllInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertTwoRacyChecksInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.blocked;
import static org.mpi_sws.jmc.test.statics.StaticChecks.explored;
import static org.mpi_sws.jmc.test.statics.StaticChecks.longestExecution;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * A class is initialised at its first use in each execution: by the uses that initialise it in
 * Java, in the order of Java, and in no execution that does not use it. What JMC cannot do in this
 * way ends the check as not supported.
 *
 * <p>The expected values are those of a JVM that runs the program once. The tests are skipped if
 * the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class FirstUseTest {

    private static final String TWO_TASKS = "is first used after a thread was started";

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
        InitialiserLog.take();
    }

    /**
     * Runs a check in which each execution returns the notes of its own.
     *
     * @return the notes of the executions, in their order
     */
    private static List<List<String>> notes(String strategy, int iterations, Runnable program)
            throws JmcCheckerException {
        return observe(
                strategy,
                iterations,
                () -> {
                    program.run();
                    return InitialiserLog.take();
                });
    }

    /**
     * A class and the worker class that its initialiser creates share a lock: one object in every
     * execution, so no increment under it is lost.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void outerAndWorkerShareTheLock(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy, "true 0 0 2", FirstUsePrograms.SharedLockOuter::run);
    }

    /** A field without an initial value, in a class without an initialiser, is 0 again. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void fieldWithoutInitialiserIsZeroAgain(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, 0, FirstUsePrograms.OnlyDefault::run);
    }

    /** {@code new A(B.x)} initialises {@code A} first and {@code B} second. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void newInitialisesBeforeItsArgument(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "1 2", FirstUsePrograms::newWithArgument);
    }

    /** A field read through a subclass initialises the class that declares it, only. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void inheritedFieldInitialisesItsClassOnly(String strategy) throws JmcCheckerException {
        assertTwoRacyChecksInitial(strategy, "10 0 1", FirstUsePrograms::inheritedField);
    }

    /**
     * A check that uses a class changes nothing in a later check that does not: the later one has
     * as many events as before, does not run the initialiser, and leaves the field alone.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void classOfAnEarlierCheckIsNotTouched(String strategy) throws JmcCheckerException {
        int before = longestExecution(strategy, 3, FirstUsePrograms.Quiet::run);

        List<List<String>> used = notes(strategy, 3, FirstUsePrograms.Noted::run);
        assertTrue(used.size() > 1, "executions " + used.size());
        assertAllInitial(List.of("initialiser"), used, strategy);
        assertEquals(8, FirstUsePrograms.Noted.x, "what the first check has left");

        List<Integer> later = observe(strategy, 3, FirstUsePrograms.Quiet::run);
        assertTrue(later.size() > 1, "executions " + later.size());
        assertAllInitial(1, later, strategy + ", later check");
        assertEquals(before, longestExecution(strategy, 3, FirstUsePrograms.Quiet::run), "events");
        assertEquals(List.of(), InitialiserLog.take(), "initialisers run in the later checks");
        assertEquals(8, FirstUsePrograms.Noted.x, "after the later checks");
    }

    /**
     * Two checks, each of a program with a class of its own. In every execution of the second
     * check only the initialiser of its own class runs, not the one of the first check.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void laterCheckRunsOnlyTheInitialisersItUses(String strategy) throws JmcCheckerException {
        List<List<String>> first = notes(strategy, 3, FirstUsePrograms.UsedByFirstCheck::run);
        assertTrue(first.size() > 1, "executions " + first.size());
        assertAllInitial(List.of("class of the first check"), first, strategy + ", first check");

        List<List<String>> second = notes(strategy, 3, FirstUsePrograms.UsedBySecondCheck::run);
        assertTrue(second.size() > 1, "executions " + second.size());
        assertAllInitial(List.of("class of the second check"), second, strategy + ", second check");
        assertEquals(List.of(), InitialiserLog.take(), "notes after the second check");
    }

    /** An initialiser that starts a thread starts a new one in every execution. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserStartsAThread(String strategy) throws JmcCheckerException {
        assertTwoChecksInitial(strategy, "3 5", FirstUsePrograms.StartsThread::run);
    }

    /**
     * A thread pool in a static field is a new one in every execution, and runs its task. The
     * program shuts it down, so the pool of an earlier execution would refuse the task.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void staticPoolIsNewInEveryExecution(String strategy) throws JmcCheckerException {
        List<Object[]> seen = new ArrayList<>();
        for (int i = 1; i <= 2; i++) {
            seen.addAll(observe(strategy, 3, FirstUsePrograms.Pool::run));
        }
        assertTrue(seen.size() > 1, "executions " + seen.size());
        Set<Object> pools = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Object[] poolAndResult : seen) {
            pools.add(poolAndResult[0]);
            assertEquals(42, poolAndResult[1], "result of the task");
        }
        assertEquals(seen.size(), pools.size(), "different pools");
    }

    /**
     * A program of one task does the same in every execution: it initialises the class between the
     * same two steps, and the longest of three executions has as many events as the first one.
     * Under trust such a program has one execution, and the second one is that of a second check.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void oneTaskDoesTheSameInEveryExecution(String strategy) throws JmcCheckerException {
        List<List<String>> seen = new ArrayList<>();
        for (int i = 1; i <= 2; i++) {
            seen.addAll(notes(strategy, 3, FirstUsePrograms.OneTask::run));
        }
        assertTrue(seen.size() > 1, "executions " + seen.size());
        assertAllInitial(List.of("before", "initialiser", "after 4"), seen, strategy);
        assertEquals(
                longestExecution(strategy, 1, FirstUsePrograms.OneTask::run),
                longestExecution(strategy, 3, FirstUsePrograms.OneTask::run),
                "events");
    }

    /**
     * An initialiser that throws an exception: in every execution the first use throws an {@link
     * ExceptionInInitializerError}, and the second one a {@link NoClassDefFoundError} without
     * running the initialiser again.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void failingInitialiserFailsAnewInEveryExecution(String strategy)
            throws JmcCheckerException {
        assertFailsAnew(
                strategy,
                "ExceptionInInitializerError of planned, NoClassDefFoundError",
                FirstUsePrograms::usesThrowsExceptionTwice);
    }

    /** As the test before, for an initialiser that throws an error: the first use throws it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void initialiserThatThrowsAnErrorFailsAnewInEveryExecution(String strategy)
            throws JmcCheckerException {
        assertFailsAnew(
                strategy,
                "LinkageError, NoClassDefFoundError",
                FirstUsePrograms::usesThrowsErrorTwice);
    }

    private static void assertFailsAnew(
            String strategy, String thrown, Supplier<String> program) throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy,
                List.of(thrown, "initialiser"),
                () -> {
                    String found = program.get();
                    return List.of(found, String.join(" and ", InitialiserLog.take()));
                });
    }

    /**
     * The initialiser of a superclass initialises the subclass, and then fails. The subclass can
     * be used afterwards.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void subclassInitialisedBeforeItsSuperclassFails(String strategy)
            throws JmcCheckerException {
        assertTwoRacyChecksInitial(
                strategy,
                "ExceptionInInitializerError 0 1",
                FirstUsePrograms::usesSubclassAfterFailure);
    }

    /**
     * Main alone uses a late class. The accesses of the class are of one task, so the only choice
     * is whether main reads the initial value of the object or the write of the thread: one
     * execution each.
     */
    @Test
    void lateClassOfMainUnderTrust() throws JmcCheckerException {
        assertEquals(Map.of(0, 1, 1, 1), explored(FirstUsePrograms::lateInMain));
    }

    /** As the test before, for a late class that the thread alone uses. */
    @Test
    void lateClassOfAThreadUnderTrust() throws JmcCheckerException {
        assertEquals(Map.of(0, 1, 7, 1), explored(FirstUsePrograms::lateInThread));
    }

    /**
     * Under trust nothing orders the initialisation of a late class before the use by a second
     * task, which is refused.
     */
    @Test
    void lateClassOfTwoThreadsIsRefusedUnderTrust() {
        assertRefused(
                "trust",
                FirstUsePrograms::lateInTwoThreads,
                FirstUsePrograms.Late.class.getName(),
                TWO_TASKS);
    }

    /**
     * A late class without an initialiser: nothing but the accesses of the threads has to be
     * ordered. Each thread reads 0 or what the other has written, and both can read 0 with either
     * write last, so there are two executions for each result.
     */
    @Test
    void lateClassWithoutInitialiserUnderTrust() throws JmcCheckerException {
        assertEquals(Map.of(1, 2, 2, 2), explored(LateUsePrograms::twoThreadsCount));
    }

    /** As the test before; a value of an earlier execution would give a larger result. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void lateClassWithoutInitialiser(String strategy) throws JmcCheckerException {
        List<Integer> seen = observe(strategy, 20, LateUsePrograms::twoThreadsCount);
        assertEquals(20, seen.size(), "executions");
        assertTrue(Set.of(1, 2).containsAll(seen), "results " + seen);
    }

    /**
     * Two threads first use a late class without an initialiser, whose superclass has one. The
     * second thread comes after or during the initialisation, so the message names either class.
     */
    @Test
    void lateSuperclassThroughSubclassWithStaticIsRefusedUnderTrust() {
        assertRefused(
                "trust",
                LateUsePrograms::twoThreadsUseSubclass,
                "class " + LateUsePrograms.class.getName() + "$Inherited",
                " task");
    }

    /** Under the other strategies both threads find the superclass initialised. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void lateSuperclassThroughSubclassWithStatic(String strategy) throws JmcCheckerException {
        List<Integer> seen = observe(strategy, 20, LateUsePrograms::twoThreadsUseSubclass);
        assertAllInitial(1, seen, strategy);
    }

    /**
     * Two threads are the first to reach a switch over an enum. The compiler puts the table of the
     * switch into a class of its own that has an initialiser. It is no late class of the program:
     * the JVM fills the table once, which reports no event, and both threads read it. They write
     * to different objects, so there is one execution up to equivalence.
     */
    @Test
    void lateSwitchOfTwoThreadsUnderTrust() throws JmcCheckerException {
        assertEquals(Map.of(4, 1), explored(LateUsePrograms::twoThreadsSwitch));
    }

    /** As the test before, under the other strategies. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void lateSwitchOfTwoThreads(String strategy) throws JmcCheckerException {
        List<Integer> seen = observe(strategy, 20, LateUsePrograms::twoThreadsSwitch);
        assertAllInitial(4, seen, strategy);
    }

    /** Under the other strategies two tasks can use a late class; one of them initialises it. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void lateClassOfTwoThreadsIsInitialisedOnce(String strategy) throws JmcCheckerException {
        List<List<String>> seen =
                notes(
                        strategy,
                        20,
                        () -> {
                            int value = FirstUsePrograms.lateInTwoThreads();
                            assertTrue(value == 1 || value == 2, "value " + value);
                        });
        assertEquals(20, seen.size(), "executions");
        assertAllInitial(List.of("initialiser"), seen, strategy);
    }

    /**
     * An initialiser that waits for a thread that uses the class, a deadlock in Java. Under trust
     * the thread runs, and its use is refused. The other strategies run no other task during an
     * initialiser, and refuse that it waits.
     */
    @ParameterizedTest
    @CsvSource({
        "random,a static initialiser that waits for another thread",
        "pct,a static initialiser that waits for another thread",
        "trust,is used by a task while another task initializes it"
    })
    void useWhileAnotherTaskInitialisesIsRefused(String strategy, String reason) {
        assertRefused(strategy, FirstUsePrograms.JoinsItsUser::run, reason);
    }

    /** As the test before, but the thread does not use the class: it runs to its end in Java. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void initialiserThatWaitsForAThreadIsRefused(String strategy) {
        assertRefused(
                strategy,
                FirstUsePrograms.JoinsThread::run,
                "a static initialiser that waits for another thread");
    }

    /** Trust runs other tasks during an initialiser, so this one can wait for its thread. */
    @Test
    void initialiserWaitsForAThreadUnderTrust() throws JmcCheckerException {
        assertTwoChecksInitial("trust", 5, FirstUsePrograms.JoinsThread::run);
    }

    /** An assumption stops a thread in an initialiser for good. These strategies let no other task run then. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void aFailedAssumptionInAnInitialiserIsRefused(String strategy) {
        assertRefused(
                strategy, FirstUsePrograms::usesStoppedClass, "a failed assumption in a static initialiser");
    }

    /** Main waits for that thread for ever and never comes to its own use of the class. */
    @Test
    void aFailedAssumptionInAnInitialiserBlocksUnderTrust() throws JmcCheckerException {
        assertEquals("1 of 1", blocked("trust", 5, FirstUsePrograms::usesStoppedClass));
    }

    /**
     * A strategy that is not in the list of supported ones, although it extends one of them: a
     * program with static state is refused, and one without is checked.
     */
    @Test
    void otherStrategyIsRefused() throws JmcCheckerException {
        assertRefused(
                "mp-random",
                FirstUsePrograms.Quiet::run,
                FirstUsePrograms.Quiet.class.getName(),
                "strategy");
        assertAllInitial(3, observe("mp-random", 3, FirstUsePrograms::noStatics), "no statics");
    }

    /**
     * A class with an initialiser cannot be used before a check has initialised it. A later check
     * can use it, and leaves the values of its last execution, with which it can be used.
     */
    private static void assertOutside(
            String strategy,
            Class<?> type,
            Supplier<Object> construct,
            Supplier<Integer> run,
            IntSupplier field)
            throws JmcCheckerException {
        JmcUnsupportedFeatureException refused =
                assertThrows(JmcUnsupportedFeatureException.class, construct::get);
        assertTrue(refused.getMessage().startsWith("not supported: "), refused.getMessage());
        assertTrue(refused.getMessage().contains(type.getName()), refused.getMessage());
        assertTrue(refused.getMessage().contains("outside a check"), refused.getMessage());

        assertTwoChecksInitial(strategy, 5, run);

        assertNotNull(construct.get(), "a use after the check");
        assertEquals(7, field.getAsInt(), "the value of the last execution");
    }

    /** Before, in and after a check under random. */
    @Test
    void outsideACheckRandom() throws JmcCheckerException {
        assertOutside(
                "random",
                FirstUsePrograms.OutsideRandom.class,
                FirstUsePrograms.OutsideRandom::new,
                FirstUsePrograms.OutsideRandom::run,
                () -> FirstUsePrograms.OutsideRandom.x);
    }

    /** Before, in and after a check under pct. */
    @Test
    void outsideACheckPct() throws JmcCheckerException {
        assertOutside(
                "pct",
                FirstUsePrograms.OutsidePct.class,
                FirstUsePrograms.OutsidePct::new,
                FirstUsePrograms.OutsidePct::run,
                () -> FirstUsePrograms.OutsidePct.x);
    }

    /** Before, in and after a check under trust. */
    @Test
    void outsideACheckTrust() throws JmcCheckerException {
        assertOutside(
                "trust",
                FirstUsePrograms.OutsideTrust.class,
                FirstUsePrograms.OutsideTrust::new,
                FirstUsePrograms.OutsideTrust::run,
                () -> FirstUsePrograms.OutsideTrust.x);
    }

    /** A class without an initialiser has its initial values from the JVM: no refusal. */
    @Test
    void classWithoutInitialiserOutsideACheck() {
        assertNotNull(new FirstUsePrograms.OnlyDefault());
    }
}
