package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;

import java.util.concurrent.atomic.AtomicReference;

/** The entries of the runtime refuse a thread that runs no task, and the refusal is recorded. */
@Timeout(60)
class UnknownThreadRefusalTest {

    private static final String REPORT = "build/test-results/jmc-report";

    private static final String MESSAGE =
            "not supported: code of the program on a thread that JMC does not control"
                    + " (java.lang.Thread \"stranger\")";

    private static void setUp(RecStrategy strategy) {
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
        JmcRuntime.resetIteration(0);
    }

    @AfterEach
    void cleanUp() {
        JmcRefusal.end();
        JmcRuntime.resetIteration(0);
        JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT));
    }

    /** What the call throws on a new thread, or null. */
    private static Throwable onAStranger(Runnable call) throws Exception {
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread stranger =
                new Thread(
                        () -> {
                            try {
                                call.run();
                            } catch (Throwable t) {
                                thrown.set(t);
                            }
                        },
                        "stranger");
        stranger.setDaemon(true);
        stranger.start();
        stranger.join();
        return thrown.get();
    }

    private static void assertRefused(Runnable call) throws Exception {
        JmcRefusal.begin();
        Throwable thrown = onAStranger(call);
        assertEquals(JmcUnsupportedFeatureException.class, thrown == null ? null : thrown.getClass());
        assertEquals(MESSAGE, thrown.getMessage());
        assertEquals(MESSAGE, JmcRefusal.refused());
        JmcRefusal.end();
    }

    @Test
    void everyEntryRefuses() throws Exception {
        setUp(RecStrategy.withoutExecutors());
        assertRefused(JmcRuntime::currentTask);
        assertRefused(JmcRuntime::yield);
        assertRefused(JmcRuntime::countStep);
    }

    /** What a stopped task does is not recorded; the thread is no task. */
    @Test
    void recordedWhileTheTasksAreStopped() throws Exception {
        setUp(
                new RecStrategy() {
                    @Override
                    public boolean endedInDeadlock() {
                        return true;
                    }
                });
        assertTrue(JmcRuntime.isToldToStop());
        assertRefused(JmcRuntime::currentTask);
    }

    @Test
    void outsideACheckNothingIsRefused() throws Exception {
        setUp(RecStrategy.withoutExecutors());
        onAStranger(JmcRuntime::countStep);
        assertNull(JmcRefusal.refused());
    }
}
