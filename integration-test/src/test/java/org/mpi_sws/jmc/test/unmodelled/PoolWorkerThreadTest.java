package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/**
 * A subclass of {@link ForkJoinWorkerThread} stays a {@link Thread} that JMC does not control, while the
 * agent writes its own class for {@code Thread} into the program. The program must load, and the
 * check ends with "not supported" and the name where the program makes such a thread.
 */
@JmcIgnoreInstrumentation
@Timeout(120)
public class PoolWorkerThreadTest {

    private static final String[] STRATEGIES = {"random", "pct", "trust"};

    /** What the check says where the program calls the constructor of the superclass. */
    private static final String REFUSAL =
            "not supported: new java.util.concurrent.ForkJoinWorkerThread(ForkJoinPool)";

    private interface Program {
        void run() throws Exception;
    }

    /** Made outside the check, because the program must not make one. */
    private ForkJoinPool pool;

    @BeforeEach
    void makeThePool() {
        pool = new ForkJoinPool(1);
    }

    @AfterEach
    void endThePool() {
        pool.shutdownNow();
    }

    private static void check(String strategy, Program program) throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(50)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/jmc-report")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "pool-worker",
                                () -> {
                                    try {
                                        program.run();
                                    } catch (RuntimeException e) {
                                        throw e;
                                    } catch (Exception e) {
                                        throw new IllegalStateException(e);
                                    }
                                }));
    }

    private static void refusedAtItsCreation(Program program) {
        for (String strategy : STRATEGIES) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class, () -> check(strategy, program), strategy);
            assertEquals(REFUSAL, e.getMessage(), strategy);
            assertEquals(JmcUnsupportedFeatureException.class, e.getCause().getClass(), strategy);
        }
    }

    @Test
    void argumentBeforeALong() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.Argument.run(pool));
    }

    @Test
    void argumentsBetweenOthers() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.ArgumentsBetween.run(pool));
    }

    @Test
    void receiver() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.Receiver.run(pool));
    }

    @Test
    void receiverOfJoin() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.Joined.run(pool));
    }

    @Test
    void storedInAnInstanceField() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.InstanceField.run(pool));
    }

    @Test
    void storedInAStaticField() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.StaticField.run(pool));
    }

    @Test
    void returned() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.Returned.run(pool));
    }

    @Test
    void capturedByALambda() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.Captured.run(pool));
    }

    @Test
    void capturedByAMethodReference() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.CapturedByReference.run(pool));
    }

    @Test
    void passesItselfOn() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.PassesItself.run(pool));
    }

    @Test
    void madeInOneOfTwoBranches() {
        refusedAtItsCreation(() -> PoolWorkerThreadPrograms.OneOfTwo.run(pool, true));
    }

    /** The class is verified as a whole, so it must load also if no such thread is made. */
    @Test
    void neverMade() throws Exception {
        for (String strategy : STRATEGIES) {
            check(strategy, () -> PoolWorkerThreadPrograms.NeverMade.run(pool, false));
        }
    }

    /** There is no creation to refuse in the check, so the use is refused. */
    @Test
    void madeBeforeTheCheck() {
        ForkJoinWorkerThread made = new PoolWorkerThreadPrograms.Worker(pool);
        for (String strategy : STRATEGIES) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () -> check(strategy, () -> PoolWorkerThreadPrograms.MadeBefore.run(made)),
                            strategy);
            assertTrue(e.getMessage().startsWith("not supported: "), strategy + ": " + e.getMessage());
            assertEquals(JmcUnsupportedFeatureException.class, e.getCause().getClass(), strategy);
        }
    }
}
