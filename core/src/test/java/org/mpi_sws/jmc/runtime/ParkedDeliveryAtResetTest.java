package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.BOUND_MS;
import static org.mpi_sws.jmc.runtime.LeftoverSupport.joinBounded;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configurator;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A task that is parked inside its own delivery when the iteration ends, with a {@link
 * RandomSchedulingStrategy} (seed 42; in case (a) its subclass {@link ParkingStrategy}) in a real
 * check, and the bounded wait of the reset set to {@value #LIMIT_MS} ms.
 *
 * <p>Program of every iteration: main takes lock {@code held} and never releases it; it creates a
 * {@link Probe} and a lock {@code target} that stands for the probe, starts task t, and yields
 * until the probe reports that t is inside it. Task t calls {@code target.lock()}. In the delivery
 * of that acquisition the probe is called on t: (a) by {@link ParkingStrategy#updateEvent}, before
 * it hands the event to the random strategy, so that t holds no lock of the strategy or of its
 * trackers, or (b) by the debug log line of {@link JmcRuntime#updateEvent}, with that logger at
 * DEBUG, which calls its {@code jmcToString}. The probe then calls {@code held.lock()}, so t
 * enters the runtime again and parks, blocked, inside the delivery of the acquisition. Only main
 * can run; it waits until t waits for its future ({@link #awaitParked}) and ends, and the checker
 * ends the iteration while t is parked.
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
 * a delivery logs no such warning. No thread of a run may end with a delivery it began and did not
 * end ({@link #endOpenDeliveries}), and after every run no delivery may be in progress ({@link
 * #deliveryInProgress}). The check is bounded by {@code 6 * BOUND_MS}; if it does not end by then,
 * the run is recorded as failed and its threads are ended as far as possible ({@link #cleanUp}).
 *
 * <p>A delivery that a thread began and did not end before the thread itself ended would stay in
 * progress for the life of the JVM, which other test classes share: no other thread can end it.
 * So every thread of this class that makes deliveries (the tasks, the thread that runs the check
 * and with it main, and the carrier of {@link #countStartsAtZeroForARun}) records as its last step
 * how many it has left open, which fails the test, and then ends them; the tests that follow run
 * on a runtime without them.
 *
 * <p>Limit: this step does not reach a thread that never returns to it, such as one that stays
 * parked or loops inside the runtime, nor a delivery that a task makes after its {@code run()} has
 * ended (the halt event of the uncaught-exception handler of {@link JmcThread}). What such a thread
 * leaves behind is reported, and the later tests of this class do not run on it ({@link
 * #refuseWhatIsLeftBehind}); it is not removed, and test classes that run later in the JVM meet it.
 */
class ParkedDeliveryAtResetTest {

    /** Iterations of each check. */
    private static final int ITERATIONS = 4;

    /** Seed of the random strategy. */
    private static final long SEED = 42L;

    /** Where the strategy would write its replay files. */
    private static final String REPORT_PATH = "build/test-results/jmc-report";

    /** The limit of the bounded wait during a check, in milliseconds. */
    private static final long LIMIT_MS = 500L;

    /** What {@link #deliveryInProgress} returns if no delivery is in progress. */
    private static final String NONE = "none";

    /** What {@link #deliveryInProgress} returns if its wait ran out. */
    private static final String NOT_ENDED = "one that was not ended";

    /** The test that runs now; set by {@link #refuseWhatIsLeftBehind}. */
    private static volatile String currentTest = "unknown test";

    /** Which test of this class left what behind; {@code null} if none did. */
    private static volatile String leftBehindBy;

    /**
     * Fails before the test starts if it would run on what an earlier test left behind: at once if
     * a test of this class recorded a delivery in progress or a live thread ({@link
     * #recordLeftBehind}), otherwise if a delivery is in progress now, whatever test in this JVM
     * began it.
     *
     * <p>No run is active here, so on a correct runtime no delivery is in progress, except for a
     * moment if a thread of an earlier test is still ending. The look therefore uses a limit of its
     * own, {@code BOUND_MS / 2}, whatever limit is set, and restores that one; it ends before
     * {@link #deliveryInProgress} stops waiting for it. An interrupt of the calling thread is held
     * back meanwhile. The count of expired waits is zero afterwards. Without the bounded wait in
     * the runtime there is nothing to look with, and the tests report that themselves.
     *
     * @param info names the test
     */
    @BeforeEach
    void refuseWhatIsLeftBehind(TestInfo info) {
        if (leftBehindBy != null) {
            fail("not run: the earlier test " + leftBehindBy + "; this leftover, not the test "
                    + info.getDisplayName() + ", is the cause of this failure");
        }
        currentTest = info.getDisplayName();
        if (!DeliveryWait.present()) {
            return;
        }
        boolean interrupted = Thread.interrupted();
        long previousLimit = DeliveryWait.setLimit(BOUND_MS / 2);
        String found;
        try {
            found = deliveryInProgress();
        } finally {
            DeliveryWait.clearExpired();
            DeliveryWait.restore(previousLimit);
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        if (found.equals(NOT_ENDED)) {
            fail("not run: a delivery was already in progress before the test " + currentTest
                    + " began; an earlier test in this JVM left it behind, and that, not this test,"
                    + " is the cause of this failure");
        }
        assertEquals(NONE, found, "not run: the look for a delivery in progress before the test "
                + currentTest + " began had no result");
    }

    /**
     * Records that the current test left something behind, so that no later test of this class runs
     * on it.
     *
     * @param what what was left
     */
    private static void recordLeftBehind(String what) {
        leftBehindBy = currentTest + " left behind: " + what;
    }

    /**
     * The last step of every thread of this class that makes deliveries, run on that thread when
     * its own frames have left every delivery: records how many deliveries the thread has begun
     * and not ended, and only then ends them, which no other thread can do. Does nothing if there
     * is none. It touches only the calling thread's own holds of the lock that stands for the
     * deliveries, so a delivery of another thread stays in progress. Throws nothing, so that the
     * thread ends as it would without this step; if the holds cannot be read, that is recorded.
     *
     * @param leftOpen receives the number of deliveries and the name of the thread
     */
    private static void endOpenDeliveries(List<String> leftOpen) {
        String thread = Thread.currentThread().getName();
        try {
            Field field = Generation.class.getDeclaredField("DELIVERY");
            field.setAccessible(true);
            ReentrantReadWriteLock deliveries = (ReentrantReadWriteLock) field.get(null);
            int open = deliveries.getReadHoldCount();
            if (open == 0) {
                return;
            }
            leftOpen.add(open + " by " + thread);
            for (int i = 0; i < open; i++) {
                deliveries.readLock().unlock();
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            leftOpen.add("unknown for " + thread + ", " + e);
        }
    }

    /**
     * A task whose thread ends with {@link #endOpenDeliveries}. The step follows the whole {@code
     * run()} of {@link JmcThread}, so it covers the start and finish events of the task as well as
     * its body, and it runs also if the task ends before its body starts.
     */
    static final class Task extends JmcThread {
        /** Receives what the thread has left open. */
        private final List<String> leftOpen;

        /**
         * Creates a task.
         *
         * @param body the body of the task
         * @param leftOpen receives what the thread has left open
         */
        Task(Runnable body, List<String> leftOpen) {
            super(body);
            this.leftOpen = leftOpen;
        }

        @Override
        public void run() {
            try {
                super.run();
            } finally {
                endOpenDeliveries(leftOpen);
            }
        }
    }

    /** What the task does inside the delivery of {@code target.lock()}. */
    enum Mode {
        /** The probe, called by {@link ParkingStrategy#updateEvent}, parks the task. */
        STRATEGY,
        /** The probe's {@code jmcToString}, called by the debug log line, parks the task. */
        LOG,
        /** Nothing parks: the task takes and releases {@code target} and ends. */
        PLAIN
    }

    /**
     * The object a lock stands for. The first call of {@link #strategyCalled} (mode {@code
     * STRATEGY}) or of {@link #jmcToString} (mode {@code LOG}) on {@link #task} records the caller
     * and calls {@code held.lock()}, which parks the task; every other call returns at once.
     */
    public static final class Probe {
        /** The lock main holds for the whole iteration. */
        private final JmcReentrantLock held;
        /** Whether {@link #strategyCalled} ({@code true}) or {@link #jmcToString} acts. */
        private final boolean viaStrategy;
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
         * @param viaStrategy whether {@code strategyCalled} acts; otherwise {@code jmcToString}
         *     acts
         */
        Probe(JmcReentrantLock held, boolean viaStrategy) {
            this.held = held;
            this.viaStrategy = viaStrategy;
        }

        /** Called by {@link ParkingStrategy} for every event whose instance is this probe. */
        void strategyCalled() {
            if (viaStrategy) {
                act();
            }
        }

        /**
         * The name {@code JmcObject.handleToString} looks up to print a lock's instance.
         *
         * @return a fixed name
         */
        public String jmcToString() {
            if (!viaStrategy) {
                act();
            }
            return "probe";
        }

        /**
         * On the first call on {@link #task}: records whether a class of the package of
         * the trackers and of the tracking strategy (whose methods hold the strategy's lock) and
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
                tracker |= f.getClassName().startsWith(TRACKER_PACKAGE);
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

    /** The start of the names of the classes in the package of the trackers. */
    private static final String TRACKER_PACKAGE =
            TrackActiveTasksStrategy.class.getPackageName() + ".";

    /**
     * The random strategy, which first calls the {@link Probe} that an event names as its
     * instance, on the thread that delivers the event. The probe parks its task there: inside the
     * task's delivery and before the random strategy or a tracker has taken a lock.
     */
    static final class ParkingStrategy extends RandomSchedulingStrategy {
        /** Creates the strategy with seed {@value #SEED}. */
        ParkingStrategy() {
            super(SEED, REPORT_PATH);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event)
                throws HaltTaskException, HaltExecutionException {
            Object instance =
                    event.getParams() == null ? null : event.getParams().get("instance");
            if (instance instanceof Probe) {
                ((Probe) instance).strategyCalled();
            }
            super.updateEvent(event);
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
     * Restores the limit, the level and the logger's appenders afterwards, and leaves the count of
     * expired waits at zero.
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
            AtomicBoolean allEnded = new AtomicBoolean();
            List<String> leftOpen = Collections.synchronizedList(new ArrayList<>());
            String run = runProgram(mode, allEnded, leftOpen);
            String after = DeliveryWait.present() ? String.valueOf(DeliveryWait.takeExpired())
                    : "no bounded wait";
            String delivery = allEnded.get() ? deliveryInProgress() : "unknown, threads alive";
            if (delivery.equals(NOT_ENDED)) {
                recordLeftBehind("a delivery in progress after all tasks had ended");
            }
            return run + "\n" + describe(capture.warnings) + "\nexpired waits after the run: "
                    + after + "\ndeliveries left open by ended threads: "
                    + (leftOpen.isEmpty() ? "0" : leftOpen.toString())
                    + "\ndelivery in progress after the run: " + delivery;
        } finally {
            DeliveryWait.clearExpired();
            core.removeAppender(capture);
            capture.stop();
            Configurator.setLevel(loggerName, previousLevel);
            DeliveryWait.restore(previousLimit);
        }
    }

    /**
     * Tells whether a delivery is in progress. After a run it is called when the check has
     * returned, or its thread has ended, and all tasks of the run have ended. The pool thread that
     * ran the check may then still be winding down, but it holds no delivery; so none can be in
     * progress, unless one was begun and not ended where {@link #endOpenDeliveries} does not reach
     * it. {@link Generation#awaitDeliveries()} is called on a thread of its own, which holds no
     * delivery (the call returns at once on a thread that does), and is waited for within {@code
     * BOUND_MS}. If no delivery is in progress the call succeeds at its first attempt, however
     * loaded the machine is.
     *
     * @return {@link #NONE}, {@link #NOT_ENDED}, or why there is no result
     */
    private static String deliveryInProgress() {
        AtomicReference<String> found = new AtomicReference<>("unknown, the wait did not return");
        Thread t = new Thread(() -> {
            try {
                found.set(DeliveryWait.awaitDeliveries() ? NONE : NOT_ENDED);
            } catch (Throwable e) {
                found.set("unknown, " + e);
            }
        }, "parked-delivery-last-wait");
        t.setDaemon(true);
        t.start();
        joinBounded(t);
        return found.get();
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
     * Runs one check of the program. If the check does not end within its bound, or a task does
     * not end after it, the description says so, and only then {@link #cleanUp} ends what is left;
     * its result is added to the description, which therefore never equals an expected one.
     *
     * @param mode what the task does inside its delivery
     * @param allEnded set to whether, at the return, the check has returned or its thread has
     *     ended, and all tasks have ended
     * @param leftOpen receives the deliveries that ended threads of the run had left open
     * @return the description of the run without the warnings and the deliveries
     * @throws Exception if the checker configuration is invalid
     */
    private static String runProgram(Mode mode, AtomicBoolean allEnded, List<String> leftOpen)
            throws Exception {
        AtomicBoolean giveUp = new AtomicBoolean();
        AtomicReference<Thread> checkerThread = new AtomicReference<>();
        AtomicInteger bodies = new AtomicInteger();
        List<Probe> probes = Collections.synchronizedList(new ArrayList<>());
        List<Thread> tasks = Collections.synchronizedList(new ArrayList<>());
        List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
        Runnable body = () -> {
            stopIf(giveUp);
            bodies.incrementAndGet();
            JmcReentrantLock held = new JmcReentrantLock();
            held.lock();
            Probe probe = new Probe(held, mode == Mode.STRATEGY);
            JmcReentrantLock target = new JmcReentrantLock(probe);
            AtomicBoolean done = new AtomicBoolean();
            JmcThread t = new Task(() -> {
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
            }, leftOpen);
            if (mode != Mode.PLAIN) {
                probe.task = t;
            }
            probes.add(probe);
            tasks.add(t);
            t.start();
            while (mode == Mode.PLAIN ? !done.get() : !probe.inside) {
                stopIf(giveUp);
                JmcRuntime.yield();
            }
            if (mode != Mode.PLAIN && !awaitParked(t)) {
                probe.notes.add("not parked within the bound");
            }
        };
        Throwable result = check(body, mode, checkerThread, leftOpen);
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
        String run = "check: " + (result == null ? "passed" : result) + "\nbodies: "
                + bodies.get() + "\ntasks alive: " + alive + "\ntask outcomes: "
                + sorted(outcomes) + "\nprobe notes: " + notes;
        if (alive.isEmpty() && !(result instanceof TimeoutException)
                && !(result instanceof InterruptedException)) {
            allEnded.set(true);
            return run;
        }
        List<String> left = cleanUp(checkerThread.get(), tasks, giveUp);
        allEnded.set(left.isEmpty());
        if (!left.isEmpty()) {
            recordLeftBehind("threads not ended or not certain to have ended: " + left);
        }
        return run + "\nclean-up after the failure, not ended or not certain: " + left;
    }

    /**
     * Ends the program of a check that the test has given up on.
     *
     * @param giveUp whether the test has given up on the check
     */
    private static void stopIf(AtomicBoolean giveUp) {
        if (giveUp.get()) {
            throw new IllegalStateException("the test has given up on this check");
        }
    }

    /**
     * Ends the threads of a failed run, for at most {@code BOUND_MS}, so that the next test in the
     * JVM does not meet a check that is still active. Main ends with an exception at its next step
     * ({@link #stopIf}), so no further iteration starts a task. Every task that waits is
     * interrupted, again and again: a task parked inside its delivery then leaves its wait with an
     * exception and ends the delivery (in mode {@code LOG} after the call of the strategy, since
     * the logging library catches the exception), which lets a reset that waits for it without a
     * bound go on, and the checker thread tears the runtime down itself. Only if the
     * checker thread is still alive after half of the time is it interrupted too; its tear-down
     * can then fail to stop the scheduler thread, which is reported.
     *
     * @param checker the thread that runs the check
     * @param tasks the tasks of the run
     * @param giveUp set here; ends the program
     * @return what is still alive or may be; empty if everything has ended
     */
    private static List<String> cleanUp(Thread checker, List<Thread> tasks,
            AtomicBoolean giveUp) {
        giveUp.set(true);
        boolean checkerInterrupted = false;
        long start = System.nanoTime();
        while (true) {
            List<String> left = new ArrayList<>();
            // looked at first: once it has ended, no task is added
            boolean checkerAlive = checker.isAlive();
            if (checkerAlive) {
                left.add(checker.getName());
            }
            for (Thread t : new ArrayList<>(tasks)) {
                if (t.isAlive()) {
                    left.add(t.getName());
                    if (t.getState() == Thread.State.WAITING) {
                        t.interrupt();
                    }
                }
            }
            long waited = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
            if (left.isEmpty() || waited >= BOUND_MS) {
                if (checkerInterrupted) {
                    left.add("scheduler thread (the checker thread was interrupted)");
                }
                return left;
            }
            if (checkerAlive && waited >= BOUND_MS / 2) {
                checker.interrupt();
                checkerInterrupted = true;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
        }
    }

    /**
     * Waits, without a runtime event and for at most {@code BOUND_MS}, until {@code t} waits for
     * the future that resumes it. The probe reports before t parks, and main can be resumed while
     * t is still on its way to that future. The runtime checks once more on that way whether t is
     * left over; if the iteration ended before that check, t would end its delivery at once and
     * the reset would have nothing to wait for. A t that waits for the future is past the check.
     *
     * @param t the task that the probe parks
     * @return whether t was seen waiting for its future
     */
    private static boolean awaitParked(Thread t) {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BOUND_MS);
        while (deadline - System.nanoTime() > 0) {
            for (StackTraceElement f : t.getStackTrace()) {
                if (f.getClassName().equals(CompletableFuture.class.getName())
                        && f.getMethodName().equals("get")) {
                    return true;
                }
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        return false;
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
     * Runs a check of {@code body} on a daemon thread, bounded by {@code 6 * BOUND_MS}. When the
     * bound runs out the check is still active; the caller ends it.
     *
     * @param body the program
     * @param mode selects the strategy: {@link ParkingStrategy} for {@link Mode#STRATEGY}, the
     *     random strategy itself otherwise
     * @param checkerThread set to the thread that runs the check
     * @param leftOpen receives the deliveries that this thread, which also runs main, had left open
     *     when the check ended
     * @return {@code null} if the check passed, what it ended with otherwise, or the {@link
     *     TimeoutException} of the bound
     * @throws Exception if the checker configuration is invalid
     */
    private static Throwable check(Runnable body, Mode mode,
            AtomicReference<Thread> checkerThread, List<String> leftOpen) throws Exception {
        JmcModelChecker checker = new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .numIterations(ITERATIONS)
                .strategyConstructor(c -> mode == Mode.STRATEGY
                        ? new ParkingStrategy()
                        : new RandomSchedulingStrategy(SEED, REPORT_PATH))
                .build());
        ExecutorService runner = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "parked-delivery-checker");
            t.setDaemon(true);
            checkerThread.set(t);
            return t;
        });
        try {
            Future<?> f = runner.submit(() -> {
                try {
                    checker.check(
                            new JmcFunctionalTestTarget("parked-delivery", () -> body.run()));
                } finally {
                    endOpenDeliveries(leftOpen);
                }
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
            runner.shutdown();
        }
    }

    /**
     * The end of every expected description: no expired wait is left behind, no thread ended with a
     * delivery left open, and no delivery is in progress.
     */
    private static final String AFTER_RUN = "\nexpired waits after the run: 0"
            + "\ndeliveries left open by ended threads: 0"
            + "\ndelivery in progress after the run: " + NONE;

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
                + AFTER_RUN;
    }

    /**
     * Asserts that {@code observed} is one of the two allowed descriptions: the inner {@code
     * held.lock()} of the released task either returns (it ends at its next runtime entry) or
     * throws the exit itself; in both cases the task is left over when it resumes. In mode {@code
     * LOG} an exit thrown there does not end the task: see {@link
     * #toStringInTheDebugLogParksInsideTheDelivery}.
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
     * (a) The strategy parks the task inside its delivery, outside every lock of the strategy and
     * its trackers; every reset's wait runs out; the check passes, runs every iteration, and the
     * tear-down logs one warning with a count in {@link #EXPIRED_COUNTS}. The logger of {@link
     * JmcRuntime} is at INFO so that the log line does not format the event.
     *
     * <p>Fails if the call of the strategy is not part of the delivery, or the reset does not
     * wait for deliveries or releases the tasks before it waits (no wait runs out, no warning); if
     * the wait has no bound (the check does not end within its own bound); if the reset gives up
     * instead of going on after an expired wait (iterations are missing or the check fails); if
     * expired waits are not counted or not reported; or if the released task is not left over.
     * Fails also if a delivery is not ended, since the line "deliveries left open by ended threads"
     * then names its thread ({@link #endOpenDeliveries}). If it is one of main, its thread holds a
     * delivery at the reset, whose wait then returns at once, and no warning is logged either; if
     * it is the one the released task leaves with an exception, the count can still lie in {@link
     * #EXPIRED_COUNTS}, and only that line shows it.
     *
     * <p>Scope: this test does not cover a lock tracker that calls a method of a program object
     * during its update, such as {@code hashCode()} of the object that names a lock, and so parks
     * the task under the tracker's lock. That the trackers call no method of such an object is
     * covered by the tests of the trackers themselves ({@code LockObjectIdentityTest} in package
     * {@code org.mpi_sws.jmc.strategies.tracker}).
     */
    @Test
    @Timeout(120)
    void strategyParksTheTaskInsideItsDelivery() throws Exception {
        assertRun("tracker: false, log: false", runProgram(Mode.STRATEGY, Level.INFO));
    }

    /**
     * (b) With the logger of {@link JmcRuntime} at DEBUG, the debug log line of {@code
     * updateEvent} formats the event and calls the probe's {@code jmcToString}, which parks the
     * task inside its delivery before the strategy is called. The logging library catches whatever
     * the {@code toString()} of a parameter throws. So an exit thrown while the event is formatted
     * does not leave the delivery: the event of the released task is still handed on to the
     * strategy, after the reset of the strategy, the delivery returns, and the task ends at the
     * yield that follows. Otherwise as (a).
     *
     * <p>Fails if the log line is written outside the delivery, and for the reasons given at (a)
     * ({@link #strategyParksTheTaskInsideItsDelivery}) except two. If only the call of the strategy
     * is not part of the delivery, this test passes, since the task parks in the log line, which
     * is still inside the delivery. If a delivery is not ended only when it is left with an
     * exception, this test passes, since the delivery of the released task returns normally.
     */
    @Test
    @Timeout(120)
    void toStringInTheDebugLogParksInsideTheDelivery() throws Exception {
        assertRun("tracker: false, log: true", runProgram(Mode.LOG, Level.DEBUG));
    }

    /**
     * The same program without a task that parks inside a delivery: the check passes, every task
     * returns, no wait runs out, and no warning is logged.
     *
     * <p>Fails if a delivery of the task is not ended when the strategy has returned (the line
     * "deliveries left open by ended threads" names the task's thread, which ends the delivery
     * itself as its last step, so that a wait need not run out), or if the tear-down warns without
     * an expired wait. A delivery of main that is not ended makes no wait of the check run out,
     * since a wait returns at once on a thread that holds a delivery; here only that line, which
     * then names the thread of the check, shows it, while {@link
     * #strategyParksTheTaskInsideItsDelivery} also misses its warning.
     */
    @Test
    @Timeout(120)
    void noParkedDelivery_noWarning() throws Exception {
        List<String> notes = Collections.nCopies(ITERATIONS, "");
        List<String> outcomes = Collections.nCopies(ITERATIONS, "returned");
        assertEquals("check: passed\nbodies: " + ITERATIONS + "\ntasks alive: []\ntask outcomes: "
                        + outcomes + "\nprobe notes: " + notes + "\nwarnings: 0"
                        + AFTER_RUN,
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
     *
     * <p>Fails if the set-up does not zero the count: the tear-down of the check then warns. Fails
     * also if the carrier ends with a delivery left open ({@link #endOpenDeliveries}).
     *
     * <p>However the test ends, the carrier is released and joined within a bound, the first
     * set-up is torn down, the limit is restored and the count is zeroed.
     */
    @Test
    @Timeout(120)
    void countStartsAtZeroForARun() throws Exception {
        try {
            leaveExpiredWaitBehindAndRun();
        } finally {
            DeliveryWait.clearExpired();
        }
    }

    /**
     * The steps and assertions of {@link #countStartsAtZeroForARun}; may leave the count of expired
     * waits above zero if it fails.
     *
     * @throws Exception if the checker configuration is invalid
     */
    private static void leaveExpiredWaitBehindAndRun() throws Exception {
        assertTrue(DeliveryWait.present(), "Generation.setDeliveryWaitMillis does not exist: the"
                + " iteration reset has no bounded wait for deliveries");
        EventInFlightAtResetTest.RecordingStrategy strategy =
                new EventInFlightAtResetTest.RecordingStrategy();
        CountDownLatch hold = new CountDownLatch(1);
        strategy.updateHold = hold;
        long previous = DeliveryWait.setLimit(LIMIT_MS);
        DeliveryWait.clearExpired();
        EventInFlightAtResetTest.Carrier carrier = null;
        List<String> leftOpen = Collections.synchronizedList(new ArrayList<>());
        List<String> atReturn;
        String leftBehind;
        boolean carrierEnded = true;
        boolean tearDownDue = false;
        Throwable failure = null;
        try {
            JmcRuntime.setup(new JmcRuntimeConfiguration.Builder().strategy(strategy).build());
            strategy.base = Generation.current();
            tearDownDue = true;
            carrier = new EventInFlightAtResetTest.Carrier("held-carrier",
                    new JmcRuntimeEvent(JmcRuntimeEvent.Type.READ_EVENT, 1L)) {
                @Override
                public void run() {
                    try {
                        super.run();
                    } finally {
                        endOpenDeliveries(leftOpen);
                    }
                }
            };
            carrier.start();
            assertTrue(LeftoverSupport.await(strategy.updateEntered), "updateEvent not entered");
            JmcRuntime.resetIteration(0);
            atReturn = strategy.snapshot();
            tearDownDue = false;
            try {
                JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT_PATH));
            } finally {
                // the tear-down took the count; leave one expired wait behind again
                leftBehind = "taken after the tear-down: " + DeliveryWait.takeExpired()
                        + ", wait while still held: " + DeliveryWait.awaitDeliveries()
                        + ", carrier alive: " + carrier.isAlive();
            }
        } catch (Throwable e) {
            failure = e;
            throw e;
        } finally {
            hold.countDown();
            if (carrier != null) {
                carrierEnded = joinBounded(carrier);
                if (!carrierEnded) {
                    recordLeftBehind("the live thread " + carrier.getName());
                }
            }
            if (failure != null && !carrierEnded) {
                failure.addSuppressed(new AssertionError("the held carrier is still alive"));
            }
            if (failure != null && !leftOpen.isEmpty()) {
                failure.addSuppressed(
                        new AssertionError("deliveries left open by ended threads: " + leftOpen));
            }
            if (tearDownDue) {
                tearDownAfter(failure);
            }
            DeliveryWait.restore(previous);
        }
        assertTrue(carrierEnded, "the held carrier did not end after its release");
        assertEquals(List.of(), new ArrayList<>(leftOpen), "deliveries left open by the carrier");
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
                        + AFTER_RUN,
                runProgram(Mode.PLAIN, Level.INFO, false), "a run without a delivery that"
                        + " outlasts the limit, after an expired wait left behind by a direct wait"
                        + " for the deliveries after the tear-down: the set-up must start the"
                        + " count at zero");
    }

    /**
     * Tears the runtime down after a failure. The interrupt flag is cleared meanwhile, since an
     * interrupted tear-down does not stop the scheduler thread. What the tear-down throws is added
     * to the failure and does not replace it.
     *
     * @param failure the failure of the test
     */
    private static void tearDownAfter(Throwable failure) {
        boolean interrupted = Thread.interrupted();
        try {
            JmcRuntime.tearDown(new JmcModelCheckerReport(REPORT_PATH));
        } catch (Throwable e) {
            failure.addSuppressed(e);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Two runs of (a) with the same seed are each one of the allowed descriptions and give the
     * same description, warnings included. The description states whether the count lies in
     * {@link #EXPIRED_COUNTS}, not the count itself, since whether the tear-down's own wait runs
     * out depends on the load of the machine, not on the seed.
     *
     * <p>Fails, beyond what makes (a) fail, if the first run changes the description of the second
     * in the same JVM, or if the way the released task ends differs between the runs. Not detected:
     * a difference that the description does not show, such as another count within {@link
     * #EXPIRED_COUNTS} or another schedule. A delivery or a count left behind is no such
     * difference; each run looks for both at its end, so (a) finds them as well.
     */
    @Test
    @Timeout(240)
    void sameSeedSameRun() throws Exception {
        String first = runProgram(Mode.STRATEGY, Level.INFO);
        assertRun("tracker: false, log: false", first);
        String second = runProgram(Mode.STRATEGY, Level.INFO);
        assertRun("tracker: false, log: false", second);
        assertEquals(first, second, "two runs with seed " + SEED);
    }
}
