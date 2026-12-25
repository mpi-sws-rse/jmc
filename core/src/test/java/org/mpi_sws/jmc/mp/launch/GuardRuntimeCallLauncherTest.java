package org.mpi_sws.jmc.mp.launch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A runtime call inside a receive guard, under {@code must}, through the launcher in a fresh JVM (program
 * {@code GuardRuntimeCalls}). The guard first runs inside a scheduling step, on the thread of the task that called
 * the scheduler, while there is no current task: every call that needs the current task throws {@code
 * HaltExecutionException("No current task.")} before it raises an event, and {@code must} reports the throw as a
 * fault of the receiving process. A call that needs no current task (one-option {@code Nondet}) returns normally, and
 * a failed {@code JmcAssert.check}, failed assertions not being summarised, throws its {@code AssertionError} as the
 * guard fault. {@link RuntimeDefectLauncherTest} covers {@code MpProcess.self} and {@code Channel.send} in the same
 * way.
 */
class GuardRuntimeCallLauncherTest {

    private static final String LAUNCHER = "org.mpi_sws.jmc.mp.cli.MpLauncher";
    private static final String PROGRAM = "org.mpi_sws.jmc.mp.fixtures.faults.GuardRuntimeCalls:";
    private static final String DIR = "build/guard-runtime-calls/";

    private static MpLauncherTest.Out run(String variant) throws Exception {
        Files.createDirectories(Path.of(DIR));
        return MpLauncherTest.launch(LAUNCHER, PROGRAM + variant, "must", "0", "1", DIR + "report-" + variant, "-",
                "20");
    }

    /** The run fails with the guard fault, whose cause is the missing current task. */
    private static void failsWithNoCurrentTask(String variant) throws Exception {
        MpLauncherTest.Out o = run(variant);
        assertEquals(1, o.exit(), o.text());
        assertTrue(o.text().contains("the receive guard of process"), o.text());
        assertTrue(o.text().contains("No current task."), o.text());
    }

    @Test
    void guardCallsRecv_must_noCurrentTask() throws Exception {
        failsWithNoCurrentTask("recv");
    }

    @Test
    void guardCallsTryRecv_must_noCurrentTask() throws Exception {
        failsWithNoCurrentTask("tryRecv");
    }

    @Test
    void guardCallsNondetOfTwo_must_noCurrentTask() throws Exception {
        failsWithNoCurrentTask("nondet");
    }

    @Test
    void guardCallsAssumeFalse_must_noCurrentTask() throws Exception {
        failsWithNoCurrentTask("assume");
    }

    @Test
    void guardSpawns_must_noCurrentTask() throws Exception {
        failsWithNoCurrentTask("spawn");
    }

    @Test
    void guardReadsAField_must_noCurrentTask() throws Exception {
        failsWithNoCurrentTask("access");
    }

    @Test
    void guardFailsACheck_mustNotSummarising_reportsTheAssertionError() throws Exception {
        MpLauncherTest.Out o = run("check");
        assertEquals(1, o.exit(), o.text());
        assertTrue(o.text().contains("the receive guard of process"), o.text());
        assertTrue(o.text().contains("guard check"), o.text());
    }

    /**
     * Describes a known difference from the runtime before the scheduling step ran on program threads, and pins the
     * current behaviour; it is to be changed when that difference is resolved. {@code MpProcess.runMain} in a guard
     * finds the process that called the scheduler site as the current process thread and refuses with an {@code
     * IllegalStateException}. Before, the step ran on a thread that was no process: {@code runMain} reset the daemon
     * count and ran its body inside the guard.
     */
    @Test
    void guardCallsRunMain_must_refusedAsAProcessThread() throws Exception {
        MpLauncherTest.Out o = run("runMain");
        assertEquals(1, o.exit(), o.text());
        assertTrue(o.text().contains("the receive guard of process"), o.text());
        assertTrue(o.text().contains("MpProcess.runMain is for the program's main task, not a process"), o.text());
    }

    @Test
    void guardCallsNondetOfOne_must_passes() throws Exception {
        MpLauncherTest.Out o = run("nondetOne");
        assertEquals(0, o.exit(), o.text());
    }
}
