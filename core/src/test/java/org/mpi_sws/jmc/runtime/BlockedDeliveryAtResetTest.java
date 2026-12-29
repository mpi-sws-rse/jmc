package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.awaitWaitingIn;
import static org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.stateOf;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.await;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.Carrier;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.Checker;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A strategy whose {@code updateEvent} does not return promptly while the thread that runs the
 * model checker ends the iteration.
 *
 * <p>A delivery (the leftover check of {@link JmcRuntime#updateEvent} and the call of the strategy)
 * holds the read side of a read-write lock. The iteration reset moves the generation, then tries
 * to take and drop the write side ({@link Generation#awaitDeliveries()}) for at most a limit,
 * then resets the strategy and releases the parked tasks, unless the calling thread is itself
 * inside a delivery, in which case it does not wait. A wait that runs out is counted, and the
 * reset goes on while the delivery is still in the strategy. The tests state what follows from
 * that when a callback blocks, waits for the reset, ends the iteration itself, posts a nested
 * event, when a leftover thread posts while the reset waits, or when the waiting reset is
 * interrupted once or in a storm, or interrupted before it begins, with a limit that is never
 * reached ({@link DeliveryWait#LONG_MS}) and with limits that run out ({@link #SHORT_MS}, {@link
 * #INTERRUPT_LIMIT_MS}, {@link #ONE_INTERRUPT_LIMIT_MS}, 0).
 *
 * <p>Set-up: as in {@link EventInFlightAtResetTest}, the runtime is set up with no iteration
 * started; a {@link Carrier} is a thread of the current generation that posts one event, a {@link
 * Checker} is a thread that is no carrier and makes one runtime call. The strategy records {@code
 * "update-in <thread>"} and {@code "update-out <thread>"} around {@code updateEvent}, without a
 * generation (the generation may move while a delivery is in the strategy), and {@code "reset-in
 * <g>"}, {@code "reset-out <g>"} around {@code resetIteration}, with {@code g} the generation
 * relative to the start of the test. Between the two records of {@code updateEvent} it runs, once,
 * the action the test has registered for the calling thread. "The reset waits" is established by
 * {@link EventInFlightAtResetTest#awaitWaitingIn}, not by a time window.
 */
class BlockedDeliveryAtResetTest {

    /**
     * Bound of the callback that waits for the end of the reset, in milliseconds. It starts only
     * once the reset is seen waiting, so its length does not decide the outcome.
     */
    private static final long WAIT_FOR_RESET_MS = 500L;

    /**
     * Time an interrupted reset is given to misbehave, in milliseconds. A slow machine can only
     * make the check weaker, not make it fail.
     */
    private static final long AFTER_INTERRUPT_MS = 500L;

    /** A limit of the bounded wait that a held callback outlasts, in milliseconds. */
    private static final long SHORT_MS = 200L;

    /**
     * The limit of the wait that the interrupt tests let run out, in milliseconds: long enough
     * that an interrupt which cut the wait short would end it visibly earlier.
     */
    private static final long INTERRUPT_LIMIT_MS = 2_000L;

    /**
     * The limit of the wait into which a single interrupt is sent, in milliseconds: twice {@link
     * LeftoverSupport#BOUND_MS}, so that a reset seen parked within that bound is seen at least
     * one bound before its deadline, however slowly it was seen.
     */
    private static final long ONE_INTERRUPT_LIMIT_MS = 2 * LeftoverSupport.BOUND_MS;

    /**
     * Margin of the upper bound on the duration of a reset whose wait runs out, in milliseconds;
     * generous, so that a loaded machine does not break it.
     */
    private static final long MARGIN_MS = 10_000L;

    /** Class name of the scheduler thread, used to check that the tear-down ended it. */
    private static final String SCHEDULER_THREAD =
            "org.mpi_sws.jmc.runtime.scheduling.Scheduler$SchedulerThread";

    /**
     * Strategy that records entry and exit of {@code updateEvent} and {@code resetIteration}, and
     * runs a registered action of the calling thread inside {@code updateEvent}.
     */
    static final class ActionStrategy implements SchedulingStrategy {
        /** Generation after the set-up; reset records are relative to it. */
        volatile long base;
        /** Every record, in order. */
        final List<String> log = Collections.synchronizedList(new ArrayList<>());
        /** Actions by thread name; each runs at most once, inside {@code updateEvent}. */
        final Map<String, Runnable> onUpdate = new ConcurrentHashMap<>();
        /** Released when {@code resetIteration} has recorded its entry. */
        final CountDownLatch resetEntered = new CountDownLatch(1);

        /**
         * Appends {@code what} followed by the relative generation.
         *
         * @param what the record without the generation
         */
        void record(String what) {
            log.add(what + " " + (Generation.current() - base));
        }

        /**
         * Appends {@code what} as it is.
         *
         * @param what the record
         */
        void note(String what) {
            log.add(what);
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
            String name = Thread.currentThread().getName();
            note("update-in " + name);
            Runnable action = onUpdate.remove(name);
            if (action != null) {
                action.run();
            }
            note("update-out " + name);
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
            record("teardown-out");
        }
    }

    /** The strategy of the current test. */
    private ActionStrategy strategy;
    /** Scheduler threads alive before the test; the tear-down must end every other one. */
    private Set<Thread> schedulersBefore;
    /** Every thread the test started. */
    private final List<Thread> started = new ArrayList<>();
    /** Every hold the clean-up releases. */
    private final List<CountDownLatch> toRelease = new ArrayList<>();
    /** The limit of the bounded wait before the test, restored by the clean-up. */
    private long previousLimit;

    /**
     * Sets the limit of the bounded wait to {@link DeliveryWait#LONG_MS}, clears the count of
     * expired waits, and sets the runtime up with a fresh strategy.
     */
    @BeforeEach
    void setUp() {
        previousLimit = DeliveryWait.setLimit(DeliveryWait.LONG_MS);
        DeliveryWait.clearExpired();
        schedulersBefore = schedulerThreads();
        strategy = new ActionStrategy();
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
        strategy.base = Generation.current();
    }

    /**
     * Releases every hold, joins every thread the test started, restores the limit of the bounded
     * wait, tears the runtime down on a bounded thread (a delivery that does not end holds the
     * tear-down up to the limit), and checks that no thread of the test and no new scheduler
     * thread is alive.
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
        Checker down = new Checker("checker-teardown", () -> JmcRuntime.tearDown(
                new JmcModelCheckerReport("build/test-results/jmc-report")));
        down.start();
        if (!joinBounded(down)) {
            alive.add(down.getName());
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
     * @return the scheduler threads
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
     * Starts {@code t} and remembers it for the clean-up.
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
     * Creates a latch of one that the clean-up releases.
     *
     * @return the latch
     */
    private CountDownLatch hold() {
        CountDownLatch l = new CountDownLatch(1);
        toRelease.add(l);
        return l;
    }

    /**
     * Waits for {@code l} at most {@code ms} milliseconds.
     *
     * @param l the latch
     * @param ms the bound
     * @return whether the latch was released within the bound
     */
    private static boolean awaitMs(CountDownLatch l, long ms) {
        try {
            return l.await(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /**
     * Describes the reset while a delivery holds it.
     *
     * @param waiting whether the reset was seen parked in {@code awaitDeliveries}
     * @param checker the thread of the reset
     * @return the description compared by the tests
     */
    private String during(boolean waiting, Thread checker) {
        return "reset waits: " + waiting + ", strategy reset entered: "
                + (strategy.resetEntered.getCount() == 0) + ", checker " + stateOf(checker);
    }

    /** What {@link #during} gives while a delivery correctly holds the reset. */
    private static final String HELD =
            "reset waits: true, strategy reset entered: false, checker alive TIMED_WAITING";

    /** The assertion message of {@link #HELD}: why the reset must be parked then. */
    private static final String HELD_WHY = "the reset must wait for a delivery in progress"
            + " before it resets the strategy";

    /**
     * Creates a read event of task 1.
     *
     * @return the event
     */
    private static JmcRuntimeEvent plainEvent() {
        return new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L);
    }

    /**
     * The callback waits for a latch the checker counts down only after {@code resetIteration}
     * has returned. The bounded wait starts only once the reset is seen parked for the delivery;
     * since the reset cannot return while the delivery is in progress, the callback's wait must
     * run out ({@code false}), and the strategy sees the whole delivery, then the reset.
     */
    @Test
    @Timeout(60)
    void callbackThatWaitsForTheReset() {
        CountDownLatch afterReset = hold();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resetSeenWaiting = hold();
        strategy.onUpdate.put("carrier", () -> {
            entered.countDown();
            await(resetSeenWaiting);
            strategy.note("wait-for-reset " + awaitMs(afterReset, WAIT_FOR_RESET_MS));
        });
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(entered), "updateEvent was not entered");

        Checker checker = start(new Checker("checker", () -> {
            JmcRuntime.resetIteration(0);
            afterReset.countDown();
        }));
        boolean waiting = awaitWaitingIn(checker, "awaitDeliveries");
        String during = during(waiting, checker);
        resetSeenWaiting.countDown();
        assertTrue(joinBounded(checker), "resetIteration did not return");
        assertTrue(joinBounded(carrier), "carrier did not end");

        assertEquals(HELD, during, "when the callback began its wait: " + HELD_WHY);
        assertEquals("returned", carrier.outcome.get(), "the carrier's updateEvent");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(List.of("update-in carrier", "wait-for-reset false", "update-out carrier",
                        "reset-in 1", "reset-out 1"),
                strategy.snapshot(), "records of the strategy");
    }

    /**
     * The callback blocks until the test releases it, well within the limit. The reset on the
     * checker thread parks in {@code awaitDeliveries} and has not reached the strategy; after the
     * release both calls end, the delivery precedes the reset, and no wait expired.
     */
    @Test
    @Timeout(60)
    void callbackHeldWithinTheLimit_resetWaitsUntilTheRelease() {
        CountDownLatch release = hold();
        CountDownLatch entered = new CountDownLatch(1);
        strategy.onUpdate.put("carrier", () -> {
            entered.countDown();
            await(release);
        });
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(entered), "updateEvent was not entered");

        Checker checker = start(new Checker("checker", () -> JmcRuntime.resetIteration(0)));
        String during = during(awaitWaitingIn(checker, "awaitDeliveries"), checker);
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals(HELD, during, "while the callback was blocked: " + HELD_WHY);
        assertEquals("returned", carrier.outcome.get(), "the carrier's updateEvent");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(List.of("update-in carrier", "update-out carrier", "reset-in 1",
                "reset-out 1"), strategy.snapshot(), "records of the strategy");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * The thread that runs the model checker is inside {@code updateEvent} when the callback
     * calls {@code resetIteration}. It holds the read side, so {@code awaitDeliveries} returns at
     * once and the reset runs inside the callback. Afterwards the read side is free: a second
     * reset from another thread returns within the bound.
     */
    @Test
    @Timeout(60)
    void callbackOnTheCheckerThread() {
        strategy.onUpdate.put("checker", () -> JmcRuntime.resetIteration(0));
        Checker checker = start(new Checker("checker",
                () -> JmcRuntime.updateEvent(plainEvent())));
        assertTrue(joinBounded(checker), "updateEvent with a reset inside did not return");
        assertEquals("returned", checker.outcome.get(), "updateEvent");

        Checker second = start(new Checker("checker-2", () -> JmcRuntime.resetIteration(1)));
        assertTrue(joinBounded(second), "a reset after the delivery did not return");
        assertEquals("returned", second.outcome.get(), "the second resetIteration");
        assertEquals(List.of("update-in checker", "reset-in 1", "reset-out 1",
                        "update-out checker", "reset-in 2", "reset-out 2"),
                strategy.snapshot(), "records of the strategy");
    }

    /**
     * The checker is interrupted while its reset is parked for a held delivery, with a limit
     * that is not reached. The timed attempt on the write side throws on the interrupt; the wait
     * tries again until the same deadline and sets the interrupt flag again when it returns. So
     * within {@value #AFTER_INTERRUPT_MS} ms of the interrupt the reset does not reach the
     * strategy; after the release it completes normally, and the interrupt is still pending on
     * the checker when {@code resetIteration} returns.
     */
    @Test
    @Timeout(60)
    void interruptDoesNotBreakTheExclusion() {
        CountDownLatch release = hold();
        CountDownLatch entered = new CountDownLatch(1);
        strategy.onUpdate.put("carrier", () -> {
            entered.countDown();
            await(release);
        });
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(entered), "updateEvent was not entered");

        AtomicReference<String> flag = new AtomicReference<>("not returned");
        Checker checker = start(new Checker("checker", () -> {
            JmcRuntime.resetIteration(0);
            flag.set("interrupted after reset: " + Thread.currentThread().isInterrupted());
        }));
        boolean waiting = awaitWaitingIn(checker, "awaitDeliveries");
        checker.interrupt();
        boolean resetEntered = awaitMs(strategy.resetEntered, AFTER_INTERRUPT_MS);
        String after = "reset waited: " + waiting + ", strategy reset entered after the"
                + " interrupt: " + resetEntered + ", checker alive: " + checker.isAlive();
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals("reset waited: true, strategy reset entered after the interrupt: false,"
                + " checker alive: true", after, "while the callback was blocked, the interrupt"
                + " must not end the reset's wait for the delivery");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals("interrupted after reset: true", flag.get(), "interrupt status");
        assertEquals("returned", carrier.outcome.get(), "the carrier's updateEvent");
        assertEquals(List.of("update-in carrier", "update-out carrier", "reset-in 1",
                "reset-out 1"), strategy.snapshot(), "records of the strategy");
    }

    /**
     * Two carriers of the current generation are inside their callbacks at the same time: each
     * callback waits, bounded, until both have entered. Deliveries share the read side, so both
     * see the other and the two entries precede the two exits.
     */
    @Test
    @Timeout(60)
    void twoDeliveriesDoNotExcludeEachOther() {
        CountDownLatch bothIn = new CountDownLatch(2);
        for (String name : List.of("carrier-a", "carrier-b")) {
            strategy.onUpdate.put(name, () -> {
                bothIn.countDown();
                strategy.note("both-in " + await(bothIn));
            });
        }
        Carrier a = start(new Carrier("carrier-a", plainEvent()));
        Carrier b = start(new Carrier("carrier-b", plainEvent()));
        assertTrue(joinBounded(a), "carrier-a did not end");
        assertTrue(joinBounded(b), "carrier-b did not end");

        assertEquals("returned returned", a.outcome.get() + " " + b.outcome.get(),
                "outcomes of the two carriers");
        List<String> log = strategy.snapshot();
        assertEquals(6, log.size(), "records of the strategy: " + log);
        assertEquals(Set.of("update-in carrier-a", "update-in carrier-b"),
                Set.copyOf(log.subList(0, 2)), "first two records: " + log);
        assertEquals(List.of("both-in true", "both-in true", "update-out carrier-a",
                        "update-out carrier-b"),
                log.subList(2, 6).stream().sorted().toList(), "last four records: " + log);
    }

    /**
     * A callback, while the reset on the checker thread is parked for the write side, posts a
     * nested event on its own thread. The read side is re-entrant for a thread that holds it,
     * even with a writer queued, so the nested {@code beginDelivery} does not block; but the
     * reset has already moved the generation, so the nested event gets the exit and is not
     * delivered; then the outer delivery ends and the reset follows.
     */
    @Test
    @Timeout(60)
    void nestedDeliveryWhileAResetWaits() {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch resetWaits = hold();
        AtomicReference<String> nested = new AtomicReference<>("not run");
        strategy.onUpdate.put("carrier", () -> {
            entered.countDown();
            if (!await(resetWaits)) {
                nested.set("reset never seen waiting");
                return;
            }
            try {
                JmcRuntime.updateEvent(plainEvent());
                nested.set("returned");
            } catch (Throwable t) {
                nested.set(t.getClass().getSimpleName());
            }
        });
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(entered), "updateEvent was not entered");

        Checker checker = start(new Checker("checker", () -> JmcRuntime.resetIteration(0)));
        String during = during(awaitWaitingIn(checker, "awaitDeliveries"), checker);
        resetWaits.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end: the nested delivery blocked");
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals(HELD, during, "before the nested post: " + HELD_WHY);
        assertEquals("LeftoverThreadExit", nested.get(), "the nested updateEvent");
        assertEquals("returned", carrier.outcome.get(), "the carrier's updateEvent");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(List.of("update-in carrier", "update-out carrier", "reset-in 1",
                "reset-out 1"), strategy.snapshot(), "records of the strategy");
    }

    /**
     * Carrier a is held inside its callback and the reset is parked for the write side. Carrier
     * b, of the same (now ended) generation, then posts. A thread that holds no read side queues
     * behind a waiting writer, so b parks in {@code beginDelivery}; it gets the read side only
     * after a's delivery has ended and the reset has taken and dropped the write side, and then
     * gets the exit. The strategy records nothing for b.
     */
    @Test
    @Timeout(60)
    void leftoverPostQueuesBehindTheWaitingReset() {
        CountDownLatch release = hold();
        CountDownLatch entered = new CountDownLatch(1);
        strategy.onUpdate.put("carrier-a", () -> {
            entered.countDown();
            await(release);
        });
        Carrier a = start(new Carrier("carrier-a", plainEvent()));
        assertTrue(await(entered), "updateEvent of carrier-a was not entered");
        Carrier b = new Carrier("carrier-b", plainEvent());

        Checker checker = start(new Checker("checker", () -> JmcRuntime.resetIteration(0)));
        String during = during(awaitWaitingIn(checker, "awaitDeliveries"), checker);
        start(b);
        boolean bQueued = awaitWaitingIn(b, "beginDelivery");
        String bDuring = "b parked in beginDelivery: " + bQueued + ", b outcome: "
                + b.outcome.get();
        release.countDown();
        assertTrue(joinBounded(a), "carrier-a did not end");
        assertTrue(joinBounded(b), "carrier-b did not end");
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals(HELD, during, "before carrier-b posted: " + HELD_WHY);
        assertEquals("b parked in beginDelivery: true, b outcome: not run", bDuring,
                "carrier-b while the reset waited");
        assertEquals("returned LeftoverThreadExit", a.outcome.get() + " " + b.outcome.get(),
                "outcomes of carrier-a and carrier-b");
        assertEquals(List.of("update-in carrier-a", "update-out carrier-a", "reset-in 1",
                "reset-out 1"), strategy.snapshot(), "records of the strategy");
    }

    /**
     * Carrier a is held inside its callback; the checker thread posts an event whose callback
     * ends the iteration. Being inside a delivery, the checker does not wait for the write side,
     * so it does not wait for a: the reset reaches the strategy while a's delivery is in flight.
     * This states what the code does (it is documented on {@link Generation#awaitDeliveries()});
     * the strategy then sees an event of an ended iteration overlap its reset.
     */
    @Test
    @Timeout(60)
    void resetFromACallbackDoesNotWaitForAnotherDelivery() {
        CountDownLatch release = hold();
        CountDownLatch entered = new CountDownLatch(1);
        AtomicBoolean released = new AtomicBoolean();
        strategy.onUpdate.put("carrier", () -> {
            entered.countDown();
            released.set(await(release));
        });
        strategy.onUpdate.put("checker", () -> JmcRuntime.resetIteration(0));
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(entered), "updateEvent was not entered");

        Checker checker = start(new Checker("checker",
                () -> JmcRuntime.updateEvent(plainEvent())));
        boolean checkerEnded = joinBounded(checker);
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");

        assertTrue(checkerEnded, "the checker's delivery with a reset inside did not return"
                + " while the carrier was held");
        assertTrue(released.get(), "the carrier's callback was not released");
        assertEquals("returned returned", checker.outcome.get() + " " + carrier.outcome.get(),
                "outcomes of the checker and the carrier");
        assertEquals(List.of("update-in carrier", "update-in checker", "reset-in 1",
                        "reset-out 1", "update-out checker", "update-out carrier"),
                strategy.snapshot(), "records of the strategy");
    }

    /**
     * A checker thread that ends iteration 0 and records how long {@code resetIteration} took
     * and whether its interrupt flag was set afterwards.
     */
    private static final class TimedReset implements Runnable {
        /** Nanoseconds {@code resetIteration} took; -1 until it returned. */
        final AtomicLong nanos = new AtomicLong(-1L);
        /** {@code System.nanoTime()} just before {@code resetIteration} was called. */
        final AtomicLong startNanos = new AtomicLong();
        /** Set as soon as {@code resetIteration} has returned. */
        final AtomicBoolean returned = new AtomicBoolean();
        /** The interrupt flag after the reset, or {@code "not returned"}. */
        final AtomicReference<String> flag = new AtomicReference<>("not returned");
        /** Whether to set the thread's interrupt flag before calling the reset. */
        private final boolean interruptFirst;

        /**
         * Creates the call.
         *
         * @param interruptFirst whether the thread interrupts itself before the reset
         */
        TimedReset(boolean interruptFirst) {
            this.interruptFirst = interruptFirst;
        }

        @Override
        public void run() {
            if (interruptFirst) {
                Thread.currentThread().interrupt();
            }
            long start = System.nanoTime();
            startNanos.set(start);
            JmcRuntime.resetIteration(0);
            boolean interrupted = Thread.currentThread().isInterrupted();
            returned.set(true);
            nanos.set(System.nanoTime() - start);
            flag.set("interrupted after reset: " + interrupted);
        }
    }

    /**
     * Starts a carrier whose callback blocks until {@code release}, and waits until it is inside.
     *
     * @param release the latch the callback waits for
     * @return the carrier
     */
    private Carrier heldCarrier(CountDownLatch release) {
        return heldCarrier(release, LeftoverSupport.BOUND_MS);
    }

    /**
     * As {@link #heldCarrier(CountDownLatch)}, with the callback's wait for {@code release}
     * bounded by {@code holdMs}.
     *
     * @param release the latch the callback waits for
     * @param holdMs the bound of the callback's wait, in milliseconds
     * @return the carrier
     */
    private Carrier heldCarrier(CountDownLatch release, long holdMs) {
        CountDownLatch entered = new CountDownLatch(1);
        strategy.onUpdate.put("carrier", () -> {
            entered.countDown();
            awaitMs(release, holdMs);
        });
        Carrier carrier = start(new Carrier("carrier", plainEvent()));
        assertTrue(await(entered), "updateEvent was not entered");
        return carrier;
    }

    /**
     * Joins {@code t} for at most {@code ms} milliseconds.
     *
     * @param t the thread
     * @param ms the bound
     * @return whether {@code t} has ended
     */
    private static boolean joinMs(Thread t, long ms) {
        try {
            t.join(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return !t.isAlive();
    }

    /**
     * Tells whether a frame of the current stack of {@code t} is the method {@code method} of
     * {@link Generation}, whatever the state of {@code t}.
     *
     * @param t the thread
     * @param method the method name in {@link Generation}
     * @return whether {@code t} is inside that method now
     */
    private static boolean inGeneration(Thread t, String method) {
        for (StackTraceElement f : t.getStackTrace()) {
            if (f.getClassName().equals(Generation.class.getName())
                    && f.getMethodName().equals(method)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Describes the duration of a reset whose wait ran out against the limit.
     *
     * @param nanos the duration, or -1 if the reset did not return
     * @param limitMs the limit
     * @return {@code "at least the limit: <b>, within limit + margin: <b>"}
     */
    private static String duration(long nanos, long limitMs) {
        long limit = TimeUnit.MILLISECONDS.toNanos(limitMs);
        return "at least the limit: " + (nanos >= limit) + ", within limit + margin: "
                + (nanos >= 0 && nanos <= limit + TimeUnit.MILLISECONDS.toNanos(MARGIN_MS));
    }

    /**
     * The callback blocks until the test releases it, past a limit of {@value #SHORT_MS} ms. The
     * reset's wait runs out: it is counted once, and the reset goes on while the delivery is in
     * the strategy, so it returns before the release and the strategy sees its reset between the
     * entry and the exit of the delivery. Taking the count sets it to zero.
     */
    @Test
    @Timeout(60)
    void callbackHeldPastTheLimit_resetGoesOnAndCountsOneExpiry() {
        DeliveryWait.setLimit(SHORT_MS);
        CountDownLatch release = hold();
        Carrier carrier = heldCarrier(release);

        TimedReset reset = new TimedReset(false);
        Checker checker = start(new Checker("checker", reset));
        boolean returned = joinBounded(checker);
        String whileHeld = "reset returned: " + returned + ", carrier alive: " + carrier.isAlive()
                + ", records " + strategy.snapshot();
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");

        assertEquals("reset returned: true, carrier alive: true, records [update-in carrier,"
                + " reset-in 1, reset-out 1]", whileHeld, "while the callback was held past the"
                + " limit, the reset must give up its wait and go on");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals("returned", carrier.outcome.get(), "the carrier's updateEvent");
        assertEquals("at least the limit: true, within limit + margin: true",
                duration(reset.nanos.get(), SHORT_MS), "duration of resetIteration");
        assertEquals("1 then 0", DeliveryWait.takeExpired() + " then "
                + DeliveryWait.takeExpired(), "expired waits, taken twice");
        assertEquals(List.of("update-in carrier", "reset-in 1", "reset-out 1",
                "update-out carrier"), strategy.snapshot(), "records of the strategy");
    }

    /**
     * Limit 0 with a delivery in progress: the reset does not wait (it returns while the
     * callback is held), and the attempt counts as one expired wait.
     */
    @Test
    @Timeout(60)
    void limitZeroWithADelivery_noWaitAndOneExpiry() {
        DeliveryWait.setLimit(0L);
        CountDownLatch release = hold();
        Carrier carrier = heldCarrier(release);

        TimedReset reset = new TimedReset(false);
        Checker checker = start(new Checker("checker", reset));
        boolean returned = joinBounded(checker);
        String whileHeld = "reset returned: " + returned + ", carrier alive: " + carrier.isAlive();
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");

        assertEquals("reset returned: true, carrier alive: true", whileHeld,
                "limit 0 means no wait");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals("at least the limit: true, within limit + margin: true",
                duration(reset.nanos.get(), 0L), "duration of resetIteration");
        assertEquals(1L, DeliveryWait.takeExpired(), "expired waits");
        assertEquals(List.of("update-in carrier", "reset-in 1", "reset-out 1",
                "update-out carrier"), strategy.snapshot(), "records of the strategy");
    }

    /**
     * Limit 0 with no delivery in progress: the write side is free, so the reset takes it at
     * once and counts nothing.
     */
    @Test
    @Timeout(60)
    void limitZeroWithoutADelivery_noExpiry() {
        DeliveryWait.setLimit(0L);
        Checker checker = start(new Checker("checker", () -> JmcRuntime.resetIteration(0)));
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
        assertEquals(List.of("reset-in 1", "reset-out 1"), strategy.snapshot(),
                "records of the strategy");
    }

    /**
     * The checker is interrupted once while its wait, with a limit of {@value
     * #ONE_INTERRUPT_LIMIT_MS} ms, is parked for a delivery the test holds past the limit. The
     * interrupt does not cut the wait short: the wait tries again until the same deadline, runs
     * out, is counted once, and the interrupt flag is set when {@code resetIteration} returns.
     * The limit is twice the bound within which the test must see the reset parked, so the
     * interrupt is sent before the deadline however slowly the reset is seen; the test also
     * checks that, and fails as inconclusive if the interrupt was sent at or after the deadline.
     */
    @Test
    @Timeout(120)
    void interruptDuringAWaitThatRunsOut_waitsToTheDeadline() {
        long limit = ONE_INTERRUPT_LIMIT_MS;
        DeliveryWait.setLimit(limit);
        CountDownLatch release = hold();
        Carrier carrier = heldCarrier(release, limit + MARGIN_MS);

        TimedReset reset = new TimedReset(false);
        Checker checker = start(new Checker("checker", reset));
        boolean waiting = awaitWaitingIn(checker, "awaitDeliveries");
        checker.interrupt();
        long sentAfter = System.nanoTime() - reset.startNanos.get();
        boolean returned = joinMs(checker, limit + MARGIN_MS);
        String whileHeld = "reset waited: " + waiting + ", reset returned: " + returned
                + ", carrier alive: " + carrier.isAlive() + ", records " + strategy.snapshot();
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");

        assertTrue(waiting && sentAfter < TimeUnit.MILLISECONDS.toNanos(limit),
                "inconclusive: the interrupt must be sent while the reset is parked before its"
                        + " deadline; seen parked: " + waiting + ", sent after " + sentAfter
                        + " ns of a limit of " + limit + " ms");
        assertEquals("reset waited: true, reset returned: true, carrier alive: true, records"
                + " [update-in carrier, reset-in 1, reset-out 1]", whileHeld,
                "while the callback was held past the limit");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals("interrupted after reset: true", reset.flag.get(), "interrupt status");
        assertEquals("at least the limit: true, within limit + margin: true",
                duration(reset.nanos.get(), limit),
                "duration of resetIteration: the interrupt must not cut the wait short");
        assertEquals(1L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * An interrupt storm: from just after the checker starts until {@code resetIteration} has
     * returned, a thread interrupts the checker in a tight loop, through the wait, its deadline
     * and the rest of the reset; the delivery is held past the limit of {@value
     * #INTERRUPT_LIMIT_MS} ms. The wait neither ends early nor runs on: the reset returns no
     * earlier than the limit and within limit + margin; the wait is counted once; the reset goes
     * on as with a single expiry; and the flag is set afterwards. The test is conclusive only if
     * at least one interrupt was sent inside the wait: the storm counts an interrupt as such when
     * the checker is inside {@code awaitDeliveries} both just before and just after it is sent
     * (the reset enters that method once, so it was inside throughout, and had not returned);
     * interrupts sent before or after the wait are not counted. (While the storm runs the flag
     * check alone shows little, since the storm may set the flag again after the reset returned;
     * {@link #interruptDuringAWaitThatRunsOut_waitsToTheDeadline} checks the flag with a single
     * interrupt.)
     */
    @Test
    @Timeout(60)
    void interruptStorm_waitsToTheDeadlineAndCountsOnce() {
        long limit = INTERRUPT_LIMIT_MS;
        DeliveryWait.setLimit(limit);
        CountDownLatch release = hold();
        Carrier carrier = heldCarrier(release, limit + MARGIN_MS);

        TimedReset reset = new TimedReset(false);
        Checker checker = new Checker("checker", reset);
        AtomicLong sent = new AtomicLong();
        AtomicLong sentInWait = new AtomicLong();
        Thread storm = new Thread(() -> {
            while (!reset.returned.get() && checker.isAlive()) {
                // the reset enters the wait once; seen inside before and after the interrupt
                // means the interrupt was sent inside the wait, before the reset returned
                boolean before = inGeneration(checker, "awaitDeliveries");
                checker.interrupt();
                sent.incrementAndGet();
                if (before && inGeneration(checker, "awaitDeliveries")) {
                    sentInWait.incrementAndGet();
                }
            }
        }, "interrupt-storm");
        storm.setDaemon(true);
        start(checker);
        start(storm);
        boolean returned = joinMs(checker, limit + MARGIN_MS);
        reset.returned.set(true);
        assertTrue(joinBounded(storm), "the storm did not stop");
        String whileHeld = "reset returned: " + returned + ", carrier alive: " + carrier.isAlive()
                + ", records " + strategy.snapshot();
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");

        assertTrue(sentInWait.get() > 0, "inconclusive: no interrupt was sent while the reset"
                + " was seen inside awaitDeliveries (" + sent.get() + " sent in all)");
        assertEquals("reset returned: true, carrier alive: true, records [update-in carrier,"
                + " reset-in 1, reset-out 1]", whileHeld, "while the callback was held past the"
                + " limit under an interrupt storm (" + sentInWait.get() + " interrupts inside"
                + " the wait, " + sent.get() + " in all)");
        assertEquals("returned", checker.outcome.get(), "resetIteration under the storm");
        assertEquals("interrupted after reset: true", reset.flag.get(), "interrupt status");
        assertEquals("at least the limit: true, within limit + margin: true",
                duration(reset.nanos.get(), limit),
                "duration of resetIteration under an interrupt storm");
        assertEquals(1L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * The interrupt flag is set when the wait begins and no delivery is in progress: the wait
     * returns {@code true} at once (it does not wait out the limit, here {@link
     * DeliveryWait#LONG_MS}), counts nothing, and leaves the flag set.
     */
    @Test
    @Timeout(60)
    void interruptPendingWithoutADelivery_returnsTrueAtOnceAndKeepsTheFlag() {
        AtomicReference<String> seen = new AtomicReference<>("not returned");
        Checker checker = start(new Checker("checker", () -> {
            Thread.currentThread().interrupt();
            boolean result = DeliveryWait.awaitDeliveries();
            seen.set("returned " + result + ", interrupted after: "
                    + Thread.currentThread().isInterrupted());
        }));
        boolean ended = joinBounded(checker);

        assertEquals("ended: true, returned true, interrupted after: true", "ended: " + ended
                + ", " + seen.get(), "awaitDeliveries with the flag set and no delivery");
        assertEquals("returned", checker.outcome.get(), "the call");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
        assertEquals(List.of(), strategy.snapshot(), "records of the strategy");
    }

    /**
     * The checker's interrupt flag is already set when it calls the reset while a delivery is
     * held, with a limit that is not reached. The first timed attempt throws at once; the wait
     * tries again and parks, so the reset still waits for the delivery; the flag is set again
     * when {@code resetIteration} returns.
     */
    @Test
    @Timeout(60)
    void interruptPendingAtTheReset_stillWaitsForTheDelivery() {
        CountDownLatch release = hold();
        Carrier carrier = heldCarrier(release);

        TimedReset reset = new TimedReset(true);
        Checker checker = start(new Checker("checker", reset));
        String during = during(awaitWaitingIn(checker, "awaitDeliveries"), checker);
        release.countDown();
        assertTrue(joinBounded(carrier), "carrier did not end");
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals(HELD, during, "with the interrupt flag set at the call: " + HELD_WHY);
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals("interrupted after reset: true", reset.flag.get(), "interrupt status");
        assertEquals(List.of("update-in carrier", "update-out carrier", "reset-in 1",
                "reset-out 1"), strategy.snapshot(), "records of the strategy");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * As {@link #leftoverPostQueuesBehindTheWaitingReset}, but carrier a is held past the limit
     * of {@value #INTERRUPT_LIMIT_MS} ms. Carrier b of the ended generation posts while the reset
     * waits. When the wait runs out, the writer leaves the lock's queue and the queued reader b
     * is woken; it shares the read side with a, is left over, and gets the exit, before a is
     * released. If b had not yet queued when the wait ran out, it takes the read side at once
     * and gets the exit all the same. The strategy records nothing for b.
     */
    @Test
    @Timeout(60)
    void leftoverPostWhileAWaitRunsOut_getsTheExit() {
        DeliveryWait.setLimit(INTERRUPT_LIMIT_MS);
        CountDownLatch release = hold();
        CountDownLatch entered = new CountDownLatch(1);
        strategy.onUpdate.put("carrier-a", () -> {
            entered.countDown();
            await(release);
        });
        Carrier a = start(new Carrier("carrier-a", plainEvent()));
        assertTrue(await(entered), "updateEvent of carrier-a was not entered");
        Carrier b = new Carrier("carrier-b", plainEvent());

        Checker checker = start(new Checker("checker", () -> JmcRuntime.resetIteration(0)));
        boolean waiting = awaitWaitingIn(checker, "awaitDeliveries");
        start(b);
        boolean bQueued = awaitWaitingIn(b, "beginDelivery");
        boolean resetReturned = joinBounded(checker);
        boolean bEnded = joinBounded(b);
        String whileHeld = "reset waited: " + waiting + ", reset returned: " + resetReturned
                + ", b ended: " + bEnded + ", b outcome: " + b.outcome.get() + ", a alive: "
                + a.isAlive();
        release.countDown();
        assertTrue(joinBounded(a), "carrier-a did not end");

        assertEquals("reset waited: true, reset returned: true, b ended: true, b outcome:"
                + " LeftoverThreadExit, a alive: true", whileHeld,
                "while carrier-a was held past the limit (b seen queued: " + bQueued + ")");
        assertEquals("returned", a.outcome.get(), "carrier-a");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(1L, DeliveryWait.takeExpired(), "expired waits");
        assertEquals(List.of("update-in carrier-a", "reset-in 1", "reset-out 1",
                "update-out carrier-a"), strategy.snapshot(), "records of the strategy");
    }
}
