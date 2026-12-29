package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.Carrier;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.Checker;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.RecordingStrategy;
import org.mpi_sws.jmc.runtime.ParkedDeliveryAtResetTest.WarnCapture;

import java.util.List;
import java.util.concurrent.CountDownLatch;

/**
 * The tear-down's own wait for deliveries, when it runs out, is counted, and the tear-down's one
 * warning names the count of the run including that wait.
 *
 * <p>{@link JmcRuntime#tearDown} moves the generation, resets the task manager, then waits for
 * deliveries in progress ({@link Generation#awaitDeliveries()}), takes the count of expired waits,
 * logs one warning if it is positive, and shuts the scheduler down, which calls the strategy's
 * {@code teardown} on the calling thread. A delivery here is a {@link Carrier} (a plain thread,
 * not a task of the task manager) whose strategy callback waits for a latch; resetting the task
 * manager does not touch it, so it is still in progress when the tear-down's wait begins, and the
 * wait, with a limit of {@value #LIMIT_MS} ms, runs out on it. The tear-down runs on a {@link
 * Checker}, a thread that is no carrier and is not inside a delivery, as the thread that runs the
 * model checker. The warnings of the logger of {@link JmcRuntime} are captured during the run.
 *
 * <p>Records of the strategy: {@code "update-in"} and {@code "update-out"} around {@code
 * updateEvent}, and {@code "reset-in <g>"}, {@code "teardown-in <g>"} and their exits with {@code
 * g} the generation relative to the set-up.
 */
class TearDownExpiryTest {

    /** The limit of the bounded wait, in milliseconds; the held delivery outlasts it. */
    private static final long LIMIT_MS = 200L;

    /** Directory of the report passed to the tear-down. */
    private static final String REPORT = "build/test-results/jmc-report";

    /** What the test does between the set-up and the tear-down. */
    private enum Before {
        /** Starts the held carrier; no reset. */
        NOTHING,
        /** Resets once with no delivery in progress, so that wait does not run out; then the
         * held carrier. */
        RESET_WITHOUT_DELIVERY,
        /** Starts the held carrier, then resets once; that wait runs out on the carrier, which
         * stays inside its callback through the tear-down. */
        RESET_WITH_THE_HELD_DELIVERY
    }

    /**
     * Sets the runtime up with a recording strategy whose {@code updateEvent} waits for a latch,
     * does {@code before}, calls {@link JmcRuntime#tearDown} on a checker thread while the
     * carrier is still held, and only then releases the carrier. Restores the limit, the level
     * and the appenders of the logger afterwards.
     *
     * @param before what happens before the tear-down
     * @return {@code "tear-down returned: <b> (<outcome>), carrier alive: <b>, records <records
     *     at the return of the tear-down>"}, then the captured warnings, then the count of
     *     expired waits taken after the tear-down
     */
    private static String run(Before before) {
        assertTrue(DeliveryWait.present(), "Generation.setDeliveryWaitMillis does not exist: the"
                + " runtime has no bounded wait for deliveries");
        String loggerName = JmcRuntime.class.getName();
        Level previousLevel = LogManager.getLogger(loggerName).getLevel();
        long previousLimit = DeliveryWait.setLimit(LIMIT_MS);
        DeliveryWait.clearExpired();
        RecordingStrategy strategy = new RecordingStrategy();
        CountDownLatch hold = new CountDownLatch(1);
        strategy.updateHold = hold;
        Configurator.setLevel(loggerName, Level.INFO);
        org.apache.logging.log4j.core.Logger core =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(loggerName);
        WarnCapture capture = new WarnCapture();
        capture.start();
        core.addAppender(capture);
        Carrier carrier = null;
        String atReturn;
        try {
            JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
            strategy.base = Generation.current();
            if (before == Before.RESET_WITHOUT_DELIVERY) {
                JmcRuntime.resetIteration(0);
                JmcRuntime.beginExecutionForTest();
            }
            carrier = new Carrier("held-carrier",
                    new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L));
            carrier.start();
            if (!LeftoverSupport.await(strategy.updateEntered)) {
                try {
                    hold.countDown();
                    JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT));
                } finally {
                    fail("updateEvent not entered");
                }
            }
            if (before == Before.RESET_WITH_THE_HELD_DELIVERY) {
                JmcRuntime.resetIteration(0);
            }
            Checker down = new Checker("checker-teardown",
                    () -> JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT)));
            down.start();
            boolean returned = joinBounded(down);
            atReturn = "tear-down returned: " + returned + " (" + down.outcome.get()
                    + "), carrier alive: " + carrier.isAlive() + ", records "
                    + strategy.snapshot();
        } finally {
            hold.countDown();
            core.removeAppender(capture);
            capture.stop();
            Configurator.setLevel(loggerName, previousLevel);
            DeliveryWait.restore(previousLimit);
        }
        assertTrue(joinBounded(carrier), "the held carrier did not end after its release");
        List<String> warnings;
        synchronized (capture.warnings) {
            warnings = List.copyOf(capture.warnings);
        }
        return atReturn + "\nwarnings: " + warnings + "\nexpired waits after the tear-down: "
                + DeliveryWait.takeExpired();
    }

    /**
     * No reset before the tear-down: the only wait that runs out is the tear-down's own, so the
     * one warning names count 1. A copy that does not count the tear-down's expired wait logs
     * nothing here.
     */
    @Test
    @Timeout(60)
    void onlyTheTearDownWaitRunsOut_warningNamesOne() {
        assertEquals("tear-down returned: true (returned), carrier alive: true, records"
                        + " [update-in, teardown-in 1, teardown-out 1]"
                        + "\nwarnings: [" + DeliveryWait.warning(1, LIMIT_MS) + "]"
                        + "\nexpired waits after the tear-down: 0",
                run(Before.NOTHING), "a delivery held past the limit through the tear-down:"
                        + " the tear-down's own wait runs out and must be counted");
    }

    /**
     * A reset whose wait does not run out (no delivery in progress), then a carrier of the new
     * generation held through the tear-down: the warning names count 1, the tear-down's own.
     */
    @Test
    @Timeout(60)
    void resetWithoutExpiryThenTearDownExpiry_warningNamesOne() {
        assertEquals("tear-down returned: true (returned), carrier alive: true, records"
                        + " [reset-in 1, reset-out 1, update-in, teardown-in 2, teardown-out 2]"
                        + "\nwarnings: [" + DeliveryWait.warning(1, LIMIT_MS) + "]"
                        + "\nexpired waits after the tear-down: 0",
                run(Before.RESET_WITHOUT_DELIVERY), "a reset that waited nothing out, then the"
                        + " tear-down's own expired wait: the count is 1");
    }

    /**
     * The same delivery outlasts the wait of a reset and then the wait of the tear-down: two
     * expired waits, one warning naming 2. A copy that does not count the tear-down's own wait
     * names 1; a copy that warns per wait logs two warnings.
     */
    @Test
    @Timeout(60)
    void resetExpiryThenTearDownExpiry_warningNamesTwo() {
        assertEquals("tear-down returned: true (returned), carrier alive: true, records"
                        + " [update-in, reset-in 1, reset-out 1, teardown-in 2, teardown-out 2]"
                        + "\nwarnings: [" + DeliveryWait.warning(2, LIMIT_MS) + "]"
                        + "\nexpired waits after the tear-down: 0",
                run(Before.RESET_WITH_THE_HELD_DELIVERY), "a reset's expired wait and the"
                        + " tear-down's own expired wait: the one warning names 2");
    }
}
