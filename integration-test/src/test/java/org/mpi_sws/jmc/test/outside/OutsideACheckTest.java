package org.mpi_sws.jmc.test.outside;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutorService;
import java.util.function.Consumer;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcClassMetadata;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/** Instrumented code runs as plain Java before, between and after checks. */
@JmcIgnoreInstrumentation
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OutsideACheckTest {

    private static JmcModelCheckerReport check(String strategy) throws JmcCheckerException {
        return check(strategy, OutsidePrograms::twoThreads);
    }

    private static JmcModelCheckerReport check(
            String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(20)
                                .build())
                .check(new JmcFunctionalTestTarget("outside", program));
    }

    /**
     * An agent that manages static initialization refuses a class with an initializer that is used
     * outside a check before a check has used it.
     */
    private static void unlessStaticsAreManaged() {
        assumeFalse("on".equals(System.getProperty(JmcClassMetadata.MANAGED_STATICS_PROPERTY)));
    }

    /** The first test of the class, so there has been no check in this JVM if the class runs alone. */
    @Test
    @Order(1)
    void beforeTheFirstCheck() throws Exception {
        unlessStaticsAreManaged();
        assertEquals(3, OutsidePrograms.early());
        oneThread();
        refusals();
        excludes();
    }

    @ParameterizedTest
    @Order(2)
    @ValueSource(strings = {"random", "pct", "trust"})
    void afterACheck(String strategy) throws Exception {
        unlessStaticsAreManaged();
        int executions = check(strategy).getTotalIterations();
        assertEquals(4, OutsidePrograms.late());
        oneThread();
        refusals();
        excludes();
        assertEquals(executions, check(strategy).getTotalIterations());
        assertEquals(5, OutsidePrograms.between());
        oneThread();
    }

    /** Java would block the program's threads there. */
    @ParameterizedTest
    @Order(3)
    @ValueSource(strings = {"lock", "monitor", "vector"})
    void aCheckDoesNotStartWhileALockIsHeld(String held) throws Exception {
        for (String strategy : List.of("random", "trust")) {
            Runnable refused =
                    () -> {
                        String message =
                                assertThrows(JmcCheckerException.class, () -> check(strategy))
                                        .getMessage();
                        assertTrue(message.contains("holds a lock or a monitor"), message);
                        assertTrue(message.contains(Thread.currentThread().getName()), message);
                    };
            if (held.equals("vector")) {
                OutsidePrograms.insideAVector(refused);
            } else {
                OutsidePrograms.holding(held.equals("monitor"), refused);
            }
            check(strategy);
        }
    }

    /** That call can end a wait, so a deadlock after it is refused; it was not in the execution. */
    @Test
    @Order(4)
    void aShutdownBeforeTheCheckIsNoPartOfIt() throws Exception {
        for (String strategy : List.of("random", "pct")) {
            OutsidePrograms.shutdownNow();
            JmcModelCheckerReport report =
                    check(
                            strategy,
                            () -> {
                                try {
                                    OutsidePrograms.waitsForEver();
                                } catch (InterruptedException e) {
                                    throw new IllegalStateException(e);
                                }
                            });
            assertEquals(20, report.getBlockedIterations());
        }
    }

    /** The workers belong to the executions, so the same seed gives the same results. */
    @ParameterizedTest
    @Order(5)
    @ValueSource(booleans = {false, true})
    void aPoolFromOutside(boolean scheduled) throws Exception {
        List<List<Integer>> results = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            ExecutorService pool = OutsidePrograms.newPool(scheduled);
            List<Integer> seen = new ArrayList<>();
            new JmcModelChecker(
                            new JmcCheckerConfiguration.Builder()
                                    .strategyType("random")
                                    .numIterations(500)
                                    .seed(3L)
                                    .build())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "pool", () -> seen.add(OutsidePrograms.unfinishedTask(pool))));
            results.add(seen);
        }
        assertEquals(results.get(0), results.get(1));
        assertEquals(results.get(0), results.get(2));
        assertTrue(new HashSet<>(results.get(0)).size() > 1);
    }

    /** After a check under trust, which keeps the workers, a check under random still ends them. */
    @ParameterizedTest
    @Order(5)
    @ValueSource(booleans = {false, true})
    void aPoolFromOutsideInTwoChecks(boolean scheduled) throws Exception {
        ExecutorService pool = OutsidePrograms.newPool(scheduled);
        for (String strategy : List.of("trust", "random")) {
            Set<Integer> seen = new HashSet<>();
            check(strategy, () -> seen.add(OutsidePrograms.unfinishedTask(pool)));
            assertTrue(seen.size() > 1, strategy + " " + seen);
        }
    }

    /** A check can use a map that was made outside it. For the strategy jmt see the tests there. */
    @ParameterizedTest
    @Order(6)
    @ValueSource(booleans = {false, true})
    void aMapFromOutside(boolean sorted) throws Exception {
        unlessStaticsAreManaged();
        for (int i = 0; i < 2; i++) {
            ConcurrentMap<Integer, Integer> map = OutsidePrograms.newMap(sorted);
            assertEquals(2, OutsidePrograms.read(map));
            check("trust", () -> assertEquals(2, OutsidePrograms.read(map)));
            assertEquals(2, OutsidePrograms.read(map));
        }
    }

    private static void oneThread() throws InterruptedException {
        assertEquals("7 2 true true false true false", OutsidePrograms.oneThread());
        assertEquals(1, OutsidePrograms.unmodelled());
        assertTrue(OutsidePrograms.jmcRandom());
        assertTrue(OutsidePrograms.poolWithoutATask());
        assertFalse(OutsidePrograms.poolThatIsNotShutDown(false));
        assertFalse(OutsidePrograms.poolThatIsNotShutDown(true));
        assertEquals("1 2 0 1 0", OutsidePrograms.readWriteLock());
        assertTrue(OutsidePrograms.threadLocalRandom());
        assertEquals(2, OutsidePrograms.read(OutsidePrograms.newMap(false)));
        assertEquals(2, OutsidePrograms.read(OutsidePrograms.newMap(true)));
        assertThrows(
                IllegalMonitorStateException.class, OutsidePrograms::unlockWriteWithoutLock);
        assertThrows(IllegalMonitorStateException.class, OutsidePrograms::unlockReadOfAWriter);
        assertThrows(IllegalMonitorStateException.class, OutsidePrograms::unlockWithoutLock);
        assertThrows(IllegalMonitorStateException.class, OutsidePrograms::notifyWithoutMonitor);
    }

    private static void refusals() {
        refused("a new thread or a task of a thread pool", OutsidePrograms::newThread);
        refused("a new thread or a task of a thread pool", OutsidePrograms::pool);
        refused("java.lang.Object.wait()", OutsidePrograms::waits);
        refused(
                "java.util.concurrent.locks.Condition.await(long, TimeUnit)",
                OutsidePrograms::waitsWithATimeLimit);
    }

    private static void refused(String operation, Executable program) {
        String message = assertThrows(JmcUnsupportedFeatureException.class, program).getMessage();
        assertTrue(message.startsWith("not supported outside a check: " + operation), message);
    }

    /** Threads that JMC does not control share a lock and a monitor. */
    private static void excludes() throws Exception {
        List<Consumer<OutsidePrograms.Counter>> programs =
                List.of(
                        counter -> counter.lock(20_000),
                        counter -> counter.block(20_000),
                        counter -> counter.write(20_000),
                        counter -> counter.add(20_000));
        for (Consumer<OutsidePrograms.Counter> program : programs) {
            OutsidePrograms.Counter counter = new OutsidePrograms.Counter();
            inFourThreads(() -> program.accept(counter));
            assertEquals(80_000, counter.count + counter.added());
        }
        OutsidePrograms.VectorCounter counter = new OutsidePrograms.VectorCounter();
        inFourThreads(() -> counter.add(20_000));
        assertEquals(80_000, counter.count);
    }

    private static void inFourThreads(Runnable body) throws InterruptedException {
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            Thread thread = new Thread(body);
            threads.add(thread);
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
    }
}
