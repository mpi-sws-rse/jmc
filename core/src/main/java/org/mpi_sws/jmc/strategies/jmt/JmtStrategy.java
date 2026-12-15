package org.mpi_sws.jmc.strategies.jmt;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.ReadValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.tracker.TrackActiveTasksStrategy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Explores the executions of a program under the happens-before model of the Java memory model
 * (JLS §17.4.5) in which every read reads a write that happens before it.
 *
 * <p>These are the <em>well-behaved</em> executions of JLS §17.4.8. They include executions
 * that no interleaving of the threads produces: a read of a field that is not volatile may read
 * any write of the field that happens before it and is not followed, in happens-before, by
 * another such write, also when a different write of another thread was executed in between.
 * The strategy therefore supplies the value of every field read itself, which requires the
 * agent option {@code readValues}.
 *
 * <p>Each iteration is one execution, and no execution is explored twice. An execution is
 * determined by the order of the accesses to volatile fields (the synchronization order) and by
 * the write each read of a non-volatile field reads; the strategy enumerates these choices
 * depth first:
 *
 * <ul>
 *   <li>a task runs without interruption up to its next access to a volatile field;
 *   <li>when every task stands before such an access, has finished, or waits at a join, the
 *       strategy chooses which access comes next; a volatile read reads the last volatile write
 *       of its field;
 *   <li>at a read of a non-volatile field the strategy chooses among the writes described
 *       above.
 * </ul>
 *
 * <p>Supported are reads and writes of instance and static fields, thread start and join.
 * Locks, monitors, wait and notify, atomic classes, futures, executors and message passing are
 * rejected with {@link JmcUnsupportedEventException}. Array elements are not instrumented and
 * keep the values in memory.
 */
public class JmtStrategy extends TrackActiveTasksStrategy {

    private static final Logger LOGGER = LogManager.getLogger(JmtStrategy.class);

    /**
     * The system property the agent sets to {@code true} when it instruments field reads to
     * take their values from the strategy.
     */
    public static final String READ_VALUES_PROPERTY = "jmc.agent.readValues";

    private enum Status {
        /** May run; the strategy has no choice to make for it. */
        FREE,
        /** Stands before an access to a volatile field. */
        AT_VOLATILE_ACCESS,
        /** Waits at a join for a task that has not finished. */
        AT_JOIN,
        FINISHED
    }

    private final ChoiceTrail trail = new ChoiceTrail();

    private JmtExecution execution = new JmtExecution();

    private final Map<Long, Status> status = new HashMap<>();

    /** For a task before an access to a volatile field: the event of the access. */
    private final Map<Long, JmcRuntimeEvent> pendingAccess = new HashMap<>();

    /** For a task that has read a field: the value the read takes when the task resumes. */
    private final Map<Long, ReadValue> pendingValue = new HashMap<>();

    /** For a task waiting at a join: the task it waits for. */
    private final Map<Long, Long> joining = new HashMap<>();

    /** The tasks started by another task; the main task is not among them. */
    private final Set<Long> startedByAnother = new HashSet<>();

    /** For a finished task that was started by another task: its last action. */
    private final Map<Long, Integer> lastAction = new HashMap<>();

    /** A failure found while choosing the next task, reported when the iteration is over. */
    private String failure;

    @Override
    public synchronized void initIteration(int iteration, JmcModelCheckerReport report)
            throws HaltCheckerException {
        super.initIteration(iteration, report);
        if (!Boolean.getBoolean(READ_VALUES_PROPERTY)) {
            throw HaltCheckerException.error(
                    "the strategy jmt needs the agent option readValues=true");
        }
        if (failure != null) {
            throw HaltCheckerException.error(failure);
        }
        if (iteration > 0 && !trail.advance()) {
            throw HaltCheckerException.ok();
        }
        execution = new JmtExecution();
        status.clear();
        pendingAccess.clear();
        pendingValue.clear();
        joining.clear();
        lastAction.clear();
        startedByAnother.clear();
    }

    @Override
    public synchronized void updateEvent(JmcRuntimeEvent event)
            throws HaltTaskException, HaltExecutionException {
        super.updateEvent(event);
        Long task = event.getTaskId();
        switch (event.getType()) {
            case START_EVENT:
                Long startedBy = event.getParam("startedBy");
                if (!task.equals(startedBy)) {
                    execution.start(startedBy, task);
                    startedByAnother.add(task);
                }
                status.put(task, Status.FREE);
                break;
            case FINISH_EVENT:
                finish(task);
                break;
            case JOIN_REQUEST_EVENT:
                join(task, event.getParam("waitingTask"));
                break;
            case JOIN_COMPLETE_EVENT:
                break;
            case READ_EVENT:
                read(task, event);
                break;
            case WRITE_EVENT:
                write(task, event);
                break;
            default:
                throw new JmcUnsupportedEventException(event.getType(), "the strategy jmt");
        }
    }

    private void finish(Long task) {
        status.put(task, Status.FINISHED);
        if (!startedByAnother.contains(task)) {
            return;
        }
        int last = execution.finish(task);
        lastAction.put(task, last);
        for (Map.Entry<Long, Long> waiting : new ArrayList<>(joining.entrySet())) {
            if (waiting.getValue().equals(task)) {
                execution.join(waiting.getKey(), last);
                status.put(waiting.getKey(), Status.FREE);
                joining.remove(waiting.getKey());
            }
        }
    }

    private void join(Long task, Long joined) {
        Integer last = lastAction.get(joined);
        if (last != null) {
            execution.join(task, last);
        } else if (status.containsKey(joined)) {
            joining.put(task, joined);
            status.put(task, Status.AT_JOIN);
        } else {
            throw HaltExecutionException.error(
                    "the strategy jmt does not support the join of a thread that is not started");
        }
    }

    private static FieldLocation location(JmcRuntimeEvent event) {
        return new FieldLocation(
                event.getParam("instance"), event.getParam("owner"), event.getParam("name"));
    }

    private void read(Long task, JmcRuntimeEvent event) {
        FieldLocation location = location(event);
        if (!execution.isKnown(location)) {
            // No write of this run has reached memory yet: memory holds the initial value.
            execution.register(location, true, location.load());
        }
        if (location.isVolatile()) {
            pendingAccess.put(task, event);
            status.put(task, Status.AT_VOLATILE_ACCESS);
            return;
        }
        List<JmtExecution.Write> options = execution.plainReadOptions(task, location);
        JmtExecution.Write source = options.get(trail.choose(options.size()));
        pendingValue.put(task, new ReadValue(execution.plainRead(task, location, source)));
    }

    private void write(Long task, JmcRuntimeEvent event) {
        FieldLocation location = location(event);
        if (!execution.isKnown(location)) {
            // The event of a write of an instance field precedes the write; the event of a
            // write of a static field follows it, so the initial value is lost.
            boolean before = !location.isStatic();
            execution.register(location, before, before ? location.load() : null);
        }
        if (location.isVolatile()) {
            pendingAccess.put(task, event);
            status.put(task, Status.AT_VOLATILE_ACCESS);
        } else {
            execution.plainWrite(task, location, event.getParam("newValue"));
        }
    }

    @Override
    public synchronized SchedulingChoice<?> nextTask() {
        Set<Long> active = getActiveTasks();
        List<Long> atAccess = new ArrayList<>();
        for (Long task : new TreeSet<>(status.keySet())) {
            if (!active.contains(task)) {
                continue;
            }
            if (status.get(task) == Status.FREE) {
                return resume(task);
            }
            if (status.get(task) == Status.AT_VOLATILE_ACCESS) {
                atAccess.add(task);
            }
        }
        if (atAccess.isEmpty()) {
            return null;
        }
        try {
            Long task = atAccess.get(trail.choose(atAccess.size()));
            JmcRuntimeEvent access = pendingAccess.remove(task);
            FieldLocation location = location(access);
            if (access.getType() == JmcRuntimeEvent.Type.WRITE_EVENT) {
                execution.volatileWrite(task, location, access.getParam("newValue"));
            } else {
                pendingValue.put(task, new ReadValue(execution.volatileRead(task, location)));
            }
            status.put(task, Status.FREE);
            return resume(task);
        } catch (IllegalStateException e) {
            // An exception would end the scheduler thread; stop the execution instead.
            LOGGER.error("The strategy jmt stops the execution: {}", e.getMessage());
            failure = e.getMessage();
            return SchedulingChoice.blockExecution();
        }
    }

    private SchedulingChoice<?> resume(Long task) {
        ReadValue value = pendingValue.remove(task);
        return value == null ? SchedulingChoice.task(task) : SchedulingChoice.task(task, value);
    }
}
