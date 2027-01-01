package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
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

    @Test
    void insideACheckOnMain() throws Exception {
        insideACheck("main");
    }

    @Test
    void insideACheckOnAThread() throws Exception {
        insideACheck("thread");
    }

    @Test
    void insideACheckInAPool() throws Exception {
        insideACheck("pool");
    }

    /** The program catches the refusal of a check that it starts itself: its own check fails all the same. */
    private void insideACheck(String caller) throws Exception {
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

    /** A tool runs its own checks under a hold, one on another thread; others are refused meanwhile. */
    @Test
    void aHoldLetsOnlyItsOwnChecksIn() throws Exception {
        JmcFunctionalTestTarget target = new JmcFunctionalTestTarget("held", () -> {});
        OneCheck.Hold hold = OneCheck.hold();
        try {
            assertEquals(3, checker().check(target, hold).getTotalIterations());
            assertRefused(
                    assertThrows(JmcCheckerException.class, () -> checker().check(target)),
                    Thread.currentThread().getName());
            AtomicReference<Object> other = new AtomicReference<>();
            Thread thread =
                    new Thread(
                            () -> {
                                try {
                                    other.set(checker().check(target, hold).getTotalIterations());
                                } catch (Throwable e) {
                                    other.set(e);
                                }
                            });
            thread.start();
            thread.join();
            assertEquals(3, other.get());
        } finally {
            hold.close();
        }
        hold.close();
        assertThrows(IllegalStateException.class, () -> checker().check(target, hold));
        assertEquals(3, checker().check(target).getTotalIterations());
    }

    /** The program of a check under a hold uses the hold, or closes it: neither lets a second check in. */
    @Test
    void theProgramHasTheHold() throws Exception {
        JmcFunctionalTestTarget inner = new JmcFunctionalTestTarget("inner", () -> {});
        String text = "not supported: a check inside the program of another check";
        AtomicReference<JmcCheckerException> first = new AtomicReference<>();
        AtomicReference<JmcCheckerException> second = new AtomicReference<>();
        OneCheck.Hold hold = OneCheck.hold();
        JmcCheckerException outer =
                assertThrows(
                        JmcCheckerException.class,
                        () ->
                                checker()
                                        .check(
                                                new JmcFunctionalTestTarget(
                                                        "outer",
                                                        () -> {
                                                            first.set(refusalOf(() -> checker().check(inner, hold)));
                                                            hold.close();
                                                            second.set(refusalOf(() -> checker().check(inner)));
                                                        }),
                                                hold));
        assertEquals(text, outer.getMessage());
        assertEquals(text, first.get().getMessage());
        assertEquals(text, second.get().getMessage());
        assertEquals(3, checker().check(inner).getTotalIterations());
    }

    private static final String ATTEMPT = "\" tried to begin another check during this one";

    /** Two checks at once: the second waits, and the first does not take it for a thread of its program. */
    @Test
    void aSecondCheckWaitsForTheFirst() throws Exception {
        AtomicReference<Object> second = new AtomicReference<>();
        AtomicReference<Thread> waits = new AtomicReference<>();
        JmcModelCheckerReport first =
                checker()
                        .check(
                                new JmcFunctionalTestTarget(
                                        "first",
                                        () -> {
                                            if (waits.get() == null) {
                                                waits.set(startAnotherCheck(second));
                                                awaitWaiting(waits.get());
                                            }
                                        }));
        waits.get().join();
        assertEquals(3, first.getTotalIterations());
        assertEquals(1, first.getLimits().size(), first.getLimits().toString());
        assertTrue(first.getLimits().get(0).startsWith("the thread \"second" + ATTEMPT), first.getLimits().get(0));
        assertEquals(List.of(), ((JmcModelCheckerReport) second.get()).getLimits());
    }

    /** The refused thread has ended before the check has: only the limit tells of it. */
    @Test
    void aRefusedAttemptIsALimit() throws Exception {
        AtomicReference<Object> second = new AtomicReference<>();
        JmcFunctionalTestTarget other = new JmcFunctionalTestTarget("other", () -> {});
        OneCheck.Hold hold = OneCheck.hold();
        try {
            JmcModelCheckerReport first =
                    checker()
                            .check(
                                    new JmcFunctionalTestTarget(
                                            "first",
                                            () -> {
                                                if (second.get() == null) {
                                                    Thread thread =
                                                            new Thread(
                                                                    () ->
                                                                            second.set(
                                                                                    refusalOf(
                                                                                            () ->
                                                                                                    checker()
                                                                                                            .check(
                                                                                                                    other,
                                                                                                                    hold))),
                                                                    "second");
                                                    thread.start();
                                                    joinPlainly(thread);
                                                }
                                            }),
                                    hold);
            assertRefused((JmcCheckerException) second.get(), Thread.currentThread().getName());
            assertEquals(3, first.getTotalIterations());
            assertEquals(1, first.getLimits().size(), first.getLimits().toString());
            assertTrue(first.getLimits().get(0).startsWith("the thread \"second" + ATTEMPT), first.getLimits().get(0));
            assertEquals(List.of(), checker().check(other, hold).getLimits());
        } finally {
            hold.close();
        }
    }

    /** The thread waits while two checks run, one after the other: it is a limit of both. */
    @Test
    void aThreadThatWaitsIsALimitOfEachCheckMeanwhile() throws Exception {
        AtomicReference<Object> second = new AtomicReference<>();
        JmcFunctionalTestTarget target = new JmcFunctionalTestTarget("held", () -> {});
        OneCheck.Hold hold = OneCheck.hold();
        Thread waits;
        try {
            waits = startAnotherCheck(second);
            awaitWaiting(waits);
            for (int i = 0; i < 2; i++) {
                List<String> limits = checker().check(target, hold).getLimits();
                assertEquals(1, limits.size(), limits.toString());
                assertTrue(limits.get(0).startsWith("the thread \"second" + ATTEMPT), limits.get(0));
            }
        } finally {
            hold.close();
        }
        waits.join();
        assertEquals(List.of(), ((JmcModelCheckerReport) second.get()).getLimits());
        assertEquals(List.of(), checker().check(target).getLimits());
    }

    private Thread startAnotherCheck(AtomicReference<Object> result) {
        Thread thread =
                new Thread(
                        () -> {
                            try {
                                result.set(checker().check(new JmcFunctionalTestTarget("second", () -> {})));
                            } catch (Throwable e) {
                                result.set(e);
                            }
                        },
                        "second");
        thread.start();
        return thread;
    }

    private static void joinPlainly(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void awaitWaiting(Thread thread) {
        while (thread.getState() != Thread.State.TIMED_WAITING) {
            Thread.onSpinWait();
        }
    }

    private interface Check {
        void run() throws JmcCheckerException;
    }

    private static JmcCheckerException refusalOf(Check check) {
        try {
            check.run();
            return null;
        } catch (JmcCheckerException e) {
            return e;
        }
    }
}
