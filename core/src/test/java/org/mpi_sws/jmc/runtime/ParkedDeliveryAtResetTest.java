package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.BOUND_MS;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A task that is parked inside its own delivery when the iteration ends, with the existing {@link
 * RandomSchedulingStrategy} (seed 42) in a real check, and the bounded wait of the reset set to
 * {@value #LIMIT_MS} ms.
 *
 * <p>Program of every iteration: main takes lock {@code held} and never releases it; it creates a
 * {@link Probe} and a lock {@code target} that stands for the probe, starts task t, and yields
 * until the probe reports that t is inside it. Task t calls {@code target.lock()}. In the delivery
 * of that acquisition program code of the probe runs on t: (a) its {@code hashCode}, called by the
 * lock tracker of the strategy ({@code TrackLocks}), or (b) its {@code jmcToString}, called by the
 * debug log line of {@link JmcRuntime#updateEvent} with that logger at DEBUG. The probe then calls
 * {@code held.lock()}, so t enters the runtime again and parks, blocked, inside its first
 * delivery. Only main can run; it ends, and the checker ends the iteration while t is parked.
 *
 * <p>Derived: the reset moves the generation and waits for t's delivery, which cannot end, since
 * t is released only later in the same reset, when the task manager is reset. So every reset's
 * wait runs out and is counted; the reset goes on, t resumes left over, its delivery ends, and
 * every iteration runs; t itself ends with a {@link LeftoverThreadExit} at the latest at its next
 * runtime entry. Each reset's wait runs out exactly once (t of the next iteration cannot end
 * before that reset either). The tear-down comes after the last reset has released the last t,
 * but nothing joins t, so the tear-down's own wait runs out if t's unwinding outlasts the limit.
 * The run therefore ends as a run without the wait does (the check passes), and the tear-down
 * logs exactly one warning, the exact text for a count in {@link #EXPIRED_COUNTS}, the limit and
 * the system property, and leaves the count at zero. A program whose task does not park inside
 * a delivery logs no such warning. The check is bounded by {@code 6 * BOUND_MS}.
 */
class ParkedDeliveryAtResetTest {

    /** Iterations of each check. */
    private static final int ITERATIONS = 4;

    /** Seed of the random strategy. */
    private static final long SEED = 42L;

    /** The limit of the bounded wait during a check, in milliseconds. */
    private static final long LIMIT_MS = 500L;

    /** What the task does inside the delivery of {@code target.lock()}. */
    enum Mode {
        /** The probe's {@code hashCode}, called by the lock tracker, parks the task. */
        HASH,
        /** The probe's {@code jmcToString}, called by the debug log line, parks the task. */
        LOG,
        /** Nothing parks: the task takes and releases {@code target} and ends. */
        PLAIN
    }

    /**
     * The object a lock stands for. The first call of {@link #hashCode} (mode {@code hash}) or of
     * {@link #jmcToString} (mode {@code log}) on {@link #task} records the caller and calls
     * {@code held.lock()}, which parks the task; every other call returns at once.
     */
    public static final class Probe {
        /** The lock main holds for the whole iteration. */
        private final JmcReentrantLock held;
        /** Whether {@link #hashCode} ({@code true}) or {@link #jmcToString} acts. */
        private final boolean viaHash;
        /** Cleared by the call that acts. */
        private final AtomicBoolean armed = new AtomicBoolean(true);
        /** The only thread on which the probe acts; {@code null} for a probe that never acts. */
        volatile Thread task;
        /** Set by the acting call before it parks. */
        volatile boolean inside;
        /** What the acting call saw, in order. */
        final List<String> notes = Collections.synchronizedList(new ArrayList<>());

        /**
         * Creates a probe.
         *
         * @param held the lock main holds
         * @param viaHash whether {@code hashCode} acts; otherwise {@code jmcToString} acts
         */
        Probe(JmcReentrantLock held, boolean viaHash) {
            this.held = held;
            this.viaHash = viaHash;
        }

        @Override
        public int hashCode() {
            if (viaHash) {
                act();
            }
            return System.identityHashCode(this);
        }

        @Override
        public boolean equals(Object o) {
            return this == o;
        }

        /**
         * The name {@code JmcObject.handleToString} looks up to print a lock's instance.
         *
         * @return a fixed name
         */
        public String jmcToString() {
            if (!viaHash) {
                act();
            }
            return "probe";
        }

        /**
         * On the first call on {@link #task}: records whether the strategy's lock tracker and
         * the event formatter are on the stack, then takes {@code held} and records how that
         * ended and whether the task is left over then. Rethrows what {@code held.lock()} threw.
         */
        private void act() {
            if (Thread.currentThread() != task || !armed.compareAndSet(true, false)) {
                return;
            }
            boolean tracker = false;
            boolean log = false;
            for (StackTraceElement f : new Throwable().getStackTrace()) {
                tracker |= f.getClassName().endsWith(".TrackLocks");
                log |= f.getMethodName().equals("handleToString");
            }
            notes.add("tracker: " + tracker + ", log: " + log);
            inside = true;
            try {
                held.lock();
                notes.add("inner lock returned, leftover " + Generation.isLeftover());
            } catch (Throwable t) {
                notes.add("inner lock " + t.getClass().getSimpleName() + ", leftover "
                        + Generation.isLeftover());
                throw t;
            }
        }
    }

    /** Collects the formatted messages of the WARN events it receives. */
    static final class WarnCapture extends AbstractAppender {
        /** The formatted messages, in order. */
        final List<String> warnings = Collections.synchronizedList(new ArrayList<>());

        /** Creates a capture that is not yet started. */
        WarnCapture() {
            super("parked-delivery-warnings", null, null, true, Property.EMPTY_ARRAY);
        }

        @Override
        public void append(LogEvent event) {
            if (event.getLevel() == Level.WARN) {
                warnings.add(event.getMessage().getFormattedMessage());
            }
        }
    }

    /**
     * Runs one check of the program with the random strategy, the limit {@value #LIMIT_MS} ms,
     * the logger of {@link JmcRuntime} at {@code level}, and a capture of that logger's warnings.
     * Restores the limit, the level and the logger's appenders afterwards.
     *
     * @param mode what the task does inside its delivery
     * @param level the level of the logger of {@link JmcRuntime} during the check
     * @return the description of the run compared by the tests
     * @throws Exception if the checker configuration is invalid
     */
    private static String runProgram(Mode mode, Level level) throws Exception {
        return runProgram(mode, level, true);
    }

    /**
     * As {@link #runProgram(Mode, Level)}, but sets the count of expired waits to zero before the
     * check only if {@code clearFirst}.
     *
     * @param mode what the task does inside its delivery
     * @param level the level of the logger of {@link JmcRuntime} during the check
     * @param clearFirst whether the test zeroes the count before the check
     * @return the description of the run compared by the tests
     * @throws Exception if the checker configuration is invalid
     */
    private static String runProgram(Mode mode, Level level, boolean clearFirst)
            throws Exception {
        String loggerName = JmcRuntime.class.getName();
        Level previousLevel = LogManager.getLogger(loggerName).getLevel();
        long previousLimit = DeliveryWait.setLimit(LIMIT_MS);
        if (clearFirst) {
            DeliveryWait.clearExpired();
        }
        Configurator.setLevel(loggerName, level);
        org.apache.logging.log4j.core.Logger core =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(loggerName);
        WarnCapture capture = new WarnCapture();
        capture.start();
        core.addAppender(capture);
        try {
            String run = runProgram(mode);
            String after = DeliveryWait.present() ? String.valueOf(DeliveryWait.takeExpired())
                    : "no bounded wait";
            return run + "\n" + describe(capture.warnings) + "\nexpired waits after the run: "
                    + after;
        } finally {
            core.removeAppender(capture);
            capture.stop();
            Configurator.setLevel(loggerName, previousLevel);
            DeliveryWait.restore(previousLimit);
        }
    }

    /**
     * Describes the captured warnings: how many, and whether the count at the start of the only
     * one lies in {@link #EXPIRED_COUNTS} and the whole text is the exact warning for that count
     * and the limit {@value #LIMIT_MS} ({@link DeliveryWait#warning}); the text itself only if
     * not.
     *
     * @param warnings the captured warnings
     * @return the description
     */
    private static String describe(List<String> warnings) {
        List<String> copy;
        synchronized (warnings) {
            copy = new ArrayList<>(warnings);
        }
        String out = "warnings: " + copy.size();
        if (copy.size() == 1) {
            String w = copy.get(0);
            Matcher m = LEADING_NUMBER.matcher(w);
            long n = m.find() ? Long.parseLong(m.group(1)) : -1L;
            out += "\ncount in " + EXPIRED_COUNTS + ": " + EXPIRED_COUNTS.contains(n)
                    + ", text exact for that count: " + w.equals(DeliveryWait.warning(n, LIMIT_MS));
            if (!EXPIRED_COUNTS.contains(n) || !w.equals(DeliveryWait.warning(n, LIMIT_MS))) {
                out += "\n" + w;
            }
        } else if (!copy.isEmpty()) {
            out += "\n" + copy;
        }
        return out;
    }

    /** The number at the start of a warning, which is the count of expired waits. */
    private static final Pattern LEADING_NUMBER = Pattern.compile("^(\\d+)\\D");

    /**
     * The possible counts of expired waits in a run whose task parks inside a delivery in every
     * iteration: one per iteration reset ({@value #ITERATIONS}), plus one if the tear-down's own
     * wait runs out as well. That second wait races with the unwinding of the last task, which the
     * last reset released but did not join; on a loaded machine the unwinding can outlast the
     * limit.
     */
    private static final Set<Long> EXPIRED_COUNTS =
            Set.of((long) ITERATIONS, (long) ITERATIONS + 1);

    /**
     * Runs one check of the program.
     *
     * @param mode what the task does inside its delivery
     * @return the description of the run without the warnings
     * @throws Exception if the checker configuration is invalid
     */
    private static String runProgram(Mode mode) throws Exception {
        AtomicInteger bodies = new AtomicInteger();
        List<Probe> probes = Collections.synchronizedList(new ArrayList<>());
        List<Thread> tasks = Collections.synchronizedList(new ArrayList<>());
        List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
        Runnable body = () -> {
            bodies.incrementAndGet();
            JmcReentrantLock held = new JmcReentrantLock();
            held.lock();
            Probe probe = new Probe(held, mode == Mode.HASH);
            JmcReentrantLock target = new JmcReentrantLock(probe);
            AtomicBoolean done = new AtomicBoolean();
            JmcThread t = new JmcThread(() -> {
                try {
                    target.lock();
                    if (mode == Mode.PLAIN) {
                        target.unlock();
                    }
                    outcomes.add("returned");
                } catch (Throwable e) {
                    outcomes.add(e.getClass().getSimpleName());
                    if (e instanceof LeftoverThreadExit) {
                        throw (LeftoverThreadExit) e;
                    }
                } finally {
                    done.set(true);
                }
            });
            if (mode != Mode.PLAIN) {
                probe.task = t;
            }
            probes.add(probe);
            tasks.add(t);
            t.start();
            while (mode == Mode.PLAIN ? !done.get() : !probe.inside) {
                JmcRuntime.yield();
            }
        };
        Throwable result = check(body);
        List<String> alive = new ArrayList<>();
        synchronized (tasks) {
            for (Thread t : tasks) {
                if (!joinBounded(t)) {
                    alive.add(t.getName());
                }
            }
        }
        List<String> notes = new ArrayList<>();
        synchronized (probes) {
            for (Probe p : probes) {
                notes.add(String.join("; ", p.notes));
            }
        }
        return "check: " + (result == null ? "passed" : result) + "\nbodies: " + bodies.get()
                + "\ntasks alive: " + alive + "\ntask outcomes: " + sorted(outcomes)
                + "\nprobe notes: " + notes;
    }

    /**
     * Returns a sorted copy.
     *
     * @param l the list
     * @return the sorted copy
     */
    private static List<String> sorted(List<String> l) {
        synchronized (l) {
            return l.stream().sorted().toList();
        }
    }

    /**
     * Runs a check of {@code body} on a daemon thread, bounded by {@code 6 * BOUND_MS}.
     *
     * @param body the program
     * @return {@code null} if the check passed, what it ended with otherwise, or the {@link
     *     TimeoutException} of the bound
     * @throws Exception if the checker configuration is invalid
     */
    private static Throwable check(Runnable body) throws Exception {
        JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .numIterations(ITERATIONS)
                .strategyConstructor(c -> new RandomSchedulingStrategy(
                        SEED, "build/test-results/jmc-report"))
                .build());
        ExecutorService runner = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "parked-delivery-checker");
            t.setDaemon(true);
            return t;
        });
        try {
            Future<?> f = runner.submit(() -> {
                checker.check(new JmcFunctionalTestTarget("parked-delivery", () -> body.run()));
                return null;
            });
            try {
                f.get(6 * BOUND_MS, TimeUnit.MILLISECONDS);
                return null;
            } catch (ExecutionException e) {
                return e.getCause();
            } catch (TimeoutException | InterruptedException e) {
                return e;
            }
        } finally {
            runner.shutdownNow();
        }
    }

    /**
     * The expected description of a run whose task parks inside its delivery, with {@code inner}
     * the allowed probe note of one iteration.
     *
     * @param path the first probe note
     * @param inner how the inner {@code held.lock()} ended
     * @return the description
     */
    private static String expected(String path, String inner) {
        List<String> notes = new ArrayList<>();
        for (int i = 0; i < ITERATIONS; i++) {
            notes.add(path + "; " + inner);
        }
        List<String> outcomes = Collections.nCopies(ITERATIONS, "LeftoverThreadExit");
        return "check: passed\nbodies: " + ITERATIONS + "\ntasks alive: []\ntask outcomes: "
                + outcomes + "\nprobe notes: " + notes + "\nwarnings: 1\ncount in "
                + EXPIRED_COUNTS + ": true, text exact for that count: true"
                + "\nexpired waits after the run: 0";
    }

    /**
     * Asserts that {@code observed} is one of the two allowed descriptions: the inner {@code
     * held.lock()} of the released task either returns (it ends at its next runtime entry) or
     * throws the exit itself; in both cases the task is left over when it resumes.
     *
     * @param path the first probe note
     * @param observed the description of the run
     */
    private static void assertRun(String path, String observed) {
        Set<String> allowed = Set.of(
                expected(path, "inner lock returned, leftover true"),
                expected(path, "inner lock LeftoverThreadExit, leftover true"));
        assertTrue(allowed.contains(observed), "expected one of\n"
                + String.join("\n--- or\n", allowed) + "\n--- got\n" + observed);
    }

    /**
     * (a) The lock tracker of the random strategy calls the probe's {@code hashCode}, which parks
     * the task inside its delivery; every reset's wait runs out; the check passes, runs every
     * iteration, and the tear-down logs one warning with a count in {@link #EXPIRED_COUNTS}. The
     * logger of {@link JmcRuntime} is at INFO so that only the tracker reaches the probe.
     */
    @Test
    @Timeout(120)
    void hashCodeOfALockParksInsideTheTracker() throws Exception {
        assertRun("tracker: true, log: false", runProgram(Mode.HASH, Level.INFO));
    }

    /**
     * (b) With the logger of {@link JmcRuntime} at DEBUG, the debug log line of {@code
     * updateEvent} formats the event and calls the probe's {@code jmcToString}, which parks the
     * task inside its delivery before the strategy is called; as (a) otherwise.
     */
    @Test
    @Timeout(120)
    void toStringInTheDebugLogParksInsideTheDelivery() throws Exception {
        assertRun("tracker: false, log: true", runProgram(Mode.LOG, Level.DEBUG));
    }

    /**
     * The same program without a task that parks inside a delivery: the check passes, every task
     * returns, no wait runs out, and no warning is logged.
     */
    @Test
    @Timeout(120)
    void noParkedDelivery_noWarning() throws Exception {
        List<String> notes = Collections.nCopies(ITERATIONS, "");
        List<String> outcomes = Collections.nCopies(ITERATIONS, "returned");
        assertEquals("check: passed\nbodies: " + ITERATIONS + "\ntasks alive: []\ntask outcomes: "
                        + outcomes + "\nprobe notes: " + notes + "\nwarnings: 0"
                        + "\nexpired waits after the run: 0",
                runProgram(Mode.PLAIN, Level.INFO), "a run without a delivery that outlasts the"
                        + " limit");
    }

    /**
     * The set-up of a run starts the count of expired waits at zero. First an expired wait is
     * left behind before any tear-down: the runtime is set up with a recording strategy that holds
     * the delivery of a carrier, the limit is {@value #LIMIT_MS} ms, and {@code resetIteration}
     * returns while the delivery is still held (shown by the strategy's records at its return:
     * the reset came before the end of the delivery, so the wait ran out and was counted). The
     * first set-up is then torn down while the delivery is still held; since the tear-down itself
     * takes the count (its own wait runs out too), an expired wait is left behind again after it:
     * a direct call of {@link Generation#awaitDeliveries()} while the delivery is still held runs
     * out and is counted. Only then is the delivery released. Then, without zeroing the count, a
     * check of the program without a parked delivery runs: it must log no warning, as {@link
     * #noParkedDelivery_noWarning}.
     */
    @Test
    @Timeout(120)
    void countStartsAtZeroForARun() throws Exception {
        assertTrue(DeliveryWait.present(), "Generation.setDeliveryWaitMillis does not exist: the"
                + " iteration reset has no bounded wait for deliveries");
        EventInFlightAtResetTest.RecordingStrategy strategy =
                new EventInFlightAtResetTest.RecordingStrategy();
        CountDownLatch hold = new CountDownLatch(1);
        strategy.updateHold = hold;
        long previous = DeliveryWait.setLimit(LIMIT_MS);
        DeliveryWait.clearExpired();
        EventInFlightAtResetTest.Carrier carrier = null;
        List<String> atReturn;
        String leftBehind;
        try {
            JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
            carrier = new EventInFlightAtResetTest.Carrier("held-carrier",
                    new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L));
            carrier.start();
            assertTrue(LeftoverSupport.await(strategy.updateEntered), "updateEvent not entered");
            JmcRuntime.resetIteration(0);
            atReturn = strategy.snapshot();
            try {
                JmcRuntime.tearDown(new JmcModelCheckerReport("build/test-results/jmc-report"));
            } finally {
                // the tear-down took the count; leave one expired wait behind again
                leftBehind = "taken after the tear-down: " + DeliveryWait.takeExpired()
                        + ", wait while still held: " + DeliveryWait.awaitDeliveries()
                        + ", carrier alive: " + carrier.isAlive();
            }
        } finally {
            hold.countDown();
            DeliveryWait.restore(previous);
        }
        assertTrue(joinBounded(carrier), "the held carrier did not end after its release");
        assertEquals(List.of("update-in", "reset-in 1", "reset-out 1"), atReturn, "records when"
                + " resetIteration returned: the reset must have gone on while the delivery was"
                + " held, so that one expired wait is left behind");
        assertEquals("taken after the tear-down: 0, wait while still held: false, carrier alive:"
                + " true", leftBehind, "after the tear-down of the first set-up, one expired wait"
                + " must be left behind for the next set-up");
        List<String> notes = Collections.nCopies(ITERATIONS, "");
        List<String> outcomes = Collections.nCopies(ITERATIONS, "returned");
        assertEquals("check: passed\nbodies: " + ITERATIONS + "\ntasks alive: []\ntask outcomes: "
                        + outcomes + "\nprobe notes: " + notes + "\nwarnings: 0"
                        + "\nexpired waits after the run: 0",
                runProgram(Mode.PLAIN, Level.INFO, false), "a run without a delivery that"
                        + " outlasts the limit, after an expired wait left behind by a direct wait"
                        + " for the deliveries after the tear-down: the set-up must start the"
                        + " count at zero");
    }

    /**
     * Two runs of (a) with the same seed are each one of the allowed descriptions and give the
     * same description, warnings included. The description states whether the count lies in
     * {@link #EXPIRED_COUNTS}, not the count itself, since whether the tear-down's own wait runs
     * out depends on the load of the machine, not on the seed.
     */
    @Test
    @Timeout(240)
    void sameSeedSameRun() throws Exception {
        String first = runProgram(Mode.HASH, Level.INFO);
        String second = runProgram(Mode.HASH, Level.INFO);
        assertRun("tracker: true, log: false", first);
        assertRun("tracker: true, log: false", second);
        assertEquals(first, second, "two runs with seed " + SEED);
    }
}
