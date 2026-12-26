package org.mpi_sws.jmc.strategies.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;

/**
 * The names {@link TrustStrategy} gives to tasks in the execution graph, and the translation
 * between them and the ids of the runtime.
 *
 * <p>The strategy is driven without the runtime: a program is a list of steps per task, and {@link
 * #run} asks the strategy for the next task and reports the events of that task's next step, in
 * the way the runtime does it. As in the runtime, main is task 1 and a task gets the next id when
 * it is constructed. Every choice must name a task that can run: one that is started and not
 * finished, does not wait for a task it joins, and does not wait for a lock that is taken.
 */
public class StartedTaskNamesTest {

    /** A number of iterations that the exploration of these programs never reaches. */
    private static final int CAP = 100;

    /** The directory of the recorded trace; a strategy that replays reads it from there. */
    @TempDir Path reports;

    /** What a step does. */
    private enum Kind {
        CONSTRUCT,
        START,
        JOIN,
        READ,
        WRITE,
        LOCK,
        UNLOCK
    }

    /** One step of a task; {@code on} is the name of a task or of a location. */
    private record Step(Kind kind, String on) {}

    /** Constructs a task, which gives it its runtime id. */
    private static Step construct(String task) {
        return new Step(Kind.CONSTRUCT, task);
    }

    /** Starts a task, which is constructed just before if it is not yet. */
    private static Step start(String task) {
        return new Step(Kind.START, task);
    }

    /** Joins a task: a request, and the completion once the task has finished. */
    private static Step join(String task) {
        return new Step(Kind.JOIN, task);
    }

    /** Reads a location. */
    private static Step read(String location) {
        return new Step(Kind.READ, location);
    }

    /** Writes a location. */
    private static Step write(String location) {
        return new Step(Kind.WRITE, location);
    }

    /** Acquires the lock at a location: a request, and the acquisition once it is free. */
    private static Step lock(String location) {
        return new Step(Kind.LOCK, location);
    }

    /** Releases the lock at a location. */
    private static Step unlock(String location) {
        return new Step(Kind.UNLOCK, location);
    }

    /** A strategy with the given policy that keeps its files in {@link #reports}. */
    private TrustStrategy strategy(TrustStrategy.SchedulingPolicy policy) {
        return new TrustStrategy(1L, policy, false, reports.toString());
    }

    /** Reports an event with one parameter to the strategy. */
    private static void report(
            TrustStrategy strategy,
            JmcRuntimeEvent.Type type,
            long task,
            String key,
            Object value) {
        Map<String, Object> params = new HashMap<>();
        params.put(key, value);
        strategy.updateEvent(new JmcRuntimeEvent(type, task, params));
    }

    /** Reports an access to a location, a field of no particular object. */
    private static void access(
            TrustStrategy strategy, JmcRuntimeEvent.Type type, long task, String location) {
        report(strategy, type, task, "name", location);
    }

    /**
     * One run of a program.
     *
     * @param ids the runtime id of every task, by name
     * @param schedule what each choice of the strategy did, in order, as {@code task: step}
     * @param sources for each read, in order, the task whose write it read, or {@code init}; taken
     *     from the order in which the run made the accesses, not from the graph
     */
    private record Run(Map<String, Long> ids, List<String> schedule, List<String> sources) {}

    /**
     * Runs the program once, from the start of main to its end, as the strategy schedules it.
     *
     * @return the ids, the schedule and the sources of the reads of the run
     */
    private static Run run(TrustStrategy strategy, Map<String, List<Step>> program) {
        Map<String, Long> ids = new HashMap<>();
        Map<Long, String> names = new HashMap<>();
        List<String> schedule = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        Map<String, String> lastWriter = new HashMap<>();
        Map<Long, Deque<Step>> left = new HashMap<>();
        Map<Long, Long> joining = new HashMap<>();
        Map<Long, String> acquiring = new HashMap<>();
        Set<String> taken = new HashSet<>();
        Set<Long> finished = new HashSet<>();
        ids.put("main", 1L);
        names.put(1L, "main");
        left.put(1L, new ArrayDeque<>(program.get("main")));
        report(strategy, JmcRuntimeEvent.Type.START_EVENT, 1L, "startedBy", 1L);
        while (!finished.contains(1L)) {
            SchedulingChoice<?> choice = strategy.nextTask();
            Long task = choice.getTaskId();
            assertTrue(left.containsKey(task), "task " + task + " is not started: " + ids);
            assertTrue(!finished.contains(task), "task " + task + " has finished: " + ids);
            if (joining.containsKey(task)) {
                Long other = joining.remove(task);
                assertTrue(finished.contains(other), "task " + task + " waits to join: " + ids);
                schedule.add(names.get(task) + ": joined " + names.get(other));
                report(
                        strategy,
                        JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT,
                        task,
                        "joinedTask",
                        other);
                continue;
            }
            if (acquiring.containsKey(task)) {
                String location = acquiring.remove(task);
                assertTrue(taken.add(location), "task " + task + " waits for the lock: " + ids);
                access(strategy, JmcRuntimeEvent.Type.LOCK_ACQUIRED_EVENT, task, location);
            }
            Step step = left.get(task).poll();
            while (step != null && step.kind() == Kind.CONSTRUCT) {
                ids.put(step.on(), ids.size() + 1L);
                step = left.get(task).poll();
            }
            if (step == null) {
                finished.add(task);
                schedule.add(names.get(task) + ": finish");
                strategy.updateEvent(
                        new JmcRuntimeEvent(JmcRuntimeEvent.Type.FINISH_EVENT, task));
                continue;
            }
            String kind = step.kind().name().toLowerCase(Locale.ROOT);
            schedule.add(names.get(task) + ": " + kind + " " + step.on());
            switch (step.kind()) {
                case START -> {
                    if (!ids.containsKey(step.on())) {
                        ids.put(step.on(), ids.size() + 1L);
                    }
                    long started = ids.get(step.on());
                    names.put(started, step.on());
                    left.put(started, new ArrayDeque<>(program.get(step.on())));
                    report(
                            strategy,
                            JmcRuntimeEvent.Type.START_EVENT,
                            started,
                            "startedBy",
                            task);
                }
                case JOIN -> {
                    Long other = ids.get(step.on());
                    joining.put(task, other);
                    report(
                            strategy,
                            JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT,
                            task,
                            "waitingTask",
                            other);
                }
                case READ -> {
                    sources.add(lastWriter.getOrDefault(step.on(), "init"));
                    access(strategy, JmcRuntimeEvent.Type.READ_EVENT, task, step.on());
                }
                case WRITE -> {
                    lastWriter.put(step.on(), names.get(task));
                    access(strategy, JmcRuntimeEvent.Type.WRITE_EVENT, task, step.on());
                }
                case LOCK -> {
                    acquiring.put(task, step.on());
                    access(
                            strategy,
                            JmcRuntimeEvent.Type.FAIR_BLOCKING_LOCK_ACQUIRE_EVENT,
                            task,
                            step.on());
                }
                case UNLOCK -> {
                    taken.remove(step.on());
                    access(strategy, JmcRuntimeEvent.Type.LOCK_RELEASE_EVENT, task, step.on());
                }
                default -> throw new IllegalStateException("step " + step);
            }
        }
        return new Run(ids, schedule, sources);
    }

    /**
     * One execution of a program with one plain read.
     *
     * @param ids the runtime id of every task, by name
     * @param readerInGraph the task of the read in the graph, numbered from 0 (main)
     * @param readsInitial whether the read reads the initial value
     */
    private record Execution(Map<String, Long> ids, long readerInGraph, boolean readsInitial) {}

    /** Explores a program with one plain read until the strategy says that nothing is left. */
    private static List<Execution> explore(
            TrustStrategy strategy, Map<String, List<Step>> program) {
        List<Execution> executions = new ArrayList<>();
        for (int i = 0; i < CAP; i++) {
            try {
                strategy.initIteration(i, null);
            } catch (HaltCheckerException e) {
                assertTrue(e.isOkay(), "the exploration ends without an error: " + e.getMessage());
                return executions;
            }
            Map<String, Long> ids = run(strategy, program).ids();
            List<ExecutionGraphNode> reads = new ArrayList<>();
            for (ExecutionGraphNode n : strategy.getExecutionGraph().getAllEvents()) {
                if (n.getEvent().isRead()) {
                    reads.add(n);
                }
            }
            assertEquals(1, reads.size(), "plain reads in the graph");
            ExecutionGraphNode read = reads.get(0);
            Event.Key source = read.getPredecessors(Relation.ReadsFrom).get(0);
            executions.add(
                    new Execution(
                            ids, read.getEvent().getTaskId(), source.getTaskId() == null));
            strategy.resetIteration(i);
        }
        throw new AssertionError("more than " + CAP + " iterations");
    }

    /**
     * X writes {@code x}, then constructs, starts and joins T2, which does nothing. S constructs,
     * starts and joins T, which reads {@code x}. Main starts X, then S, and joins both.
     */
    private static Map<String, List<Step>> readerAndAnotherStart() {
        return Map.of(
                "main", List.of(start("X"), start("S"), join("X"), join("S")),
                "X", List.of(write("x"), start("T2"), join("T2")),
                "S", List.of(start("T"), join("T")),
                "T", List.of(read("x")),
                "T2", List.of());
    }

    /**
     * Two executions: T reads the write of X, or the initial value. In the first run X runs before
     * S, so T2 is constructed before T. With the initial value the read is before the write, so T
     * is constructed before T2, and the runtime ids of the two are exchanged. The graph names T the
     * same in both.
     */
    @Test
    public void taskKeepsItsNameWhenItsRuntimeIdChanges() {
        List<Execution> executions =
                explore(strategy(TrustStrategy.SchedulingPolicy.FIFO), readerAndAnotherStart());

        assertEquals(2, executions.size(), executions.toString());
        Execution first = executions.get(0);
        Execution second = executions.get(1);
        assertNotEquals(first.readsInitial(), second.readsInitial(), executions.toString());
        assertEquals(first.ids().get("T"), second.ids().get("T2"), "the ids are exchanged");
        assertEquals(first.ids().get("T2"), second.ids().get("T"), "the ids are exchanged");
        assertEquals(first.readerInGraph(), second.readerInGraph(), "the name of T in the graph");
    }

    /**
     * Main writes the lock's location, constructs T2 and then T1, starts T1, reads {@code x} in a
     * critical section, and only then starts T2. T1 writes {@code x} in a critical section of the
     * same lock. Two executions, one for each order of the critical sections. The threads are
     * started in the order opposite to that of their construction. While T1 waits for the lock,
     * the graph has room for a task that is not started and whose name is T1's runtime id; the
     * strategy must not run T1 for it.
     */
    @Test
    public void taskThatWaitsForALockIsNotRunForATaskThatIsNotStarted() {
        Map<String, List<Step>> program =
                Map.of(
                        "main",
                        List.of(
                                write("lock"),
                                construct("T2"),
                                construct("T1"),
                                start("T1"),
                                lock("lock"),
                                read("x"),
                                unlock("lock"),
                                start("T2"),
                                join("T1"),
                                join("T2")),
                        "T1",
                        List.of(lock("lock"), write("x"), unlock("lock")),
                        "T2",
                        List.of());

        List<Execution> executions =
                explore(strategy(TrustStrategy.SchedulingPolicy.LIFO), program);

        assertEquals(2, executions.size(), executions.toString());
        assertNotEquals(
                executions.get(0).readsInitial(),
                executions.get(1).readsInitial(),
                executions.toString());
    }

    /**
     * The steps of a run that follows the graph, in the order taken from the graph, in the form of
     * {@link Run#schedule()}. The start of a task is a step of its starter, and a join has two
     * steps, the request and the completion. For programs without locks.
     *
     * @param graph the graph
     * @param names the name of each task of the graph, numbered from 0 (main)
     */
    private static List<String> scheduleOf(ExecutionGraph graph, Map<Long, String> names) {
        List<String> steps = new ArrayList<>();
        for (ExecutionGraphNode n : graph.checkConsistency()) {
            Event e = n.getEvent();
            if (e.isInit()) {
                continue;
            }
            String task = names.get(e.getTaskId());
            if (EventUtils.isThreadStart(e)) {
                if (e.getTaskId() != 0) {
                    steps.add(names.get(EventUtils.getStartedBy(e)) + ": start " + task);
                }
            } else if (EventUtils.isThreadJoin(e)) {
                String joined = names.get((long) EventUtils.getJoinedTask(e));
                steps.add(task + ": join " + joined);
                steps.add(task + ": joined " + joined);
            } else if (EventUtils.isThreadFinish(e)) {
                steps.add(task + ": finish");
            } else {
                steps.add(task + (e.isRead() ? ": read x" : ": write x"));
            }
        }
        return steps;
    }

    /**
     * The trace recorded after a run is a schedule taken from the graph. It can start tasks in
     * another order than the run did, and the replay then numbers them in that other order. The
     * replay has to run the tasks that the trace means, step by step.
     *
     * <p>The recording run is under LIFO: X runs to its end before main starts S, so the tasks are
     * started in the order X, T2, S, T and get the ids 2, 3, 4, 5. T reads after X wrote. The order
     * taken from the graph is breadth-first. The start of X is followed by the write of X and by
     * the start of S, and only then come the start of T2, which follows the write, and the start of
     * T, which follows the start of S. So the replay starts the tasks in the order X, S, T2, T, and
     * the ids of S and T2 are exchanged. T reads the write of X in both.
     *
     * <p>All steps of the program are different, so two tasks exchanged at any choice of the replay
     * give another sequence of steps.
     */
    @Test
    public void recordedTraceNamesTheTasksOfTheReplay() throws Exception {
        TrustStrategy recording = strategy(TrustStrategy.SchedulingPolicy.LIFO);
        recording.initIteration(0, null);
        Run recorded = run(recording, readerAndAnotherStart());
        recording.recordTrace();

        assertEquals(Map.of("main", 1L, "X", 2L, "T2", 3L, "S", 4L, "T", 5L), recorded.ids());
        assertEquals(List.of("X"), recorded.sources());
        // In the first iteration the graph numbers the tasks in the order of their starts.
        List<String> meant =
                scheduleOf(
                        recording.getExecutionGraph(),
                        Map.of(0L, "main", 1L, "X", 2L, "T2", 3L, "S", 4L, "T"));
        assertEquals(
                new TreeSet<>(recorded.schedule()),
                new TreeSet<>(meant),
                "the graph has the steps of the run");
        assertEquals(recorded.schedule().size(), meant.size(), "each step once");
        assertEquals(
                meant.size(), new HashSet<>(meant).size(), "all steps are different: " + meant);

        TrustStrategy replaying = strategy(TrustStrategy.SchedulingPolicy.LIFO);
        replaying.replayRecordedTrace();
        replaying.initIteration(0, null);
        Run replayed = run(replaying, readerAndAnotherStart());

        assertEquals(meant, replayed.schedule(), "the replay follows the recorded schedule");
        assertEquals(
                Map.of("main", 1L, "X", 2L, "S", 3L, "T2", 4L, "T", 5L),
                replayed.ids(),
                "the ids of S and T2 are exchanged");
        assertEquals(List.of("X"), replayed.sources(), "T reads the write of X");
    }

    /**
     * Main starts X, does not join it, and finishes after X has. Nothing in the graph orders the
     * finish of main after the steps of X; the replay must not end before X has made them.
     */
    @Test
    public void replayRunsAnUnjoinedTaskToItsRecordedEnd() throws Exception {
        Map<String, List<Step>> program =
                Map.of("main", List.of(start("X")), "X", List.of(write("x"), read("x")));
        List<String> expected =
                List.of("main: start X", "X: write x", "X: read x", "X: finish", "main: finish");
        TrustStrategy recording = strategy(TrustStrategy.SchedulingPolicy.LIFO);
        recording.initIteration(0, null);
        assertEquals(expected, run(recording, program).schedule());
        recording.recordTrace();

        TrustStrategy replaying = strategy(TrustStrategy.SchedulingPolicy.LIFO);
        replaying.replayRecordedTrace();
        replaying.initIteration(0, null);
        assertEquals(expected, run(replaying, program).schedule());
    }

    /** The names of the events in the graph, {@code init} or {@code task.index}, main being 0. */
    private static List<String> eventsInGraph(TrustStrategy strategy) {
        List<String> names = new ArrayList<>();
        for (ExecutionGraphNode n : strategy.getExecutionGraph().getAllEvents()) {
            Event.Key key = n.key();
            names.add(
                    key.getTaskId() == null
                            ? "init"
                            : key.getTaskId() + "." + key.getTimestamp());
        }
        return names;
    }

    /** Reports that main started a task as its start with the given number. */
    private static void startNumbered(TrustStrategy strategy, long task, long number) {
        Map<String, Object> params = new HashMap<>();
        params.put("startedBy", 1L);
        params.put("startNumber", number);
        strategy.updateEvent(
                new JmcRuntimeEvent(JmcRuntimeEvent.Type.START_EVENT, task, params));
    }

    /** A strategy in its first iteration, in which main has started and nothing else. */
    private TrustStrategy withMainStarted() {
        TrustStrategy strategy = strategy(TrustStrategy.SchedulingPolicy.FIFO);
        strategy.initIteration(0, null);
        report(strategy, JmcRuntimeEvent.Type.START_EVENT, 1L, "startedBy", 1L);
        return strategy;
    }

    /** Requires that main cannot start a task under the number, which is that of another task. */
    private static void assertNumberIsTaken(TrustStrategy strategy, long task, long number) {
        assertRefused(
                strategy, () -> startNumbered(strategy, task, number), "under the same name");
    }

    /**
     * Requires that a start ends the check. The start is not added to the graph, and neither is an
     * event that follows it; the next scheduling step blocks the execution; and the reset of the
     * iteration ends the check with an error that says why.
     *
     * @param strategy the strategy, in its first iteration
     * @param start reports the start
     * @param reason a part of the message of the error
     */
    private static void assertRefused(TrustStrategy strategy, Runnable start, String reason) {
        List<String> before = eventsInGraph(strategy);
        start.run();
        assertEquals(before, eventsInGraph(strategy), "the start is not in the graph");
        access(strategy, JmcRuntimeEvent.Type.WRITE_EVENT, 1L, "x");
        assertEquals(before, eventsInGraph(strategy), "later events are not in the graph");

        SchedulingChoice<?> next = strategy.nextTask();
        assertTrue(next.isBlockExecution(), "the execution is blocked, not " + next);

        HaltCheckerException error =
                assertThrows(HaltCheckerException.class, () -> strategy.resetIteration(0));
        assertFalse(error.isOkay(), "the check ends with an error");
        assertFalse(error.isTimeout(), "the check ends with an error");
        assertTrue(error.getMessage().contains(reason), error.getMessage());
    }

    /**
     * Main starts one task with the number 1 and then one without a number. The second start takes
     * the next number, 2, so the two tasks are different tasks of the graph. That it has the number
     * 2 shows in a third start with that number, which cannot be made.
     */
    @Test
    public void startWithoutANumberTakesTheNextOne() {
        TrustStrategy strategy = withMainStarted();
        startNumbered(strategy, 2L, 1L);
        report(strategy, JmcRuntimeEvent.Type.START_EVENT, 3L, "startedBy", 1L);

        assertEquals(List.of("init", "0.0", "1.0", "2.0"), eventsInGraph(strategy));
        assertNumberIsTaken(strategy, 4L, 2L);
    }

    /**
     * Main starts two tasks with the number 1. The second start ends the check with an error, and
     * the graph keeps the events before it.
     */
    @Test
    public void twoStartsWithOneNumberEndTheCheck() {
        TrustStrategy strategy = withMainStarted();
        startNumbered(strategy, 2L, 1L);

        assertNumberIsTaken(strategy, 3L, 1L);

        assertEquals(List.of("init", "0.0", "1.0"), eventsInGraph(strategy));
    }

    /**
     * Main starts tasks with the numbers 1 and 2^32 and then one without a number, which takes 2^32
     * + 1. The numbers differ, also where their low 32 bits do not, so the three tasks are
     * different tasks of the graph. That the last one has the number 2^32 + 1 shows in a further
     * start with that number, which cannot be made.
     */
    @Test
    public void startNumbersBeyondTheRangeOfInt() {
        TrustStrategy strategy = withMainStarted();
        startNumbered(strategy, 2L, 1L);
        startNumbered(strategy, 3L, 4294967296L);
        report(strategy, JmcRuntimeEvent.Type.START_EVENT, 4L, "startedBy", 1L);

        assertEquals(List.of("init", "0.0", "1.0", "2.0", "3.0"), eventsInGraph(strategy));
        assertNumberIsTaken(strategy, 5L, 4294967297L);
    }

    /**
     * A start number is at least 1 and less than {@link Long#MAX_VALUE}: a start with 0, with a
     * negative number or with {@link Long#MAX_VALUE} ends the check with an error.
     */
    @Test
    public void startNumbersOutOfRangeEndTheCheck() {
        for (long number : new long[] {0L, -1L, Long.MIN_VALUE, Long.MAX_VALUE}) {
            TrustStrategy strategy = withMainStarted();
            assertRefused(strategy, () -> startNumbered(strategy, 2L, number), "out of range");
        }
    }

    /** The highest start number, {@link Long#MAX_VALUE} - 1, names a task as any other does. */
    @Test
    public void highestStartNumberIsAccepted() {
        TrustStrategy strategy = withMainStarted();
        startNumbered(strategy, 2L, Long.MAX_VALUE - 1);

        assertEquals(List.of("init", "0.0", "1.0"), eventsInGraph(strategy));
        assertNumberIsTaken(strategy, 3L, Long.MAX_VALUE - 1);
    }

    /**
     * A start without a number takes the number after the highest one its starter has used. After
     * {@link Long#MAX_VALUE} - 1 that is {@link Long#MAX_VALUE}, which is out of range, so the
     * start ends the check with an error as a start that carries this number does.
     */
    @Test
    public void noStartWithoutANumberAfterTheHighestOne() {
        TrustStrategy strategy = withMainStarted();
        startNumbered(strategy, 2L, Long.MAX_VALUE - 1);

        assertRefused(
                strategy,
                () -> report(strategy, JmcRuntimeEvent.Type.START_EVENT, 3L, "startedBy", 1L),
                "out of range");
    }
}
