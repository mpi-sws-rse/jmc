package org.mpi_sws.jmc.strategies;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.estimation.EstimationStrategy;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;
import org.mpi_sws.jmc.util.FileUtil;
import org.mpi_sws.jmc.strategies.estimation.EstimationStrategy;
import org.mpi_sws.jmc.strategies.mp.MpAwareStrategy;

import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/**
 * A scheduling strategy that, at each step, picks the next task uniformly at random from the set of
 * currently runnable tasks.
 *
 * <p>It extends {@link TrackActiveTasksStrategy} to obtain the set of runnable tasks (computed by the
 * trackers) and implements {@link ReplayableSchedulingStrategy} so that a run can be reproduced from
 * its seed. It also answers reactive random-value events ({@link
 * JmcRuntimeEvent.Type#REACTIVE_EVENT_RANDOM_VALUE}) and records every choice into a {@link
 * RandomSchedulingTrace} for replay.
 */
public class RandomSchedulingStrategy extends TrackActiveTasksStrategy
        implements ReplayableSchedulingStrategy {

    /** Logger used to trace seeds, generated random values, and cached choices. */
    private static final Logger LOGGER = LogManager.getLogger(RandomSchedulingStrategy.class);

    /** Seeded random number generator that also exposes its seed for replay. */
    protected final ExtRandom random;

    /**
     * Pending reactive random values, keyed by the task that requested them. A value is produced in
     * {@link #updateEvent(JmcRuntimeEvent)} and consumed (attached to the choice) in {@link
     * #makeSchedulingChoice(Long)}.
     */
    protected final HashMap<Long, Integer> randomValueMap;

    /** Directory where the replay seed and trace are written by {@link #recordTrace()}. */
    private final String reportPath;

    /** The schedule (seed plus ordered choices) recorded for the current iteration. */
    protected RandomSchedulingTrace curTrace;

    /** The report of the running check, and the number of its executions that ended in a deadlock. */
    private JmcModelCheckerReport report;

    private int deadlocks;

    /** The running iteration. */
    private int iteration;

    /** Whether an assumption of a task has failed in this iteration, which is then counted as a blocked one. */
    private boolean assumptionFailed;

    /**
     * Constructs a new RandomSchedulingStrategy object.
     *
     * @param seed the seed for the random number generator
     * @param reportPath the directory where the replay seed and trace are written
     */
    public RandomSchedulingStrategy(Long seed, String reportPath) {
        this.random = new ExtRandom(seed);
        this.randomValueMap = new HashMap<>();
        this.reportPath = reportPath;
        this.curTrace = new RandomSchedulingTrace(seed);
    }

    /**
     * Initializes the strategy for a new iteration.
     *
     * <p>Delegates to the superclass (resetting tracker-derived state), records the current RNG seed
     * into the report for replay, clears the pending reactive random values, and starts a fresh
     * trace seeded with the current seed.
     *
     * @param iteration the number of the iteration
     * @param report the model checker report; the replay seed is recorded into it
     * @throws HaltExecutionException if initialization fails and the execution must halt
     */
    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report)
            throws HaltExecutionException {
        super.initIteration(iteration, report);
        if (this.report != report) {
            this.report = report;
            deadlocks = 0;
        }
        this.iteration = iteration;
        assumptionFailed = false;
        report.setReplaySeed(random.getSeed());
        LOGGER.debug("Seed for iteration {} is {}", iteration, random.getSeed());
        randomValueMap.clear();

        curTrace = new RandomSchedulingTrace(random.getSeed());
    }

    /**
     * Returns the next task to be scheduled. The task is picked randomly from the set of active
     * tasks.
     *
     * @return the next task to be scheduled
     */
    @Override
    public SchedulingChoice<?> nextTask() {
        Long taskToSchedule;
        Set<Long> activeThreads = getActiveTasks();
        if (activeThreads.isEmpty()) {
            return null;
        }
        if (activeThreads.size() == 1) {
            taskToSchedule = (Long) activeThreads.toArray()[0];
        } else {
            int index = random.nextInt(activeThreads.size());
            taskToSchedule = (Long) activeThreads.toArray()[index];
        }
        return makeSchedulingChoice(taskToSchedule);
    }

    /**
     * Ends the execution. It is counted as a blocked one (see {@link #countDeadlock()}), and the log
     * names the deadlock. If the program would go on in Java, the whole check ends with "not
     * supported", or with the failure of a task that came before.
     *
     * <p>A strategy for message passing comes here only when no task is parked on a receive: it
     * ends those tasks itself, one by one, before no task is left to schedule. What is left then is
     * a deadlock of locks, notifications and joins, as in a program without message passing.
     */
    @Override
    public boolean endsExecutionAtDeadlock() {
        if (!getActiveTasks().isEmpty()) {
            return false;
        }
        if (this instanceof MpAwareStrategy && JmcRefusal.refused() != null) {
            // A refused call can end a thread that holds a lock. The check then ends with the refusal.
            return true;
        }
        if (assumptionFailed && isOnlyWaitingForEver(false)) {
            LOGGER.debug("Iteration {} ends as blocked: only failed assumptions hold tasks.", iteration);
            return true;
        }
        String unsupported = waitThatJavaHasNot();
        if (unsupported == null) {
            unsupported = JmcRuntime.missingWakeUp();
        }
        if (unsupported != null) {
            // A refusal would be reported in place of a failure that came before it.
            if (!JmcRuntime.hasTaskFailure()) {
                JmcRefusal.record(unsupported);
            }
            return true;
        }
        if (assumptionFailed) {
            // Counted already. The other tasks can be in a deadlock of their own; that cannot be told apart here.
            LOGGER.debug("Iteration {} ends as blocked: an assumption of a task has failed.", iteration);
            return true;
        }
        LOGGER.warn(
                "Deadlock in iteration {}: every task that has not finished waits for a lock, for a"
                        + " notification or at a join. The execution ends as blocked; {} so far.",
                iteration,
                countDeadlock());
        return true;
    }

    /**
     * Counts the current execution as blocked because it ended at a deadlock, and writes the count
     * to the report. A subclass that keeps its own count of blocked executions overrides this, so
     * that the report has one count.
     *
     * @return the number of blocked executions of this check so far
     */
    protected int countDeadlock() {
        deadlocks++;
        report.setBlockedIterations(deadlocks);
        return deadlocks;
    }

    /**
     * Builds the scheduling choice for the chosen task and records it in the current trace.
     *
     * <p>If a reactive random value is pending for the task (see {@link
     * #updateEvent(JmcRuntimeEvent)}), it is consumed from {@link #randomValueMap} and attached to
     * the choice as a {@link PrimitiveValue} so it is delivered to the task on resume.
     *
     * @param taskToSchedule the ID of the task to schedule
     * @return the scheduling choice for the task (with a value attached if one was pending)
     */
    protected SchedulingChoice<?> makeSchedulingChoice(Long taskToSchedule) {
        SchedulingChoice<?> choice = SchedulingChoice.task(taskToSchedule);
        if (randomValueMap.containsKey(taskToSchedule)) {
            int randomValue = randomValueMap.remove(taskToSchedule);
            LOGGER.debug("Using cached random value {} for task {}", randomValue, taskToSchedule);
            choice = SchedulingChoice.task(taskToSchedule, new PrimitiveValue(randomValue));
        }
        super.updateExternalValue(choice);
        curTrace.addChoice(choice);
        return choice;
    }

    @Override
    public boolean joinReturnsBeforeStart() {
        return true;
    }

    /**
     * Updates the tracker state and answers reactive random-value requests.
     *
     * <p>First delegates to the superclass so the trackers update the runnable-task set. Then, for a
     * {@link JmcRuntimeEvent.Type#REACTIVE_EVENT_RANDOM_VALUE}, generates a random value of the
     * requested bit width and stashes it in {@link #randomValueMap} keyed by the requesting task, to
     * be delivered on that task's next scheduling choice.
     *
     * @param event the event that occurred
     * @throws HaltTaskException if the originating task must be halted
     * @throws HaltExecutionException if the current execution must be halted
     */
    @Override
    public void updateEvent(JmcRuntimeEvent event)
            throws HaltTaskException, HaltExecutionException {
        super.updateEvent(event);
        // Message-passing events are answered only by strategies that implement MpAwareStrategy.
        // Every other strategy in this family (random, pct, fair-pct, the DAG estimators) must
        // fail loudly rather than let a message-passing program run silently unchecked. A send
        // needs no answer, so without this check a send-only program would pass under pct.
        JmcRuntimeEvent.Type type = event.getType();
        boolean messagePassing = type == JmcRuntimeEvent.Type.MP_SEND_EVENT
                || type == JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT
                || type == JmcRuntimeEvent.Type.ND_EVENT
                || type == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT;
        if (messagePassing && !(this instanceof MpAwareStrategy)) {
            throw JmcRefusal.recorded(
                    new JmcUnsupportedEventException(type, getClass().getSimpleName()));
        }
        if (type == JmcRuntimeEvent.Type.ASSUME_EVENT
                && Boolean.FALSE.equals(event.getParam("result"))
                && !(this instanceof MpAwareStrategy)
                && !(this instanceof EstimationStrategy)) {
            // The task waits here for ever. It is stopped with the other waiting tasks at the end of the execution, so
            // no task sees what its clean-up does.
            waitForEver(event.getTaskId());
            if (!assumptionFailed) {
                assumptionFailed = true;
                countDeadlock();
            }
        }
        if (event.getType() == JmcRuntimeEvent.Type.REACTIVE_EVENT_RANDOM_VALUE) {
            Long taskId = event.getTaskId();
            Integer bits = event.getParam("bits");
            int randomValue = random.next(bits);
            randomValueMap.put(taskId, randomValue);
            LOGGER.debug("Generated random value {} for task {}", randomValue, taskId);
        }
    }

    /**
     * Records the current schedule for later replay.
     *
     * <p>Writes the seed to {@code replay_seed.txt} and the ordered list of choices to {@code
     * replay_trace.json}, both under {@link #reportPath}.
     *
     * @throws JmcCheckerException if writing the seed or trace files fails
     */
    @Override
    public void recordTrace() throws JmcCheckerException {
        String seedFilePath = Paths.get(this.reportPath, "replay_seed.txt").toString();
        String traceFilePath = Paths.get(this.reportPath, "replay_trace.json").toString();
        FileUtil.unsafeStoreToFile(seedFilePath, this.curTrace.getSeed() + "\n");
        FileUtil.storeTaskSchedule(traceFilePath, this.curTrace.getChoices());
    }

    /**
     * Replays a previously recorded trace.
     *
     * <p>Not yet implemented (the recorded trace is currently not consumed).
     *
     * @throws JmcCheckerException if replay fails
     */
    @Override
    public void replayRecordedTrace() throws JmcCheckerException {
        // TODO: complete this
    }

    /** The recorded trace is not read, so the check has to run again. */
    @Override
    public boolean followsRecordedTrace() {
        return false;
    }

    /**
     * ExtRandom mirrors {@link Random} while exposing its internal seed for replay and
     * validating that the local Linear Congruential Generator (LCG) step matches {@link Random#next(int)}.
     */
    protected static class ExtRandom extends Random {
        /**
         * Current LCG state (scrambled seed), kept as an {@link AtomicLong} for atomic updates.
         */
        private AtomicLong seed;

        /**
         * LCG multiplier used by {@link Random}.
         */
        private static final long multiplier = 0x5DEECE66DL;
        /**
         * LCG addend used by {@link Random}.
         */
        private static final long addend = 0xBL;
        /**
         * Bit mask for the 48-bit LCG state used by {@link Random}.
         */
        private static final long mask = (1L << 48) - 1;

        /**
         * Creates a new random generator initialized with the provided seed.
         * The {@link Random} constructor invokes {@link #setSeed(long)}.
         */
        public ExtRandom(long seed) {
            super(seed);
        }

        /**
         * Scrambles the external seed to the 48-bit internal LCG state.
         */
        private static long initialScramble(long seed) {
            return (seed ^ multiplier) & mask;
        }

        /**
         * Resets the generator with a new seed and updates the exposed atomic state.
         */
        @Override
        public synchronized void setSeed(long seed) {
            super.setSeed(seed);
            this.seed = new AtomicLong(initialScramble(seed));
        }

        /**
         * Returns the current scrambled LCG seed (used for replay reporting and
         * reinitializing the current trace's seed)
         */
        public Long getSeed() {
            return seed.get();
        }

        /**
         * Advances the LCG state, verifies it matches {@link Random#next(int)},
         * and returns the generated value for the requested bit width.
         */
        @Override
        public int next(int bits) {
            int orig = super.next(bits);
            long oldseed, nextseed;
            AtomicLong seed = this.seed;
            do {
                oldseed = seed.get();
                nextseed = (oldseed * multiplier + addend) & mask;
            } while (!seed.compareAndSet(oldseed, nextseed));
            int computed = (int) (nextseed >>> (48 - bits));
            if (computed != orig) {
                LOGGER.error("Random number generation mismatch: {} != {}", computed, orig);
                throw new RuntimeException("Random number generation mismatch");
            }
            return orig;
        }
    }

    /**
     * An immutable-seed record of a single iteration's schedule: the RNG seed plus the ordered list
     * of scheduling choices made. Persisted by {@link #recordTrace()} for replay.
     */
    protected static class RandomSchedulingTrace {
        /** The RNG seed for this trace. */
        private final long seed;
        /** The scheduling choices made during the iteration, in order. */
        private final List<SchedulingChoice<?>> choices;

        /**
         * Constructs a new trace for the given seed with an empty choice list.
         *
         * @param seed the RNG seed for this trace
         */
        public RandomSchedulingTrace(long seed) {
            this.seed = seed;
            this.choices = new ArrayList<>();
        }

        /**
         * Appends a scheduling choice to this trace.
         *
         * @param choice the choice to append
         */
        public void addChoice(SchedulingChoice<?> choice) {
            choices.add(choice);
        }

        /**
         * Returns the RNG seed for this trace.
         *
         * @return the seed
         */
        public long getSeed() {
            return seed;
        }

        /**
         * Returns the ordered list of scheduling choices in this trace.
         *
         * @return the list of choices
         */
        public List<SchedulingChoice<?>> getChoices() {
            return choices;
        }
    }

    /** {@inheritDoc} It is false for a race with no other event between the load and the store. */
    @Override
    public boolean missesRacesOnArrayElements() {
        return true;
    }

    /** {@inheritDoc} Not for a subclass that estimates: it derives a number from the executions. */
    @Override
    public StaticInitRules staticInitRules() {
        return this instanceof EstimationStrategy ? StaticInitRules.NONE : StaticInitRules.ORDERED;
    }
}
