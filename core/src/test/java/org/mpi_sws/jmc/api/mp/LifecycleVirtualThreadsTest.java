package org.mpi_sws.jmc.api.mp;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.cutoff.LifecycleHarnessTest;
import org.mpi_sws.jmc.mp.cutoff.LifecycleJvm;

import java.util.ArrayList;
import java.util.List;

/**
 * The lifecycle cases with process bodies on virtual threads (DESIGN-A.md 10.4 R11). In this package because the task
 * {@code testVirtualThreads} (with {@code -Pjdk21=...}) runs only {@code api.mp}; it sets the property that the child
 * JVMs inherit. All cases are run, except those of {@code bound/}, which have no process. Under the task {@code test}
 * every method is skipped. Expected results: the same as on platform threads, since no rule of 4.5 depends on the
 * kind of the thread.
 */
class LifecycleVirtualThreadsTest {

    private static void expect(String... prefixes) throws Exception {
        assumeTrue(Boolean.getBoolean(MpThread.VIRTUAL_THREADS_PROPERTY), "not a run with virtual threads");
        assertTrue(MpThread.virtualThreads(), "the flag selects virtual threads");
        List<String> names = new ArrayList<>();
        for (String p : prefixes) {
            List<String> found = LifecycleJvm.names(p);
            assertTrue(!found.isEmpty(), "no case " + p);
            names.addAll(found);
        }
        LifecycleJvm.expectNamed(names);
    }

    @Test
    void virtual_normalAndGenuine() throws Exception {
        expect("normal/", "genuine/");
    }

    @Test
    void virtual_kindsControlTraces() throws Exception {
        expect("kinds/", "control/", "trace/");
    }

    @Test
    void virtual_hostile() throws Exception {
        expect("hostile/THROWS/", "hostile/NULL/", "hostile/SENDS/");
    }

    @Test
    void virtual_hostileLoops() throws Exception {
        expect("hostile/LOOPS/");
    }

    @Test
    void virtual_hostileDebugLog() throws Exception {
        expect("hostile/THROWS-debug-", "hostile/LOOPS-debug-");
    }

    @Test
    void virtual_formatting() throws Exception {
        expect("format/");
    }

    @Test
    void virtual_linkage() throws Exception {
        expect("linkage/");
    }

    @Test
    void virtual_insideAndOutside() throws Exception {
        expect("inside/", "outside/", "shapes/");
    }

    @Test
    void virtual_brokenWaits() throws Exception {
        expect("wait/");
    }

    @Test
    void virtual_callersAndDirectEntry() throws Exception {
        expect("caller/", "self/", "direct/", "refused/");
    }

    @Test
    void virtual_faults() throws Exception {
        expect("fault/");
    }

    @Test
    void virtual_answersAndGuards() throws Exception {
        expect("answer/", "guard/");
    }

    @Test
    void virtual_initialiser() throws Exception {
        expect("init/");
    }

    @Test
    void virtual_main() throws Exception {
        expect("main/");
    }

    @Test
    void virtual_marksAndInterruptFlag() throws Exception {
        expect("marks/", "flag/");
    }

    @Test
    void virtual_historyAndDrain() throws Exception {
        expect("history/", "drain/");
    }

    @Test
    void virtual_timeOnceAndEndings() throws Exception {
        expect("time/", "once/", "ending/", "exhaustion/");
    }

    @Test
    void virtual_closureAndRaces() throws Exception {
        expect("closure/", "race/");
    }

    @Test
    void virtual_manyIterations() throws Exception {
        expect("many/");
    }

    // The harness under a strategy of the test, each case in a JVM of its own: one method for each site, as on
    // platform threads.

    private interface Harness {
        void run(LifecycleHarnessTest t) throws Exception;
    }

    private static void harness(Harness test) throws Exception {
        assumeTrue(Boolean.getBoolean(MpThread.VIRTUAL_THREADS_PROPERTY), "not a run with virtual threads");
        assertTrue(MpThread.virtualThreads(), "the flag selects virtual threads");
        test.run(new LifecycleHarnessTest());
    }

    @Test
    void virtual_harness_startThrows() throws Exception {
        harness(LifecycleHarnessTest::startThrows_bodyNotEntered);
    }

    @Test
    void virtual_harness_finishThrows() throws Exception {
        harness(LifecycleHarnessTest::finishThrows_isAFaultOfTheHarness);
    }

    @Test
    void virtual_harness_firstConfirmationFails() throws Exception {
        harness(LifecycleHarnessTest::firstConfirmationFails_bodyNotEntered);
    }

    @Test
    void virtual_harness_sendThrows() throws Exception {
        harness(LifecycleHarnessTest::sendThrows_endIsTool);
    }

    @Test
    void virtual_harness_receiveThrows() throws Exception {
        harness(LifecycleHarnessTest::receiveThrows_endIsTool);
    }

    @Test
    void virtual_harness_choiceThrows() throws Exception {
        harness(LifecycleHarnessTest::choiceThrows_endIsTool);
    }

    @Test
    void virtual_harness_normalReturn() throws Exception {
        harness(LifecycleHarnessTest::normalReturn_finishWithNull);
    }

    @Test
    void virtual_harness_assertion() throws Exception {
        harness(LifecycleHarnessTest::assertion_isHandedOverUntouched);
    }
}
