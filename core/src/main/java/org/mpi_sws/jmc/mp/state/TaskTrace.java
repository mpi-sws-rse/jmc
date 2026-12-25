package org.mpi_sws.jmc.mp.state;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The trace of one task in one execution, kept in the form its {@link LocalKey} needs.
 *
 * <p>Events are appended in the order the task raises them. A request (a receive or a choice waiting
 * for its answer, a deferred send, a request that is never answered) is held aside as the task's
 * pending request until {@link #append} records the event that completes it.
 *
 * <p>Under {@link Identity#VALUE} a {@link TraceEvent.Kind#CHECKPOINT} replaces the anchor by the
 * declared value and empties the suffix: the task has declared that its behaviour from there on
 * depends only on that value. Under {@link Identity#FINE} a checkpoint is an ordinary event.
 */
public final class TaskTrace {

    private final Identity identity;
    private Object anchor;
    private final List<Object> suffix = new ArrayList<>();
    private Object pending;

    private TaskTrace(Identity identity, Object anchor) {
        this.identity = Objects.requireNonNull(identity, "identity");
        this.anchor = Objects.requireNonNull(anchor, "anchor");
    }

    /**
     * The trace of the main task, empty.
     *
     * @param identity the identity in force
     * @return the trace
     */
    public static TaskTrace ofMain(Identity identity) {
        return new TaskTrace(identity, LocalKey.MAIN);
    }

    /**
     * The trace of a task that was just started, empty.
     *
     * @param identity the identity in force
     * @param startingContext the key of the starting task, taken right after the start event was
     *     appended to its trace
     * @return the trace
     */
    public static TaskTrace ofStarted(Identity identity, LocalKey startingContext) {
        return new TaskTrace(identity, startingContext);
    }

    /**
     * The trace of a task that is created and not yet started: it has no event and its key's anchor
     * is {@link LocalKey#CREATED} until {@link #start}.
     *
     * @param identity the identity in force
     * @return the trace
     */
    public static TaskTrace ofCreated(Identity identity) {
        return new TaskTrace(identity, LocalKey.CREATED);
    }

    /**
     * Starts a task made by {@link #ofCreated}: gives it its starting context.
     *
     * @param startingContext the key of the starting task, taken right after the start event was
     *     appended to its trace
     * @throws IllegalStateException if the task is not created-and-not-started
     */
    public void start(LocalKey startingContext) {
        if (anchor != LocalKey.CREATED || !suffix.isEmpty() || pending != null) {
            throw new IllegalStateException("the task is already started");
        }
        anchor = Objects.requireNonNull(startingContext, "startingContext");
    }

    /**
     * Records an event the task raised, completing its pending request if it has one.
     *
     * @param event the event; not a request
     */
    public void append(TraceEvent event) {
        pending = null;
        if (event.kind() == TraceEvent.Kind.CHECKPOINT && identity == Identity.VALUE) {
            anchor = List.of(TraceEvent.Kind.CHECKPOINT, event.declared());
            suffix.clear();
        } else {
            suffix.add(event.key(identity));
        }
    }

    /**
     * Records the request the task is now waiting on.
     *
     * @param request the request
     */
    public void request(TraceEvent request) {
        pending = request.key(identity);
    }

    /**
     * Whether the task is waiting on a request.
     *
     * @return {@code true} iff a request is pending
     */
    public boolean waiting() {
        return pending != null;
    }

    /**
     * The task's key now.
     *
     * @return an immutable snapshot
     */
    public LocalKey key() {
        return new LocalKey(anchor, suffix, pending);
    }
}
