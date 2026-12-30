package org.mpi_sws.jmc.test.outsidemain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledForJreRange;
import org.junit.jupiter.api.condition.JRE;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/** A check does not pass while a thread that JMC does not control can still call the program. */
@JmcIgnoreInstrumentation
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LatePlainTest {

    private static final String[] STRATEGIES = {"random", "trust"};

    private static void check(String strategy, JmcFunctionalTestTarget.Target program) throws JmcCheckerException {
        assertEquals(
                1,
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .numIterations(1)
                                        .seed(1L)
                                        .reportPath("build/test-results/jmc-report")
                                        .build())
                        .check(new JmcFunctionalTestTarget("late", program))
                        .getTotalIterations());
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
        "hands its work over, true"
    })
    void aThreadThatCanStillCallIsRefused(String how, boolean before) throws Exception {
        refused(how, before, "still runs at the end of the check");
    }

    @ParameterizedTest
    @CsvSource({"virtual sleeps, false", "virtual sleeps, true", "virtual computes, false", "virtual accepts, true",
        "virtual waits for a process, true"})
    @EnabledForJreRange(min = JRE.JAVA_21)
    void aVirtualThreadThatCanStillCallIsRefused(String how, boolean before) throws Exception {
        // From Java 25 on, or so, a thread of the carriers' pool waits for the time of a sleeping one.
        refused(how, before, "still runs at the end of the check (" + (how.endsWith("sleeps") ? "" : "virtual thread "));
    }

    /** The dump of the threads is then not clear. */
    @Test
    @EnabledForJreRange(min = JRE.JAVA_21)
    void aVirtualThreadThatCannotBeExcludedIsRefused() throws Exception {
        refused("virtual with a line break in its name", true, "a virtual thread cannot be excluded");
    }

    @Test
    @EnabledForJreRange(min = JRE.JAVA_21)
    void aCheckCanRunOnAVirtualThread() throws Exception {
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
    @EnabledForJreRange(min = JRE.JAVA_21)
    void aVirtualThreadAtRestIsNoReason() throws Exception {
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
