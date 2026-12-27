package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.await;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An event posted by a thread of the current generation while the thread that runs the model
 * checker ends the iteration (or the check).
 *
 * <p>Property: an event of a task of generation g is either delivered completely ({@code
 * strategy.updateEvent} has returned) before {@code strategy.resetIteration} or {@code
 * strategy.teardown} is entered for g, or it is not delivered at all and its thread gets a
 * {@link LeftoverThreadExit}. The strategy never sees an {@code updateEvent} of g overlap with,
 * or follow, its reset for g. The generation itself may already have moved on while a delivery
 * that passed its leftover check is still in the strategy, so the tests do not assert on the
 * generation during a delivery.
 *
 * <p>Set-up: each test sets the runtime up with a {@link RecordingStrategy} and no iteration
 * started; the test thread plays the thread that runs the model checker (it is no carrier). A
 * {@link Carrier} is a plain thread that carries the generation current when it was constructed
 * and calls {@link JmcRuntime#updateEvent} once; no scheduling takes place, so the scheduler
 * thread stays idle until the tear-down ends it. The recording strategy writes {@code
 * "update-in"} and {@code "update-out"} without a generation, and the entry and exit of the
 * reset and the tear-down as {@code "<kind> <generation - base>"}, with base the generation when
 * the test began.
 *
 * <p>"The reset waits" is established without a time window: {@link #awaitWaitingIn} polls the
 * state and the stack of the thread that ends the iteration until it is parked inside {@link
 * Generation#awaitDeliveries()}, or until it has ended (the code under test does not wait). The
 * wait is bounded; each test sets the limit to {@link DeliveryWait#LONG_MS}, which it never
 * reaches since it releases the delivery itself, and restores the limit before the clean-up tears
 * the runtime down.
 */
class EventInFlightAtResetTest {

    /** Class name of the scheduler thread, used to check that the tear-down ended it. */
    private static final String SCHEDULER_THREAD =
            "org.mpi_sws.jmc.runtime.scheduling.Scheduler$SchedulerThread";

    /**
     * Strategy that records, in one list, entry and exit of {@code updateEvent} (without a
     * generation), and of {@code resetIteration} and {@code teardown} (with the generation at
     * each), and can hold {@code updateEvent} after recording its entry.
     */
    static final class RecordingStrategy implements SchedulingStrategy {
        /** Generation after the set-up; records are relative to it. */
        volatile long base;
        /** Every entry and exit, in order. */
        final List<String> log = Collections.synchronizedList(new ArrayList<>());
        /** Released when {@code updateEvent} has recorded its entry. */
        final CountDownLatch updateEntered = new CountDownLatch(1);
        /** Released when {@code resetIteration} has recorded its entry. */
        final CountDownLatch resetEntered = new CountDownLatch(1);
        /** Released when {@code teardown} has recorded its entry. */
        final CountDownLatch teardownEntered = new CountDownLatch(1);
        /** If not null, {@code updateEvent} waits for it after recording its entry. */
        volatile CountDownLatch updateHold;

        /**
         * Appends {@code kind} followed by the generation relative to {@link #base}.
         *
         * @param kind the record without the generation
         */
        private void record(String kind) {
            log.add(kind + " " + (Generation.current() - base));
        }

        /**
         * Returns a copy of the records.
         *
         * @return the records so far
         */
        List<String> snapshot() {
            synchronized (log) {
                return new ArrayList<>(log);
            }
        }

        @Override
        public void initIteration(int iteration, JmcModelCheckerReport report) {
            record("init-in");
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) {
            log.add("update-in");
            updateEntered.countDown();
            CountDownLatch hold = updateHold;
            if (hold != null && !await(hold)) {
                log.add("update-hold-timeout");
            }
            log.add("update-out");
        }

        @Override
        public SchedulingChoice<?> nextTask() {
            return null;
        }

        @Override
        public void resetIteration(int iteration) {
            record("reset-in");
            resetEntered.countDown();
            record("reset-out");
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            record("teardown-in");
            teardownEntered.countDown();
            record("teardown-out");
        }
    }

    /**
     * A thread that carries the generation current at its construction and posts one event; it
     * records how the post ended: {@code "returned"} or the simple name of what it threw.
     */
    static class Carrier extends Thread implements GenerationCarrier {
        /** The generation current when the carrier was constructed. */
        private final long generation = Generation.current();
        /** The event the carrier posts. */
        private final JmcRuntimeEvent event;
        /** How the post ended: {@code "returned"}, the simple name of a throwable, or "not run". */
        final AtomicReference<String> outcome = new AtomicReference<>("not run");

        /**
         * Creates a daemon carrier of the current generation.
         *
         * @param name the thread name
         * @param event the event to post
         */
        Carrier(String name, JmcRuntimeEvent event) {
            super(name);
            this.event = event;
            setDaemon(true);
        }

        @Override
        public final long carriedGeneration() {
            return generation;
        }

        @Override
        public void run() {
            try {
                JmcRuntime.updateEvent(event);
                outcome.set("returned");
            } catch (Throwable t) {
                outcome.set(t.getClass().getSimpleName());
            }
        }
    }

    /**
     * A thread that is no carrier and plays the thread that runs the model checker for one call;
     * it records how the call ended, as {@link Carrier} does.
     */
    static final class Checker extends Thread {
        /** The runtime call the thread makes. */
        private final Runnable call;
        /** How the call ended: {@code "returned"}, the simple name of a throwable, or "not run". */
        final AtomicReference<String> outcome = new AtomicReference<>("not run");

        /**
         * Creates a daemon thread that makes {@code call} once.
         *
         * @param name the thread name
         * @param call the runtime call
         */
        Checker(String name, Runnable call) {
            super(name);
            this.call = call;
            setDaemon(true);
        }

        @Override
        public void run() {
            try {
                call.run();
                outcome.set("returned");
            } catch (Throwable t) {
                outcome.set(t.getClass().getSimpleName());
            }
        }
    }

    /**
     * An event whose {@code toString()}, the first time the holder thread calls it, signals {@link
     * #atSeam} and waits for {@link #release}. {@link JmcRuntime#updateEvent} formats the event
     * for its debug log after the leftover check and before the delivery, so with that log on the
     * holder stops exactly between the two.
     */
    static final class SeamEvent extends JmcRuntimeEvent {
        /** Released when the holder has reached {@code toString()}. */
        final CountDownLatch atSeam = new CountDownLatch(1);
        /** The holder waits for it inside {@code toString()}. */
        final CountDownLatch release = new CountDownLatch(1);
        /** Whether the holder has already stopped once. */
        private final AtomicBoolean used = new AtomicBoolean();
        /** The only thread that stops in {@code toString()}. */
        volatile Thread holder;
        /** Set if the holder's wait for {@link #release} ran out: the run is inconclusive. */
        final AtomicBoolean releaseTimedOut = new AtomicBoolean();

        /** Creates a read event of task 1. */
        SeamEvent() {
            super(Type.READ_EVENT, 1L);
        }

        @Override
        public String toString() {
            if (Thread.currentThread() == holder && used.compareAndSet(false, true)) {
                atSeam.countDown();
                if (!await(release)) {
                    releaseTimedOut.set(true);
                }
            }
            return super.toString();
        }
    }

    /** The strategy the runtime of the test is set up with. */
    private RecordingStrategy strategy;
    /** The scheduler threads alive before the set-up, which the clean-up does not join. */
    private Set<Thread> schedulersBefore;
    /** Every thread the test started, joined by the clean-up. */
    private final List<Thread> started = new ArrayList<>();
    /** Every hold the test may leave closed, released by the clean-up. */
    private final List<CountDownLatch> toRelease = new ArrayList<>();
    /** Whether the test tore the runtime down itself. */
    private boolean tornDown;
    /** The limit of the bounded wait before the test, restored by the clean-up. */
    private long previousLimit;

    /**
     * Sets the limit of the bounded wait to {@link DeliveryWait#LONG_MS}, clears the count of
     * expired waits, and sets the runtime up with a fresh recording strategy.
     */
    @BeforeEach
    void setUp() {
        previousLimit = DeliveryWait.setLimit(DeliveryWait.LONG_MS);
        DeliveryWait.clearExpired();
        schedulersBefore = schedulerThreads();
        strategy = new RecordingStrategy();
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
        strategy.base = Generation.current();
    }

    /**
     * Releases every hold, joins every thread the test started, restores the limit of the bounded
     * wait, tears the runtime down unless the test did, and checks that no thread of the test and
     * no new scheduler thread is alive.
     */
    @AfterEach
    void cleanUp() {
        for (CountDownLatch l : toRelease) {
            l.countDown();
        }
        List<String> alive = new ArrayList<>();
        for (Thread t : started) {
            if (!joinBounded(t)) {
                alive.add(t.getName());
            }
        }
        DeliveryWait.restore(previousLimit);
        if (!tornDown) {
            JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/jmc-report"));
        }
        for (Thread t : schedulerThreads()) {
            if (!schedulersBefore.contains(t) && !joinBounded(t)) {
                alive.add(t.getName());
            }
        }
        assertEquals(List.of(), alive, "threads alive after the test");
    }

    /**
     * Returns the scheduler threads alive now.
     *
     * @return the live threads of class {@value #SCHEDULER_THREAD}
     */
    private static Set<Thread> schedulerThreads() {
        Set<Thread> out = new HashSet<>();
        for (Thread t : Thread.getAllStackTraces().keySet()) {
            if (t.getClass().getName().equals(SCHEDULER_THREAD)) {
                out.add(t);
            }
        }
        return out;
    }

    /**
     * Starts {@code t} and adds it to the threads the clean-up joins.
     *
     * @param t the thread
     * @param <T> its type
     * @return {@code t}
     */
    private <T extends Thread> T start(T t) {
        started.add(t);
        t.start();
        return t;
    }

    /**
     * Waits, bounded by {@link LeftoverSupport#BOUND_MS}, until {@code t} is parked inside the
     * method {@code method} of {@link Generation}: its state is {@code WAITING} or {@code
     * TIMED_WAITING} and a frame of its stack is that method. A thread parked in a lock
     * acquisition has enqueued itself in the lock's queue before it parked, so once this returns
     * {@code true} the lock sees the thread as waiting.
     *
     * @param t the thread to watch
     * @param method the method name in {@link Generation}
     * @return {@code true} if seen parked there; {@code false} if {@code t} ended first or the
     *     bound ran out
     */
    static boolean awaitWaitingIn(Thread t, String method) {
        long deadline = System.currentTimeMillis() + LeftoverSupport.BOUND_MS;
        while (System.currentTimeMillis() < deadline && t.isAlive()) {
            Thread.State s = t.getState();
            if (s == Thread.State.WAITING || s == Thread.State.TIMED_WAITING) {
                for (StackTraceElement f : t.getStackTrace()) {
                    if (f.getClassName().equals(Generation.class.getName())
                            && f.getMethodName().equals(method)) {
                        return true;
                    }
                }
            }
            Thread.onSpinWait();
        }
        return false;
    }

    /**
     * Describes the state of the thread that ends the iteration for an assertion message.
     *
     * @param t the thread
     * @return {@code "alive <state>"} or {@code "ended"}
     */
    static String stateOf(Thread t) {
        return t.isAlive() ? "alive " + t.getState() : "ended";
    }

    /**
     * Returns a read event of task 1 with no behaviour of its own.
     *
     * @return the event
     */
    private static JmcRuntimeEvent plainEvent() {
        return new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L);
    }

    /**
     * The strategy holds {@code updateEvent} of the current generation; the checker calls {@code
     * resetIteration}. The reset must park in {@link Generation#awaitDeliveries()} without having
     * entered the strategy's reset; after the release the strategy sees the whole delivery first.
     */
    @Test
    @Timeout(60)
    void resetWaitsForADeliveryInFlight() {
        CountDownLatch hold = new CountDownLatch(1);
        toRelease.add(hold);
        strategy.updateHold = hold;
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(strategy.updateEntered), "updateEvent was not entered");

        Checker checker = start(new Checker("checker-reset", () -> JmcRuntime.resetIteration(0)));
        boolean waiting = awaitWaitingIn(checker, "awaitDeliveries");
        String during = "reset waits: " + waiting + ", strategy reset entered: "
                + (strategy.resetEntered.getCount() == 0) + ", checker " + stateOf(checker);
        hold.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals("reset waits: true, strategy reset entered: false, checker alive"
                + " TIMED_WAITING", during, "while updateEvent of the current generation was"
                + " held, the reset must wait for that delivery before it resets the strategy");
        assertEquals("returned", carrier.outcome.get(), "the carrier's updateEvent");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(List.of("update-in", "update-out", "reset-in 1", "reset-out 1"),
                strategy.snapshot(), "records of the strategy");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * The carrier stops in the debug log line of {@code updateEvent}, which lies after the
     * leftover check and before the call of the strategy; the checker
     * calls {@code resetIteration} and the test waits until the reset either is parked in {@link
     * Generation#awaitDeliveries()} or has returned; then the carrier goes on. Exactly two
     * outcomes are allowed: the delivery completes before the reset reaches the strategy, or the
     * carrier gets the exit and the strategy records no event. A run in which the reset was seen
     * neither parked nor ended, or in which the carrier's hold ran out on its own, is inconclusive
     * (the carrier may have delivered before the reset began) and fails.
     */
    @Test
    @Timeout(60)
    void noDeliveryAfterTheResetBegan() {
        String loggerName = JmcRuntime.class.getName();
        Level previous = LogManager.getLogger(loggerName).getLevel();
        SeamEvent event = new SeamEvent();
        toRelease.add(event.release);
        Carrier carrier = new Carrier("carrier", event);
        event.holder = carrier;
        Checker checker = new Checker("checker-reset", () -> JmcRuntime.resetIteration(0));
        boolean atSeam;
        String resetSeen = "not started";
        Configurator.setLevel(loggerName, Level.DEBUG);
        try {
            start(carrier);
            atSeam = await(event.atSeam);
            if (atSeam) {
                start(checker);
                // the reset has either parked for the delivery or run to its end
                if (awaitWaitingIn(checker, "awaitDeliveries")) {
                    resetSeen = "parked";
                } else if (joinBounded(checker)) {
                    resetSeen = "ended";
                } else {
                    resetSeen = "neither parked nor ended, " + stateOf(checker);
                }
            }
            event.release.countDown();
            assertTrue(joinBounded(carrier), "carrier did not end");
            if (atSeam) {
                assertTrue(joinBounded(checker), "resetIteration did not return");
            }
        } finally {
            Configurator.setLevel(loggerName, previous);
        }

        assertTrue(atSeam, "the carrier never stopped between the leftover check and the"
                + " delivery (the debug log of JmcRuntime.updateEvent); outcome "
                + carrier.outcome.get() + ", records " + strategy.snapshot());
        assertTrue(resetSeen.equals("parked") || resetSeen.equals("ended"),
                "inconclusive: the reset was " + resetSeen + " before the carrier went on");
        assertFalse(event.releaseTimedOut.get(), "inconclusive: the carrier's hold at the seam"
                + " ran out before the test released it");
        String observed = carrier.outcome.get() + " " + strategy.snapshot();
        Set<String> allowed = Set.of(
                "returned [update-in, update-out, reset-in 1, reset-out 1]",
                "LeftoverThreadExit [reset-in 1, reset-out 1]");
        assertTrue(allowed.contains(observed),
                "carrier outcome and strategy records: a carrier that passed its leftover check"
                        + " must be delivered before the strategy's reset or not at all;"
                        + " expected one of " + allowed + ", got " + observed);
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * As {@link #resetWaitsForADeliveryInFlight} with {@code tearDown}: while the callback is
     * held the tear-down must park in {@link Generation#awaitDeliveries()} without having entered
     * the strategy's tear-down.
     */
    @Test
    @Timeout(60)
    void tearDownWaitsForADeliveryInFlight() {
        CountDownLatch hold = new CountDownLatch(1);
        toRelease.add(hold);
        strategy.updateHold = hold;
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(strategy.updateEntered), "updateEvent was not entered");

        tornDown = true;
        Checker checker = start(new Checker("checker-teardown", () -> JmcRuntime.tearDown(
                new JmcModelCheckerReport("build/test-results/jmc-report"))));
        boolean waiting = awaitWaitingIn(checker, "awaitDeliveries");
        String during = "teardown waits: " + waiting + ", strategy teardown entered: "
                + (strategy.teardownEntered.getCount() == 0) + ", checker " + stateOf(checker);
        hold.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");
        assertTrue(joinBounded(checker), "tearDown did not return");

        assertEquals("teardown waits: true, strategy teardown entered: false, checker alive"
                + " TIMED_WAITING", during, "while updateEvent of the current generation was"
                + " held, the tear-down must wait for that delivery before it tears the strategy"
                + " down");
        assertEquals("returned", carrier.outcome.get(), "the carrier's updateEvent");
        assertEquals("returned", checker.outcome.get(), "tearDown");
        assertEquals(List.of("update-in", "update-out", "teardown-in 1", "teardown-out 1"),
                strategy.snapshot(), "records of the strategy");
    }

    /**
     * Control without overlap: a delivery that completes before the reset is recorded before
     * it; a carrier of the same generation that posts only after the reset gets the exit and
     * the strategy records nothing for it; the tear-down follows with the next generation.
     */
    @Test
    @Timeout(60)
    void deliveryBeforeAndPostAfterTheReset() {
        Carrier before = start(new Carrier("carrier-before", plainEvent()));
        assertTrue(joinBounded(before), "carrier-before did not end");
        Carrier after = new Carrier("carrier-after", plainEvent());

        JmcRuntime.resetIteration(0);
        JmcRuntime.beginExecutionForTest();
        start(after);
        assertTrue(joinBounded(after), "carrier-after did not end");
        tornDown = true;
        JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/jmc-report"));

        assertEquals("returned", before.outcome.get(), "carrier-before");
        assertEquals("LeftoverThreadExit", after.outcome.get(), "carrier-after");
        assertEquals(List.of("update-in", "update-out", "reset-in 1", "reset-out 1",
                        "teardown-in 2", "teardown-out 2"),
                strategy.snapshot(), "records of the strategy");
    }

    /** A thread that is not of the check can take a lock between two executions; no check waits for it. */
    @Test
    @Timeout(60)
    void aLockTakenBetweenTwoExecutionsStopsNoLaterCheck() {
        JmcReentrantLock lock = new JmcReentrantLock();
        JmcRuntime.resetIteration(0);
        lock.lock();
        JmcRuntime.beginExecutionForTest();
        JmcRuntime.resetIteration(1);
        JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/jmc-report"));
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
    }
}
