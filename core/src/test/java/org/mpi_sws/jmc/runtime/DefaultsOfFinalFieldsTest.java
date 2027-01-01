package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

/**
 * When a check is incomplete because a constructor can hand out its object after a write of a final field. The classes
 * here are not instrumented, so they make the calls that the agent adds.
 */
@Timeout(60)
class DefaultsOfFinalFieldsTest {

    private static final int NOTHING = 0;
    private static final int A_CONSTRUCTOR = 1;
    private static final int ONE_THAT_STARTS_A_THREAD = 2;

    /** What the static initializer does when JMC runs it again. Other tests of the JVM find that it does nothing. */
    private static volatile int initializer = NOTHING;

    private static JmcThread started;

    /** A class whose static initializer the JVM has run before. */
    static final class Registered {

        /** What the agent adds: the runtime calls it at the start of each execution. */
        static void $staticInitExplicit() {
            if (initializer != NOTHING) {
                constructor(initializer == ONE_THAT_STARTS_A_THREAD);
            }
        }
    }

    /** As instrumented code of a constructor that writes a final field and hands out its object. */
    private static void constructor(boolean startsAThread) {
        JmcRuntimeUtils.handsOutBeforeItsEnd("Named");
        if (startsAThread) {
            started = new JmcThread(() -> {});
            started.start();
        }
    }

    private static void joinTheThread() {
        try {
            started.join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @TempDir Path reports;

    private String incomplete(boolean misses, Runnable program) throws JmcCheckerException {
        JmcRuntimeUtils.registerStaticInitializedClass(Registered.class);
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("random")
                                .strategyConstructor(
                                        c ->
                                                new RandomSchedulingStrategy(1L, reports.toString()) {
                                                    @Override
                                                    public boolean missesDefaultsOfFinalFields() {
                                                        return misses;
                                                    }
                                                })
                                .numIterations(2)
                                .reportPath(reports.toString())
                                .build())
                .check(new JmcFunctionalTestTarget("final-fields", program::run))
                .getIncomplete();
    }

    @AfterEach
    void nothing() {
        initializer = NOTHING;
    }

    @Test
    void aConstructorOfTheProgramIsNamed() throws JmcCheckerException {
        String incomplete = incomplete(true, () -> constructor(false));
        assertNotNull(incomplete);
        assertTrue(incomplete.startsWith("the constructor of Named writes a final field"), incomplete);
    }

    @Test
    void aStrategyThatMissesNothingNamesNothing() throws JmcCheckerException {
        assertNull(incomplete(false, () -> constructor(false)));
    }

    /** Every thread of the program starts later. */
    @Test
    void anInitializerThatRunsAgainIsNotNamed() throws JmcCheckerException {
        initializer = A_CONSTRUCTOR;
        assertNull(incomplete(true, () -> {}));
    }

    /** The thread can get the object by a race. */
    @Test
    void anInitializerThatRunsAgainAndStartsAThreadIsNamed() throws JmcCheckerException {
        initializer = ONE_THAT_STARTS_A_THREAD;
        String incomplete = incomplete(true, DefaultsOfFinalFieldsTest::joinTheThread);
        assertNotNull(incomplete);
        assertTrue(incomplete.startsWith("the constructor of Named writes a final field"), incomplete);
        // Nothing is kept for the next check.
        initializer = NOTHING;
        assertNull(incomplete(true, () -> {}));
    }
}
