package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.awaitWaitingIn;
import static org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.stateOf;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.await;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.core.config.Configurator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.DeliveryClassLoadTest.Begin;
import org.mpi_sws.jmc.runtime.DeliveryClassLoadTest.End;
import org.mpi_sws.jmc.runtime.DeliveryClassLoadTest.Last;
import org.mpi_sws.jmc.runtime.DeliveryClassLoadTest.Middle;
import org.mpi_sws.jmc.runtime.DeliveryClassLoadTest.Third;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.Checker;
import org.mpi_sws.jmc.runtime.EventInFlightAtResetTest.RecordingStrategy;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Event deliveries ({@link JmcRuntime#updateEvent}) of a plain thread, one that is no {@link
 * GenerationCarrier}, that carries a generation through {@link Generation#carry}.
 *
 * <p>Property: such a thread is treated as a carrier is. While its generation is current its
 * events are delivered, and the end of the iteration waits for a delivery in progress before it
 * resets the strategy. Once the generation has moved on, its next delivery ends with a {@link
 * LeftoverThreadExit}, the strategy gets no event, and no delivery stays open. After {@link
 * Generation#restore} to "carries nothing" the thread is never left over.
 *
 * <p>Set-up: the runtime is set up with a {@link RecordingStrategy} and no iteration started; a
 * {@link Checker} thread, which carries nothing, plays the thread that runs the model checker.
 * The strategy records {@code "update-in"} and {@code "update-out"} around each event, and
 * {@code "reset-in <n>"} and {@code "reset-out <n>"} around each reset, with n the number of
 * moves of the generation since the set-up.
 */
class CarriedGenerationDeliveryTest {

    /**
     * Limit of the reset's wait where no delivery should be in progress, in milliseconds. A read
     * side left held makes the wait run out after this time, which the test then sees as an
     * expired wait; it is shorter than the bound of the joins.
     */
    private static final long SHORT_LIMIT_MS = 2_000L;

    /**
     * The generation is at least this in every test: {@code Long.valueOf} need not return the
     * same object twice for it, so a leftover check that compared boxed generations by identity
     * would take a current thread for a leftover one.
     */
    private static final long MIN_GENERATION = 200L;

    /** The strategy the runtime of the test is set up with. */
    private RecordingStrategy strategy;
    /** Every thread the test started, joined by the clean-up. */
    private final List<Thread> started = new ArrayList<>();
    /** Every latch a thread of the test may wait for, released by the clean-up. */
    private final List<CountDownLatch> toRelease = new ArrayList<>();
    /** What the plain thread saw, in order. */
    private final List<String> seen = Collections.synchronizedList(new ArrayList<>());
    /** The limit of the reset's wait before the test, restored by the clean-up. */
    private long previousLimit;

    /**
     * Moves the generation to at least {@link #MIN_GENERATION}, sets the limit of the reset's
     * wait to {@link #SHORT_LIMIT_MS} and sets the runtime up with a fresh recording strategy.
     */
    @BeforeEach
    void setUp() {
        while (Generation.current() < MIN_GENERATION) {
            Generation.advance();
        }
        previousLimit = DeliveryWait.setLimit(SHORT_LIMIT_MS);
        DeliveryWait.clearExpired();
        strategy = new RecordingStrategy();
        JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
        strategy.base = Generation.current();
    }

    /**
     * Releases every latch, joins every thread the test started, restores the limit of the wait,
     * tears the runtime down, and checks that no thread of the test is alive.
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
        JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/jmc-report"));
        assertEquals(List.of(), alive, "threads alive after the test");
    }

    /**
     * Returns a latch that the clean-up releases if the test did not.
     *
     * @return the latch
     */
    private CountDownLatch latch() {
        CountDownLatch l = new CountDownLatch(1);
        toRelease.add(l);
        return l;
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
     * Starts a daemon thread that is no carrier.
     *
     * @param body what it runs
     * @return the thread
     */
    private Thread startPlain(Runnable body) {
        Thread t = new Thread(body, "plain");
        t.setDaemon(true);
        return start(t);
    }

    /**
     * Posts one event on the calling thread.
     *
     * @return {@code "returned"}, or the simple name of what the post threw
     */
    private static String post() {
        try {
            JmcRuntime.updateEvent(new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L));
            return "returned";
        } catch (Throwable t) {
            return t.getClass().getSimpleName();
        }
    }

    /**
     * Ends an iteration on a thread that carries nothing and waits for the end.
     *
     * @param iteration the iteration number
     */
    private void endIteration(int iteration) {
        Checker checker =
                start(new Checker("checker", () -> JmcRuntime.resetIteration(iteration)));
        assertTrue(joinBounded(checker), "resetIteration did not return");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        JmcRuntime.beginExecutionForTest();
    }

    /**
     * A plain thread that carries the current generation posts an event, which is delivered; the
     * iteration ends; its next post ends with {@link LeftoverThreadExit} and the strategy gets no
     * second event. The next end of an iteration then finds no delivery in progress.
     *
     * <p>Fails if {@link Generation#isLeftover} ignores the generation set by {@link
     * Generation#carry} (the second event is delivered), if it compares boxed values by identity
     * (the first is refused), or if {@link Generation#beginDelivery} keeps the read side of its
     * lock when it refuses such a thread (the wait of the second reset runs out and is counted).
     */
    @Test
    @Timeout(60)
    void refusedOnceTheGenerationHasMoved() {
        long g = Generation.current();
        CountDownLatch posted = latch();
        CountDownLatch moved = latch();
        Thread plain = startPlain(() -> {
            long before = Generation.carry(g);
            try {
                seen.add("current: " + post());
                posted.countDown();
                seen.add("reset seen: " + await(moved));
                seen.add("moved on: " + post());
            } finally {
                Generation.restore(before);
            }
        });
        assertTrue(await(posted), "the first post did not end");
        endIteration(0);
        moved.countDown();
        assertTrue(joinBounded(plain), "the plain thread did not end");
        endIteration(1);

        assertEquals(List.of("current: returned", "reset seen: true",
                        "moved on: LeftoverThreadExit"),
                List.copyOf(seen), "the posts of the plain thread");
        assertEquals(List.of("update-in", "update-out", "reset-in 1", "reset-out 1",
                        "reset-in 2", "reset-out 2"),
                strategy.snapshot(), "records of the strategy");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits: a delivery that was refused"
                + " or has returned must not keep the end of an iteration waiting");
    }

    /**
     * The strategy holds the event of a plain thread that carries the current generation while
     * the iteration ends. The reset must park in {@link Generation#awaitDeliveries()} without
     * having entered the strategy's reset; after the release the strategy sees the whole
     * delivery first, then the reset.
     *
     * <p>Fails if a delivery holds the read side only for a {@link GenerationCarrier}, if it
     * gives the read side back before the strategy has returned, or if the reset does not wait:
     * the strategy is then reset while the event is still in its callback.
     */
    @Test
    @Timeout(60)
    void resetWaitsForADeliveryInFlight() {
        DeliveryWait.setLimit(DeliveryWait.LONG_MS);
        long g = Generation.current();
        CountDownLatch hold = latch();
        strategy.updateHold = hold;
        Thread plain = startPlain(() -> {
            long before = Generation.carry(g);
            try {
                seen.add("post: " + post());
            } finally {
                Generation.restore(before);
            }
        });
        assertTrue(await(strategy.updateEntered), "updateEvent was not entered; posts: " + seen);

        Checker checker = start(new Checker("checker", () -> JmcRuntime.resetIteration(0)));
        boolean waiting = awaitWaitingIn(checker, "awaitDeliveries");
        String during = "reset waits: " + waiting + ", strategy reset entered: "
                + (strategy.resetEntered.getCount() == 0) + ", checker " + stateOf(checker);
        hold.countDown();
        assertTrue(joinBounded(plain), "the plain thread did not end");
        assertTrue(joinBounded(checker), "resetIteration did not return");

        assertEquals("reset waits: true, strategy reset entered: false, checker alive"
                + " TIMED_WAITING", during, "while the event of a thread carrying the current"
                + " generation was held in the strategy");
        assertEquals(List.of("post: returned"), List.copyOf(seen), "the post");
        assertEquals("returned", checker.outcome.get(), "resetIteration");
        assertEquals(List.of("update-in", "update-out", "reset-in 1", "reset-out 1"),
                strategy.snapshot(), "records of the strategy");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * A plain thread carries the current generation, the iteration ends, and the thread, now left
     * over, restores what it carried before: nothing. It is no longer left over, and its event is
     * delivered although the generation has moved.
     *
     * <p>Fails if {@link Generation#restore} keeps the carried generation, or stores {@link
     * GenerationCarrier#NONE} as if it were a generation instead of removing the value: the
     * thread stays left over and its event is refused.
     */
    @Test
    @Timeout(60)
    void acceptedAfterRestoreToNothingCarried() {
        long g = Generation.current();
        CountDownLatch carried = latch();
        CountDownLatch moved = latch();
        Thread plain = startPlain(() -> {
            long before = Generation.carry(g);
            seen.add("carried nothing before: " + (before == GenerationCarrier.NONE));
            carried.countDown();
            seen.add("reset seen: " + await(moved));
            seen.add("left over: " + Generation.isLeftover());
            Generation.restore(before);
            seen.add("left over after restore: " + Generation.isLeftover());
            seen.add("post: " + post());
        });
        assertTrue(await(carried), "the plain thread did not carry the generation");
        endIteration(0);
        moved.countDown();
        assertTrue(joinBounded(plain), "the plain thread did not end");
        endIteration(1);

        assertEquals(List.of("carried nothing before: true", "reset seen: true",
                        "left over: true", "left over after restore: false", "post: returned"),
                List.copyOf(seen), "what the plain thread saw");
        assertEquals(List.of("reset-in 1", "reset-out 1", "update-in", "update-out",
                        "reset-in 2", "reset-out 2"),
                strategy.snapshot(), "records of the strategy");
        assertEquals(0L, DeliveryWait.takeExpired(), "expired waits");
    }

    /**
     * A plain thread that carries, through {@link Generation#carry}, the generation current when
     * it was constructed, and posts one event.
     */
    static class CarryingPoster extends Thread {
        /** The generation to carry. */
        private final long generation = Generation.current();
        /** The event to post, built before the windows. */
        private final JmcRuntimeEvent event =
                new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L);
        /** How the post ended: {@code "returned"} or the simple name of what it threw. */
        volatile String outcome = "not run";

        /**
         * Creates a daemon poster.
         *
         * @param name the thread name
         */
        CarryingPoster(String name) {
            super(name);
            setDaemon(true);
        }

        /**
         * The step under test: posts the event.
         *
         * @throws Exception what the post throws
         */
        void post() throws Exception {
            JmcRuntime.updateEvent(event);
        }

        @Override
        public void run() {
            long before = Generation.carry(generation);
            try {
                post();
                outcome = "returned";
            } catch (Throwable t) {
                outcome = t.getClass().getSimpleName();
            } finally {
                Generation.restore(before);
            }
        }
    }

    /**
     * A poster that posts nothing: it naps until {@link #go} and then throws. The child runs it
     * before window 1, so that what starting, watching and joining a poster, {@code carry} and
     * {@code restore} load is loaded by then; it makes no leftover check.
     */
    static final class CarryingRehearsal extends CarryingPoster {
        /** Set to let {@link #nap} return. */
        volatile boolean go;
        /** Thrown at the end of {@link #post}; created before the rehearsal. */
        private final DeliveryClassLoadTest.RehearsalFailure failure =
                new DeliveryClassLoadTest.RehearsalFailure();

        /** Creates the daemon rehearsal poster. */
        CarryingRehearsal() {
            super("rehearsal");
        }

        @Override
        void post() throws Exception {
            nap();
            throw failure;
        }

        /**
         * Sleeps in steps of 1 ms until {@link #go}.
         *
         * @throws InterruptedException if interrupted
         */
        void nap() throws InterruptedException {
            while (!go) {
                Thread.sleep(1);
            }
        }
    }

    /**
     * The program of the child JVM of {@link #noClassLoadedWhileCarryingThreadsDeliver}. Its
     * waits are bounded by the helpers of {@link DeliveryClassLoadTest.Child}, which end the
     * child with {@link DeliveryClassLoadTest#STUCK_EXIT}.
     */
    static final class CarryingChild {
        /** Not instantiated. */
        private CarryingChild() {}

        /**
         * Runs the scenario and prints {@code RESULT} with the outcomes of the posters a, c, d
         * and f.
         *
         * @param args unused
         * @throws Exception if a marker class cannot be loaded or a join is interrupted
         */
        public static void main(String[] args) throws Exception {
            DeliveryClassLoadTest.SpinStrategy s = new DeliveryClassLoadTest.SpinStrategy();
            Configurator.setLevel(JmcRuntime.class.getName(), Level.OFF);
            JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(s).build());
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                if (t.getClass().getName().endsWith("Scheduler$SchedulerThread")) {
                    long idle = System.nanoTime() + DeliveryClassLoadTest.CHILD_BOUND_NANOS;
                    while (t.getState() != Thread.State.WAITING) {
                        if (System.nanoTime() - idle >= 0) {
                            DeliveryClassLoadTest.Child.stuck("the scheduler thread is not idle");
                        }
                        Thread.onSpinWait();
                    }
                }
            }
            // One uncontended reset and one delivery, so that the reset's own work and the call
            // of the strategy load nothing later. The delivery is made by a GenerationCarrier:
            // the first leftover check of a thread that called carry falls into window 1.
            DeliveryClassLoadTest.Resetter r0 = new DeliveryClassLoadTest.Resetter();
            r0.start();
            DeliveryClassLoadTest.Child.joinOrStuck(r0);
            JmcRuntime.beginExecutionForTest();
            DeliveryClassLoadTest.Poster g0 = new DeliveryClassLoadTest.Poster("g0");
            g0.start();
            DeliveryClassLoadTest.Child.joinOrStuck(g0);
            s.inside.set(0);
            CarryingPoster a = new CarryingPoster("a");
            CarryingPoster c = new CarryingPoster("c");
            CarryingPoster d = new CarryingPoster("d");
            DeliveryClassLoadTest.Resetter r = new DeliveryClassLoadTest.Resetter();
            ClassLoader l = CarryingChild.class.getClassLoader();
            String gen = Generation.class.getName();
            CarryingRehearsal h = new CarryingRehearsal();
            Class.forName(DeliveryClassLoadTest.MARKERS + "Warmup", true, l);
            h.start();
            DeliveryClassLoadTest.Child.spinUntilWaitingIn(
                    h, CarryingRehearsal.class.getName(), "nap");
            h.go = true;
            DeliveryClassLoadTest.Child.joinOrStuck(h);
            if (!h.outcome.equals("RehearsalFailure")) {
                DeliveryClassLoadTest.Child.stuck("the rehearsal ended with " + h.outcome);
            }

            Class.forName(DeliveryClassLoadTest.MARKERS + "Begin", true, l);
            a.start();
            long deadline = System.nanoTime() + DeliveryClassLoadTest.CHILD_BOUND_NANOS;
            while (s.inside.get() < 1) {
                if (System.nanoTime() - deadline >= 0) {
                    DeliveryClassLoadTest.Child.stuck("a not seen inside the strategy");
                }
                Thread.onSpinWait();
            }
            r.start();
            DeliveryClassLoadTest.Child.spinUntilWaitingIn(r, gen, "awaitDeliveries");
            c.start();
            DeliveryClassLoadTest.Child.spinUntilWaitingIn(c, gen, "beginDelivery");
            Class.forName(DeliveryClassLoadTest.MARKERS + "Middle", true, l);
            s.release = true;
            DeliveryClassLoadTest.Child.joinOrStuck(a);
            DeliveryClassLoadTest.Child.joinOrStuck(c);
            DeliveryClassLoadTest.Child.joinOrStuck(r);
            JmcRuntime.beginExecutionForTest();
            Class.forName(DeliveryClassLoadTest.MARKERS + "End", true, l);
            CarryingPoster f = new CarryingPoster("f");
            Class.forName(DeliveryClassLoadTest.MARKERS + "Third", true, l);
            d.start();
            DeliveryClassLoadTest.Child.joinOrStuck(d);
            f.start();
            DeliveryClassLoadTest.Child.joinOrStuck(f);
            Class.forName(DeliveryClassLoadTest.MARKERS + "Last", true, l);
            System.out.println("RESULT " + a.outcome + " " + c.outcome + " " + d.outcome + " "
                    + f.outcome);
            JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/jmc-report"));
            System.exit(0);
        }
    }

    /**
     * In a cold JVM no class is loaded or initialised while plain threads that carry a generation
     * go through the delivery gate. The child logs class loading and initialization; marker
     * classes cut the log into three windows. Window 1: a is inside the strategy, the reset waits
     * for it, and c, whose generation has just passed, waits behind the reset. Window 2: a
     * returns, the reset runs on, c is refused. Window 3: d, of the passed generation, is refused
     * with the lock free, and f, of the new one, is delivered. Everything else the windows run
     * has been run before window 1.
     *
     * <p>Fails if the leftover check of a thread that called {@link Generation#carry}, its exit
     * or its use of the lock needs a class that {@code Generation.init()} did not load and
     * initialise, for example if {@code init()} no longer creates a {@link LeftoverThreadExit},
     * or if the check of a carried value went through a helper class of its own.
     *
     * @throws Exception if the child cannot be started or its output read
     */
    @Test
    @Timeout(120)
    void noClassLoadedWhileCarryingThreadsDeliver() throws Exception {
        File out = Files.createTempFile("carried-class-load", ".log").toFile();
        out.deleteOnExit();
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Process child = new ProcessBuilder(javaBin, "-Xlog:class+load=info,class+init=info",
                "-D" + DeliveryWait.PROPERTY + "=" + DeliveryWait.LONG_MS, "-cp",
                System.getProperty("java.class.path"), CarryingChild.class.getName())
                .redirectErrorStream(true).redirectOutput(out).start();
        boolean ended;
        try {
            ended = child.waitFor(60, TimeUnit.SECONDS);
        } finally {
            child.destroyForcibly();
        }
        assertTrue(ended, "the child JVM did not end within 60 s");
        List<String> lines = Files.readAllLines(out.toPath());
        assertEquals(0, child.exitValue(), "exit value of the child; last lines: "
                + lines.subList(Math.max(0, lines.size() - 20), lines.size()));

        int begin = DeliveryClassLoadTest.indexOfLoad(lines, Begin.class.getName());
        int middle = DeliveryClassLoadTest.indexOfLoad(lines, Middle.class.getName());
        int end = DeliveryClassLoadTest.indexOfLoad(lines, End.class.getName());
        int third = DeliveryClassLoadTest.indexOfLoad(lines, Third.class.getName());
        int last = DeliveryClassLoadTest.indexOfLoad(lines, Last.class.getName());
        assertTrue(0 <= begin && begin < middle && middle < end && end < third && third < last,
                "marker lines at " + begin + ", " + middle + ", " + end + ", " + third + ", "
                        + last);
        assertTrue(DeliveryClassLoadTest.hasInitRecord(
                        lines, begin, middle, Begin.class.getName()),
                "no [class,init] record of the marker that opens window 1: initialization is not"
                        + " observed on this JDK");
        assertTrue(lines.contains(
                        "RESULT returned LeftoverThreadExit LeftoverThreadExit returned"),
                "outcomes of the posters a, c, d, f; last lines: "
                        + lines.subList(Math.max(0, lines.size() - 20), lines.size()));
        assertEquals("window 1: [], window 2: [], window 3: []",
                "window 1: " + DeliveryClassLoadTest.offending(
                                lines, begin, middle, Begin.class.getName())
                        + ", window 2: " + DeliveryClassLoadTest.offending(
                                lines, middle, end, Middle.class.getName())
                        + ", window 3: " + DeliveryClassLoadTest.offending(
                                lines, third, last, Third.class.getName()),
                "classes loaded or initialised while threads carrying a generation delivered");
    }
}
