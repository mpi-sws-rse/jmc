package org.mpi_sws.jmc.mp.checkpoint;

import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.mp.CheckpointAware;
import org.mpi_sws.jmc.strategies.mp.DeclaredState;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * A strategy that uses checkpoints: mp-random, plus a log of the events it receives and of its scheduling choices.
 * Installed with {@code JmcCheckerConfiguration.Builder.strategyConstructor}; no test seam in production is needed.
 * A checkpoint event is logged and not passed on, so mp-random's own choices are those of the run without it.
 *
 * <p>It obeys the active-run rule of DESIGN-A.md 2.1: {@code usesCheckpoints()} is false before the first iteration and
 * from the tear-down on, so a test leaves no strategy behind that acts on later calls in the same JVM.
 *
 * <p>TRANSPORT ONLY as to refusals: {@link #refuseCallInEvaluation()} notes that it was asked and records no refusal,
 * so a run whose program swallows the exception ends normally. The interface demands more of a real strategy; the
 * fixture that obeys it is {@link LatchingRecorder}.
 */
public class CheckpointRecorder extends MpRandomSchedulingStrategy implements CheckpointAware {

    /**
     * One log entry: an event, or a scheduling choice ({@code type} is {@code null}).
     *
     * @param type the event type, or {@code null} for a choice
     * @param task the event's task, or the chosen one
     * @param thread the delivering thread
     * @param hasState whether the event has a parameter {@code state}
     * @param held whether that parameter is a {@code DeclaredState}
     * @param state the declared object, by reference: the holder's content, or the parameter if it is no holder
     */
    public record Entry(JmcRuntimeEvent.Type type, Long task, Thread thread, boolean hasState, boolean held,
                        Object state) {

        /** Whether this is a checkpoint event. */
        public boolean isCheckpoint() {
            return type == JmcRuntimeEvent.Type.MP_CHECKPOINT_EVENT;
        }

        /** The entry as text, without the state (whose methods must not be called). */
        public String text() {
            return (type == null ? "NEXT" : type.name()) + " " + task;
        }
    }

    /**
     * One call of {@link #refuseCallInEvaluation()}.
     *
     * @param thread the asking thread
     * @param eventsBefore the checkpoint events received before it
     */
    public record Ask(Thread thread, int eventsBefore) {}

    private final boolean uses;
    private volatile boolean active;
    private final List<Ask> asks = new ArrayList<>();
    private final List<Entry> log = new ArrayList<>();

    /**
     * Creates the strategy.
     *
     * @param uses the answer of {@link #usesCheckpoints()} while a run is active
     * @param seed the seed
     * @param reportPath the report path
     */
    public CheckpointRecorder(boolean uses, long seed, String reportPath) {
        super(seed, reportPath);
        this.uses = uses;
    }

    @Override
    public boolean usesCheckpoints() {
        return uses && active;
    }

    @Override
    public void initIteration(int iteration, JmcModelCheckerReport report) {
        active = true;
        super.initIteration(iteration, report);
    }

    @Override
    public void teardown(JmcModelCheckerReport report) {
        active = false;
        super.teardown(report);
    }

    /** Notes the question, then answers {@link #evaluating()}. */
    @Override
    public boolean refuseCallInEvaluation() {
        synchronized (log) {
            asks.add(new Ask(Thread.currentThread(), checkpoints().size()));
        }
        return evaluating();
    }

    /** Whether the calling thread is evaluating program code for this strategy; {@code false} here. */
    protected boolean evaluating() {
        return false;
    }

    /** The calls of {@link #refuseCallInEvaluation()} so far, a copy. */
    public List<Ask> asks() {
        synchronized (log) {
            return new ArrayList<>(asks);
        }
    }

    @Override
    public void updateEvent(JmcRuntimeEvent event) {
        Map<String, Object> ps = event.getParams();
        add(new Entry(event.getType(), event.getTaskId(), Thread.currentThread(),
                ps != null && ps.containsKey("state"), ps != null && ps.get("state") instanceof DeclaredState,
                ps == null ? null : unwrap(ps.get("state"))));
        if (event.getType() == JmcRuntimeEvent.Type.MP_CHECKPOINT_EVENT) {
            onCheckpoint();
            return;
        }
        super.updateEvent(event);
    }

    /** The instance fields of the holder. */
    static List<Field> holderFields() {
        return Arrays.stream(DeclaredState.class.getDeclaredFields())
                .filter(f -> !Modifier.isStatic(f.getModifiers()) && !f.isSynthetic()).toList();
    }

    /** The content of a holder, read from its one field (DESIGN-A names no accessor); any other object as it is. */
    static Object unwrap(Object parameter) {
        if (!(parameter instanceof DeclaredState)) {
            return parameter;
        }
        try {
            Field f = holderFields().get(0);
            f.setAccessible(true);
            return f.get(parameter);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Called on the delivering thread, during the delivery of a checkpoint event. */
    protected void onCheckpoint() {
    }

    @Override
    public SchedulingChoice<?> nextTask() {
        SchedulingChoice<?> c = super.nextTask();
        if (c != null) {
            add(new Entry(null, c.getTaskId(), Thread.currentThread(), false, false, null));
        }
        return c;
    }

    private void add(Entry e) {
        synchronized (log) {
            log.add(e);
        }
    }

    /** The log so far, a copy. */
    public List<Entry> log() {
        synchronized (log) {
            return new ArrayList<>(log);
        }
    }

    /** The checkpoint events so far. */
    public List<Entry> checkpoints() {
        return log().stream().filter(Entry::isCheckpoint).toList();
    }
}
