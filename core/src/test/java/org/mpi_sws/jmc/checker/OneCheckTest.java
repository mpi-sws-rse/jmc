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

    /** A check in the program of a check is refused at once, and the next check begins as usual. */
    @Test
    void insideACheck() throws Exception {
        AtomicReference<JmcCheckerException> inner = new AtomicReference<>();
        checker()
                .check(
                        new JmcFunctionalTestTarget(
                                "outer",
                                () -> {
                                    try {
                                        checker().check(new JmcFunctionalTestTarget("inner", () -> {}));
                                    } catch (JmcCheckerException e) {
                                        inner.set(e);
                                    }
                                }));
        assertRefused(inner.get(), Thread.currentThread().getName());
        assertEquals(3, checker().check(new JmcFunctionalTestTarget("after", () -> {})).getTotalIterations());
    }
}
