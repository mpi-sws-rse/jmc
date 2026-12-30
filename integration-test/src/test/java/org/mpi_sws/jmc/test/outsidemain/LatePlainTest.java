package org.mpi_sws.jmc.test.outsidemain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/** A check does not pass while a thread that JMC does not control can still call the program. */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LatePlainTest {

    private static final String[] STRATEGIES = {"random", "trust"};

    /** The names that hold outside the test. JUnit makes an object for each test. */
    private final String vouched = System.getProperty("jmc.threads.vouched");

    private void restoreVouched() {
        if (vouched == null) {
            System.clearProperty("jmc.threads.vouched");
        } else {
            System.setProperty("jmc.threads.vouched", vouched);
        }
    }

    /** Not a condition on the test: it would then never start, and a run of it alone would find no test. */
    private static void assumeVirtualThreads() {
        assumeTrue(Runtime.version().feature() >= 21, "virtual threads need Java 21");
    }

    /**
     * The library's class is there before a check. With managed static fields the agent has a call in the static
     * initializer of this class too, and on a thread that JMC does not control the check would refuse that one first.
     */
    @BeforeAll
    static void loadTheLibrary() {
        PlainLocks.sleep(0);
    }

    private static void check(String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        assertEquals(1, reportOf(strategy, program).getTotalIterations());
    }

    private static JmcModelCheckerReport reportOf(String strategy, JmcFunctionalTestTarget.Target program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .numIterations(1)
                                        .seed(1L)
                                        .reportPath("build/test-results/jmc-report")
                                        .build())
                        .check(new JmcFunctionalTestTarget("late", program));
    }

    @AfterEach
    void close() throws Exception {
        LateLibrary.close();
    }

    private static void refused(String how, boolean before, String text) throws Exception {
        for (String strategy : STRATEGIES) {
            if (before) {
                LateLibrary.use(how, LatePlainPrograms::write);
            }
            JmcFunctionalTestTarget.Target program =
                    before ? LatePlainPrograms::runWithout : () -> LatePlainPrograms.run(how);
            String message = assertThrows(JmcCheckerException.class, () -> check(strategy, program)).getMessage();
            assertTrue(message.contains(text), strategy + ": " + message);
            if (how.equals("calls soon")) {
                assertTrue(LateLibrary.hasCalledAfterTheEnd(), strategy);
            }
            LateLibrary.close();
        }
    }

    /** The call comes after the last execution, while the check still looks. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aCallShortlyAfterTheEndIsRefused(boolean before) throws Exception {
        refused("calls soon", before, "not supported: code of the program on a thread that JMC does not control");
    }

    /** The call would come after the check; an older thread counts as well. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aThreadThatWouldCallLaterIsRefused(boolean before) throws Exception {
        refused("calls late", before, "still runs at the end of the check (java.lang.Thread \"library\" in org.mpi_sws.jmc.test.");
    }

    @ParameterizedTest
    @CsvSource({
        "timer, false",
        "timer, true",
        "server, false",
        "server, true",
        "waits for a process, false",
        "waits for a process, true",
        "waits for the collector, true",
        "sleeps in a call of JUnit, false",
        "sleeps in a call of JUnit, true",
        "hands its work over, false",
        "hands its work over, true",
        "wake each other, false",
        "wake each other, true",
        "waits for a file, false",
        "waits for a file, true",
        "a process lives, false",
        "a process lives, true",
        "waits for the action of a process that is no child, true",
        "action for the end of a process that is no child, false",
        "action for the end of a process that is no child, true",
        "goes on after the time limit of JUnit, false",
        "goes on after the time limit of JUnit, true",
        "a finalizer runs, false",
        "a finalizer runs, true"
    })
    void aThreadThatCanStillCallIsRefused(String how, boolean before) throws Exception {
        refused(how, before, "still runs at the end of the check");
    }

    @ParameterizedTest
    @CsvSource({"virtual sleeps, false", "virtual sleeps, true", "virtual computes, false", "virtual accepts, true",
        "virtual waits for a process, true"})
    void aVirtualThreadThatCanStillCallIsRefused(String how, boolean before) throws Exception {
        assumeVirtualThreads();
        // From Java 25 on, or so, a thread of the carriers' pool waits for the time of a sleeping one.
        // A process is met before the virtual thread that waits for it.
        String thread = how.endsWith("process") ? "a process that " : how.endsWith("sleeps") ? "" : "virtual thread ";
        refused(how, before, "still runs at the end of the check (" + thread);
    }

    /** The user vouches for threads by name; the result says that this was used, and for which. */
    @ParameterizedTest
    @CsvSource({"library", "lib*", "'other, library'"})
    void aThreadThatTheUserVouchesForIsALimitOfTheResult(String names) throws Exception {
        System.setProperty("jmc.threads.vouched", names);
        try {
            LateLibrary.use("calls late", LatePlainPrograms::write);
            List<String> limits = reportOf("random", LatePlainPrograms::runWithout).getLimits();
            assertEquals(1, limits.size(), limits.toString());
            // Whether the class of a lambda is in the stack depends on the version of Java.
            assertTrue(
                    limits.get(0)
                            .matches(
                                    "a thread that JMC does not control could still run at the end of the check"
                                            + " \\(java\\.lang\\.Thread \"library\" in"
                                            + " org\\.mpi_sws\\.jmc\\.test\\.outsidemain\\.LateLibrary[^ ]*\\); the system"
                                            + " property jmc\\.threads\\.vouched says that this does not matter"),
                    limits.toString());
            LateLibrary.close();
            // Not used, so no limit.
            assertEquals(List.of(), reportOf("random", LatePlainPrograms::runWithout).getLimits());
        } finally {
            restoreVouched();
        }
    }

    /** The JDK's timer for virtual threads still waits for the time that is of no use any more. */
    @Test
    void aVirtualThreadThatHasEndedPasses() throws Exception {
        assumeVirtualThreads();
        passes("virtual has waited with a time limit", true);
    }

    /** The one waits in one look and runs in the next. */
    @Test
    void aThreadThatTheUserVouchesForCanWaitNowAndThen() throws Exception {
        System.setProperty("jmc.threads.vouched", "library");
        try {
            passes("wake each other", true);
        } finally {
            restoreVouched();
        }
    }

    /** The threads that carry the virtual ones are workers of a ForkJoinPool; the virtual thread has a name of its own. */
    @Test
    void theCarrierOfAVirtualThreadCannotBeVouchedFor() throws Exception {
        assumeVirtualThreads();
        System.setProperty("jmc.threads.vouched", "ForkJoinPool-*");
        try {
            refused("virtual computes", true, "still runs at the end of the check (virtual thread ");
        } finally {
            restoreVouched();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "other", "libraries", "librar", "*", ","})
    void aThreadThatTheUserDoesNotNameIsRefused(String names) throws Exception {
        System.setProperty("jmc.threads.vouched", names);
        try {
            refused("calls late", true, "still runs at the end of the check (java.lang.Thread \"library\"");
        } finally {
            restoreVouched();
        }
    }

    /** The dump of the threads is then not clear. */
    @Test
    void aVirtualThreadThatCannotBeExcludedIsRefused() throws Exception {
        assumeVirtualThreads();
        refused("virtual with a line break in its name", true, "a virtual thread cannot be excluded");
    }

    @Test
    void aCheckCanRunOnAVirtualThread() throws Exception {
        assumeVirtualThreads();
        Throwable[] failure = new Throwable[1];
        Thread t =
                (Thread)
                        Thread.class
                                .getMethod("startVirtualThread", Runnable.class)
                                .invoke(
                                        null,
                                        (Runnable)
                                                () -> {
                                                    try {
                                                        check("random", LatePlainPrograms::runWithout);
                                                    } catch (Throwable e) {
                                                        failure[0] = e;
                                                    }
                                                });
        t.join();
        assertNull(failure[0]);
    }

    /** Waits with a time limit, again and again. */
    private static void poll(CountDownLatch latch) {
        try {
            while (!latch.await(50, TimeUnit.MILLISECONDS)) {
                Thread.onSpinWait();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** A thread of JMC, or of a tool that runs a check on another thread and waits for it with a time limit. */
    @Test
    void aThreadOfJmcIsNoReason() throws Exception {
        CountDownLatch ends = new CountDownLatch(1);
        CountDownLatch marked = new CountDownLatch(1);
        CountDownLatch unmark = new CountDownLatch(1);
        CountDownLatch unmarked = new CountDownLatch(1);
        Thread own = JmcRefusal.ownThread(new Thread(() -> poll(ends), "own"));
        Thread supervisor =
                new Thread(
                        () -> {
                            try (JmcRefusal.Supervision s = JmcRefusal.supervise()) {
                                try (JmcRefusal.Supervision nested = JmcRefusal.supervise()) {
                                    marked.countDown();
                                }
                                poll(unmark);
                            }
                            unmarked.countDown();
                            poll(ends);
                        },
                        "supervisor");
        own.start();
        supervisor.start();
        marked.await();
        check("random", LatePlainPrograms::runWithout);
        unmark.countDown();
        unmarked.await();
        String message =
                assertThrows(JmcCheckerException.class, () -> check("random", LatePlainPrograms::runWithout))
                        .getMessage();
        assertTrue(message.contains("\"supervisor\""), message);
        ends.countDown();
        supervisor.join();
        own.join();
    }

    @Test
    void aVirtualThreadAtRestIsNoReason() throws Exception {
        assumeVirtualThreads();
        passes("virtual waits", false);
        passes("virtual waits", true);
    }

    /** Only another thread can make these go on. */
    @ParameterizedTest
    @ValueSource(strings = {"idle worker", "idle worker with a limit", "common pool", "waits", "timer of Surefire"})
    void aThreadAtRestIsNoReason(String how) throws Exception {
        passes(how, false);
        passes(how, true);
    }

    private static void passes(String how, boolean before) throws Exception {
        for (String strategy : STRATEGIES) {
            if (before) {
                LateLibrary.use(how, LatePlainPrograms::write);
            }
            check(strategy, before ? LatePlainPrograms::runWithout : () -> LatePlainPrograms.run(how));
            LateLibrary.close();
        }
    }
}
