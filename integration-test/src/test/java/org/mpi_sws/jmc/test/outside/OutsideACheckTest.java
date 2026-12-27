package org.mpi_sws.jmc.test.outside;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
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
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/** Instrumented code runs as plain Java before, between and after checks. */
@JmcIgnoreInstrumentation
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class OutsideACheckTest {

    private static JmcModelCheckerReport check(String strategy) throws Exception {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType(strategy)
                                .numIterations(20)
                                .build())
                .check(new JmcFunctionalTestTarget("outside", OutsidePrograms::twoThreads));
    }

    /** The first test of the class, so there has been no check in this JVM if the class runs alone. */
    @Test
    @Order(1)
    void beforeTheFirstCheck() throws Exception {
        assertEquals(3, OutsidePrograms.early());
        oneThread();
        refusals();
        excludes();
    }

    @ParameterizedTest
    @Order(2)
    @ValueSource(strings = {"random", "pct", "trust"})
    void afterACheck(String strategy) throws Exception {
        int executions = check(strategy).getTotalIterations();
        assertEquals(4, OutsidePrograms.late());
        oneThread();
        refusals();
        excludes();
        assertEquals(executions, check(strategy).getTotalIterations());
        assertEquals(5, OutsidePrograms.between());
        oneThread();
    }

    private static void oneThread() throws InterruptedException {
        assertEquals("7 2 true true false true false", OutsidePrograms.oneThread());
        assertEquals(1, OutsidePrograms.unmodelled());
        assertTrue(OutsidePrograms.poolWithoutATask());
        assertThrows(IllegalMonitorStateException.class, OutsidePrograms::unlockWithoutLock);
        assertThrows(IllegalMonitorStateException.class, OutsidePrograms::notifyWithoutMonitor);
    }

    private static void refusals() {
        refused("a new thread or a task of a thread pool", OutsidePrograms::newThread);
        refused("a new thread or a task of a thread pool", OutsidePrograms::pool);
        refused("java.lang.Object.wait()", OutsidePrograms::waits);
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
                        counter -> counter.add(20_000));
        for (Consumer<OutsidePrograms.Counter> program : programs) {
            OutsidePrograms.Counter counter = new OutsidePrograms.Counter();
            List<Thread> threads = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                Thread thread = new Thread(() -> program.accept(counter));
                threads.add(thread);
                thread.start();
            }
            for (Thread thread : threads) {
                thread.join();
            }
            assertEquals(80_000, counter.count + counter.added());
        }
    }
}
