package org.mpi_sws.jmc.mp.state;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The trace of one task in one execution, kept in the form its {@link LocalKey} needs.
 *
 * <p>Events are appended in the order they are recorded; the start of a task is an event of the task that
 * starts it. A request (a receive or a choice waiting for its answer, a deferred send, an await that has not
 * completed, main's final request, or a request that is never answered) is held aside as the task's pending
 * request until {@link #append} records the event that completes it.
 *
 * <p>Under {@link Identity#VALUE} a {@link TraceEvent.Kind#CHECKPOINT} replaces the anchor by the pair of
 * that kind and the declared value, and empties the suffix: the task has declared that its behaviour from
 * there on depends only on that value. Under {@link Identity#FINE} a checkpoint is an ordinary event.
 */
public final class TaskTrace {

    /**
     * The identity in force: it decides what a key keeps of an event, and whether a declared state is
     * honoured.
     */
    private final Identity identity;

    /**
     * Where the suffix is counted from; never {@code null}. {@link LocalKey} lists the possible values. It
     * changes when the task is started ({@link #start}) and, under {@link Identity#VALUE}, when the task
     * declares a state ({@link #append}).
     */
    private Object anchor;

    /**
     * The keys of the events recorded since the anchor, in order; emptied when a declared state becomes the
     * anchor.
     */
    private final List<Object> suffix = new ArrayList<>();

    /**
     * The key of the request the task is waiting on, or {@code null} if it waits on none. Set by {@link
     * #request}, cleared by the next {@link #append}.
     */
    private Object pending;

    /**
     * Creates an empty trace.
     *
     * @param identity the identity in force
     * @param anchor where the trace is counted from
     * @throws NullPointerException if an argument is {@code null}
     */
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
        // The anchor is compared by identity: CREATED is a unique object, and only a task that is not started
        // has it. Such a task runs no code, so it can have neither events nor a request.
        if (anchor != LocalKey.CREATED || !suffix.isEmpty() || pending != null) {
            throw new IllegalStateException("the task is already started");
        }
        anchor = Objects.requireNonNull(startingContext, "startingContext");
    }

    /**
     * Records an event that belongs to this task's trace (one it raised, or the start of a task it started),
     * and clears its pending request if it has one.
     *
     * @param event the event; not a request
     */
    public void append(TraceEvent event) {
        // A task raises nothing while it waits, so in a correct sequence of calls the request, if there is
        // one, is over: this event is its answer or, for a request that is never answered, the end of the
        // task. The class relies on the caller for that and does not check it.
        pending = null;
        if (event.kind() == TraceEvent.Kind.CHECKPOINT && identity == Identity.VALUE) {
            // The kind is part of the anchor, so that a declared value is never equal to an anchor of another
            // sort. What the task did before the declaration is forgotten: this is what lets two different
            // histories meet in one state.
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
        // LocalKey copies the suffix, so the snapshot does not follow later events.
        return new LocalKey(anchor, suffix, pending);
    }
}
