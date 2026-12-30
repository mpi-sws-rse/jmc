package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.util.concurrent.JmcExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.JmcRefusal;

/** A check does not begin while another one runs in the JVM, also if nobody waits for that one any more. */
@Timeout(120)
class OneCheckTest {

    @TempDir Path reports;

    private JmcModelChecker checker() throws JmcCheckerException {
        return new JmcModelChecker(
                new JmcCheckerConfiguration.Builder()
                        .strategyType("random")
                        .seed(1L)
                        .numIterations(3)
                        .reportPath(reports.toString())
                        .build());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertRefused(JmcCheckerException e, String thread) {
        assertTrue(
                e.getMessage()
                        .startsWith(
                                "not supported: a check while another one runs in this JVM, on the thread \""
                                        + thread
                                        + "\""),
                e.getMessage());
        assertInstanceOf(JmcUnsupportedFeatureException.class, e.getCause());
    }

    /** The first check is left behind; the others are refused until it ends, and it is not disturbed. */
    @Test
    void afterACheckThatWasGivenUp() throws Exception {
        CountDownLatch runs = new CountDownLatch(1);
        CountDownLatch goOn = new CountDownLatch(1);
        AtomicReference<Object> first = new AtomicReference<>();
        Thread left =
                new Thread(
                        () -> {
                            try {
                                first.set(
                                        checker()
                                                .check(
                                                        new JmcFunctionalTestTarget(
                                                                "left",
                                                                () -> {
                                                                    runs.countDown();
                                                                    await(goOn);
                                                                }))
                                                .getTotalIterations());
                            } catch (Throwable e) {
                                first.set(e);
                            }
                        },
                        "left behind");
        left.start();
        runs.await();
        boolean[] ran = new boolean[1];
        JmcFunctionalTestTarget next = new JmcFunctionalTestTarget("next", () -> ran[0] = true);
        try {
            assertRefused(assertThrows(JmcCheckerException.class, () -> checker().check(next)), "left behind");
            assertRefused(assertThrows(JmcCheckerException.class, () -> checker().replay(next)), "left behind");
            assertFalse(ran[0]);
            // The refused ones leave nothing in the check that still runs.
            assertNull(JmcRefusal.refused());
        } finally {
            goOn.countDown();
            left.join();
        }
        assertEquals(3, first.get());
        assertEquals(3, checker().check(next).getTotalIterations());
        assertTrue(ran[0]);
    }

    /** The program catches the refusal of a check that it starts itself: its own check fails all the same. */
    @ParameterizedTest
    @ValueSource(strings = {"main", "thread", "pool"})
    void insideACheck(String caller) throws Exception {
        AtomicReference<JmcCheckerException> inner = new AtomicReference<>();
        boolean[] ran = new boolean[1];
        Runnable starts =
                () -> {
                    try {
                        checker().check(new JmcFunctionalTestTarget("inner", () -> ran[0] = true));
                    } catch (JmcCheckerException e) {
                        inner.set(e);
                    }
                };
        JmcCheckerException outer =
                assertThrows(
                        JmcCheckerException.class,
                        () -> checker().check(new JmcFunctionalTestTarget("outer", () -> run(caller, starts))));
        String text = "not supported: a check inside the program of another check";
        assertEquals(text, outer.getMessage());
        assertEquals(text, inner.get().getMessage());
        assertFalse(ran[0]);
        assertEquals(3, checker().check(new JmcFunctionalTestTarget("after", () -> {})).getTotalIterations());
    }

    private static void run(String caller, Runnable starts) {
        switch (caller) {
            case "main" -> starts.run();
            case "thread" -> {
                JmcThread thread = new JmcThread(starts);
                thread.start();
                try {
                    thread.join1();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            default -> {
                JmcExecutorService pool = new JmcExecutorService(1);
                pool.execute(starts);
                pool.shutdown();
            }
        }
    }

    /** The caller is interrupted before the check, for example by an earlier one: the check runs as usual. */
    @Test
    void theCallerIsInterrupted() throws Exception {
        Thread.currentThread().interrupt();
        try {
            assertEquals(
                    3,
                    checker()
                            .check(new JmcFunctionalTestTarget("interrupted", () -> run("thread", () -> {})))
                            .getTotalIterations());
        } finally {
            assertTrue(Thread.interrupted());
        }
    }

    /** A tool keeps the checks out while it runs executions itself. */
    @Test
    void aHoldKeepsChecksOut() throws Exception {
        JmcFunctionalTestTarget target = new JmcFunctionalTestTarget("held", () -> {});
        OneCheck.Hold hold = OneCheck.hold();
        try {
            assertRefused(
                    assertThrows(JmcCheckerException.class, () -> checker().check(target)),
                    Thread.currentThread().getName());
        } finally {
            hold.close();
        }
        hold.close();
        assertEquals(3, checker().check(target).getTotalIterations());
    }
}
