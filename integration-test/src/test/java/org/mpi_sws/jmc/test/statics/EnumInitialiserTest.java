package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRacyCheckInitial;
import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;
import static org.mpi_sws.jmc.test.statics.StaticChecks.explored;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * Enums whose initialiser uses other classes. JMC does not manage the initialisation of an enum:
 * the JVM runs its initialiser once, at the first use, and holds a lock of its own meanwhile. What
 * the initialiser does to static state would be missing from every later execution, so a check
 * that comes to it is refused. A task that waits for the lock is not seen by JMC, so no other task
 * may run while the initialiser does. Trust does not keep the others out, and needs the same events
 * in every execution, so it refuses an initialiser that reports an event.
 *
 * <p>An enum is initialised once in the JVM, so each row shows the first use of its enum only if it
 * runs once in the JVM. The tests are skipped if the agent of the JVM does not manage static
 * initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class EnumInitialiserTest {

    private static final String RUNS_ONCE = " is used by a static initializer that runs once";
    private static final String REPORTS =
            " has a static initializer that runs once and reports an event";

    @BeforeEach
    void onlyWithManagedStatics() {
        StaticChecks.assumeManagedStatics();
    }

    /**
     * The initialiser of an enum writes 5 to a static field of another class, which the program
     * then reads. Java gives 5 in every execution; only the first one would have the write here,
     * and the others the initial 1.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void writeOfAnEnumInitialiserIsRefused(String strategy) {
        assertRefused(
                strategy,
                () -> EnumInitialiserPrograms.readsWhatTheEnumWrote(strategy),
                EnumInitialiserPrograms.Target.class.getName() + RUNS_ONCE);
    }

    /**
     * Two threads use an enum for the first time, whose constructor makes the first use of a class
     * with a long initialiser. In Java both threads end.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void enumThatInitialisesAClassInTwoThreadsIsRefused(String strategy) {
        assertRefused(
                strategy,
                () -> EnumInitialiserPrograms.enumThatInitialisesAClass(strategy),
                EnumInitialiserPrograms.LongInitialiser.class.getName() + RUNS_ONCE);
    }

    /**
     * The constructor calls a method of a class with static state that main has used before. In
     * Java both threads end.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void enumThatCallsAMethodInTwoThreadsIsRefused(String strategy) {
        assertRefused(
                strategy,
                () -> EnumInitialiserPrograms.enumThatCallsAMethod(strategy),
                EnumInitialiserPrograms.LongMethod.class.getName() + RUNS_ONCE);
    }

    /**
     * The constructor calls a long method of a class without static state. No other task runs in
     * the middle of it, so none waits for the lock of the JVM, and both threads end.
     *
     * <p>The system property {@code jmc.test.enumSeed} sets the seed. Only the first execution in
     * the JVM initialises the enum, so another seed needs another JVM.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void enumThatWorksInTwoThreads(String strategy) throws JmcCheckerException {
        long seed = Long.getLong("jmc.test.enumSeed", StaticChecks.SEED);
        assertEquals(
                List.of(2),
                observe(
                        strategy,
                        seed,
                        1,
                        () -> EnumInitialiserPrograms.enumThatWorks(strategy)),
                "seed " + seed);
    }

    /**
     * As the test before, but the first 19 executions do the work without the enum, and the 20th
     * is the first to use it. The strategy pct changes priorities at steps that it draws from the
     * length of earlier executions, so not in the first one.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    @Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void enumFirstUsedInALaterIteration(String strategy) throws JmcCheckerException {
        long seed = Long.getLong("jmc.test.enumSeed", StaticChecks.SEED);
        int iterations = 25;
        int[] execution = {0};
        List<Integer> seen =
                observe(
                        strategy,
                        seed,
                        iterations,
                        () -> {
                            execution[0]++;
                            return EnumInitialiserPrograms.worksInTwoThreads(
                                    strategy, execution[0] >= 20);
                        });
        assertEquals(Collections.nCopies(iterations, 2), seen, "seed " + seed);
    }

    /** Trust refuses the first event of the method. In Java both threads end. */
    @Test
    void enumThatWorksInTwoThreadsIsRefusedUnderTrust() {
        assertRefused(
                "trust",
                () -> EnumInitialiserPrograms.enumThatWorks("trust"),
                EnumInitialiserPrograms.WorksTrust.class.getName() + REPORTS);
    }

    /** Two threads use an enum whose initialiser uses nothing of the program. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void quietEnumInTwoThreads(String strategy) throws JmcCheckerException {
        assertRacyCheckInitial(
                strategy, 2, () -> EnumInitialiserPrograms.quietEnum(strategy), strategy);
    }

    /**
     * As the test before, under trust: the initialiser reports no event. The threads write to
     * different objects, so there is one execution up to equivalence.
     */
    @Test
    void quietEnumInTwoThreadsUnderTrust() throws JmcCheckerException {
        assertEquals(Map.of(2, 1), explored(() -> EnumInitialiserPrograms.quietEnum("trust")));
    }

    /** Main uses an enum before there is a thread; its constructor calls a long method. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void enumThatWorksInMain(String strategy) throws JmcCheckerException {
        assertRacyCheckInitial(
                strategy,
                20,
                () -> EnumInitialiserPrograms.enumThatWorksInMain(strategy),
                strategy);
    }

    /** Trust refuses it with one task as well. Java gives 20 in every execution. */
    @Test
    void enumThatWorksInMainIsRefusedUnderTrust() {
        assertRefused(
                "trust",
                () -> EnumInitialiserPrograms.enumThatWorksInMain("trust"),
                EnumInitialiserPrograms.WorksInMainTrust.class.getName() + REPORTS);
    }

    /**
     * Trust explores a program in which main does some work, and refuses the same program if the
     * constructor of an enum does the work: its events would be missing from every execution but
     * the first. In Java both programs have the results 21 and 22.
     */
    @Test
    void workIsRefusedInAnEnumOnly() throws JmcCheckerException {
        assertEquals(
                Set.of(21, 22), explored(EnumInitialiserPrograms::worksAndRaces).keySet());
        assertRefused(
                "trust",
                EnumInitialiserPrograms::worksInEnumAndRaces,
                EnumInitialiserPrograms.WorksInMainExplored.class.getName() + REPORTS);
    }

    /** Main uses an enum before there is a thread; its initialiser uses nothing. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void quietEnumInMain(String strategy) throws JmcCheckerException {
        assertRacyCheckInitial(
                strategy, 0, () -> EnumInitialiserPrograms.quietEnumInMain(strategy), strategy);
    }

    /**
     * A check ends for its number of events while main is inside the initialiser of an enum. The
     * next check on the same thread is not inside of it: it can use a class with static state.
     */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void checkThatEndsInsideAnInitialiserLeavesNoTrace(String strategy)
            throws JmcCheckerException {
        assertFalse(
                StaticChecks.isComplete(
                        strategy,
                        1,
                        10,
                        () -> EnumInitialiserPrograms.longEnumInMain(strategy)),
                "the check ends within ten events");
        assertRacyCheckInitial(strategy, 1, EnumInitialiserPrograms::usesTarget, strategy);
    }

    /**
     * Outside a check the enum may use a class with static state: the JVM runs both once. This
     * class and the enum report no events, so the test needs no check before it.
     */
    @Test
    void enumThatWritesOutsideACheck() {
        assertEquals(0, EnumInitialiserPrograms.WritesOutside.ONE.ordinal());
        assertEquals(6, EnumInitialiserPrograms.OutsideTarget.x);
    }

    /**
     * Outside a check a class with an initialiser that no check has run cannot be used, by the
     * initialiser of an enum or otherwise, and the message gives that reason.
     */
    @Test
    void enumThatInitialisesAClassOutsideACheck() {
        ExceptionInInitializerError thrown =
                assertThrows(
                        ExceptionInInitializerError.class,
                        EnumInitialiserPrograms::initialisesOutside);
        assertEquals(JmcUnsupportedFeatureException.class, thrown.getCause().getClass());
        String message = thrown.getCause().getMessage();
        assertTrue(message.contains("outside a check"), message);
        assertTrue(
                message.contains(EnumInitialiserPrograms.OutsideInitialiser.class.getName()),
                message);
    }
}
