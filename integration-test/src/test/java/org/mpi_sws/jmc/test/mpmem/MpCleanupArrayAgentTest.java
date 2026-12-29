package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The {@code mp-state} strategy on programs in which the {@code finally} block of a daemon that main's final request
 * has ended writes an element of an array or updates an atomic object. The agent reports accesses to array elements,
 * and updates of atomic objects as such, only with its option {@code readValues}, so this class runs in the task {@code
 * testReadValues}.
 */
public class MpCleanupArrayAgentTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report-cleanup-array";

    /** Without the option no access to an array is reported, and these tests would say nothing. */
    @BeforeEach
    void needsReadValues() {
        assertEquals("true", System.getProperty("jmc.agent.readValues"), "this class needs the agent's readValues");
    }

    private static JmcModelCheckerReport check(String name, Runnable program) throws JmcCheckerException {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-state").numIterations(100)
                .seed(1L).reportPath(REPORT_PATH).build()).check(new JmcFunctionalTestTarget(name, program::run));
    }

    /** Main reads the element that the {@code finally} block has set: refused. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void element_writtenByCleanup_isRefused() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("cleanup-array", () -> {
            boolean[] done = new boolean[1];
            MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
                try {
                    Channel.recv(CommunicationModel.P2P);
                } finally {
                    done[0] = true;
                }
            }));
            assertTrue(done[0], "daemon not done");
        }));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("which process 2 wrote after the check had ended it"), why);
    }

    /** The daemon sets the element after its receive: main's assertion fails. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void element_writtenAfterTheReceive_mainFails() {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("no-cleanup-array", () -> {
            boolean[] done = new boolean[1];
            MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
                Channel.recv(CommunicationModel.P2P);
                done[0] = true;
            }));
            assertTrue(done[0], "daemon not done");
        }));
        assertTrue(String.valueOf(e.getMessage()).contains("daemon not done"), e.getMessage());
    }

    /** Main reads another element of the array than the {@code finally} block has set: one execution, no error. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void otherElement_passes() throws Exception {
        JmcModelCheckerReport r = check("cleanup-other-element", () -> {
            boolean[] done = new boolean[2];
            MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
                try {
                    Channel.recv(CommunicationModel.P2P);
                } finally {
                    done[0] = true;
                }
            }));
            assertTrue(!done[1], "nobody has set this element");
        });
        assertEquals(1, r.getTotalIterations());
    }

    /** A daemon that waits for ever and then runs {@code cleanup}; after {@code runMain} main does {@code after}. */
    private static void program(Runnable cleanup, Runnable after) {
        MpProcess.runMain(() -> MpProcess.spawnDaemon(() -> {
            try {
                Channel.recv(CommunicationModel.P2P);
            } finally {
                cleanup.run();
            }
        }));
        after.run();
    }

    private static void refused(String name, Runnable program) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(name, program));
        String why = String.valueOf(e.getMessage());
        assertTrue(why.contains("which process 2 wrote after the check had ended it"), why);
    }

    /** The {@code finally} block increments an atomic counter, one action that reads and writes: refused. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void atomicIncrementByCleanup_isRefused() {
        refused("cleanup-increment", () -> {
            AtomicInteger n = new AtomicInteger();
            program(n::incrementAndGet, () -> assertEquals(1, n.get()));
        });
    }

    /**
     * The {@code finally} block compares and sets, and the comparison fails. Whether such an operation writes is not
     * known to the strategy, which takes it for a write: refused, the documented safe side.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void failedCompareAndSetByCleanup_isRefused() {
        refused("cleanup-compare-and-set", () -> {
            AtomicBoolean flag = new AtomicBoolean();
            program(() -> flag.compareAndSet(true, false), () -> assertTrue(!flag.get(), "nobody has set the flag"));
        });
    }

    /** A class that fills an array when it is initialised. */
    private static final class Table {
        static int[] numbers = {1, 2};
    }

    /** The {@code finally} block is the first code to use the class; main reads the array: the check passes. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    public void arrayOfInitialiserFirstUsedByCleanup_passes() throws Exception {
        JmcModelCheckerReport r = check("cleanup-initialises-array", () -> program(
                () -> assertEquals(2, Table.numbers[1]), () -> assertEquals(2, Table.numbers[1])));
        assertEquals(1, r.getTotalIterations());
    }
}
