package org.mpi_sws.jmc.mp.state;

import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * One event of a task's trace, or one request a task is waiting on.
 *
 * <p>An event has a part that every {@link Identity} compares (its kind, model, destination, values,
 * answers) and a part only {@link Identity#FINE} compares (which send a message is: its sender and
 * send index). A receive guard is not part of an event: a task is deterministic, so its guard is a
 * function of its trace.
 */
public final class TraceEvent {

    /** The kinds of event. */
    public enum Kind {
        /** A send. */
        SEND,
        /** A receive with its answer. */
        RECV,
        /** A nondeterministic choice with its answer. */
        CHOOSE,
        /** The creation of a task. */
        CREATE,
        /** The start of a task. */
        START,
        /** A completed await. */
        AWAIT,
        /** The end of the task. */
        FINISH,
        /** A declared state. */
        CHECKPOINT,
        /** A receive waiting for its answer. */
        RECV_REQUEST,
        /** A nondeterministic choice waiting for its answer. */
        CHOOSE_REQUEST,
        /** A send whose emission is deferred. */
        DEFERRED_SEND,
        /** An await that was requested and has not completed. */
        AWAIT_REQUEST,
        /** An await of a task that ended blocked; never answered. */
        AWAIT_OF_BLOCKED,
        /** A failed assume; never answered. */
        ASSUME,
        /** Main's final request. */
        DRAIN
    }

    private static final String BOTTOM = "⊥";

    private final Kind kind;
    private final List<Object> value;
    private final List<Object> fine;
    private final ValueKey declared;

    private TraceEvent(Kind kind, List<Object> value, List<Object> fine, ValueKey declared) {
        this.kind = kind;
        this.value = value;
        this.fine = fine;
        this.declared = declared;
    }

    private static TraceEvent of(Kind kind, Object... value) {
        return new TraceEvent(kind, list(value), List.of(), null);
    }

    private static List<Object> list(Object... parts) {
        return Collections.unmodifiableList(new ArrayList<>(Arrays.asList(parts)));
    }

    /**
     * A send.
     *
     * @param model its model
     * @param dst the destination task
     * @param value the key of the message
     * @param sendIndex the index of this send among its sender's sends
     * @return the event
     */
    public static TraceEvent send(CommunicationModel model, long dst, ValueKey value, long sendIndex) {
        return new TraceEvent(Kind.SEND, list(model, dst, value), list(sendIndex), null);
    }

    /**
     * A receive that read a message.
     *
     * @param model its model
     * @param blocking whether it is a blocking receive
     * @param value the key of the message read
     * @param src the sender of the message
     * @param sendIndex the index of the message among its sender's sends
     * @return the event
     */
    public static TraceEvent recv(
            CommunicationModel model, boolean blocking, ValueKey value, long src, long sendIndex) {
        return new TraceEvent(Kind.RECV, list(model, blocking, value), list(src, sendIndex), null);
    }

    /**
     * A non-blocking receive that read nothing.
     *
     * @param model its model
     * @return the event
     */
    public static TraceEvent recvBottom(CommunicationModel model) {
        return of(Kind.RECV, model, false, BOTTOM);
    }

    /**
     * A nondeterministic choice with its answer.
     *
     * @param optionCount the number of options
     * @param chosen the index chosen
     * @return the event
     */
    public static TraceEvent chose(int optionCount, int chosen) {
        return of(Kind.CHOOSE, optionCount, chosen);
    }

    /**
     * The creation of a task.
     *
     * @param child the created task
     * @return the event
     */
    public static TraceEvent create(long child) {
        return of(Kind.CREATE, child);
    }

    /**
     * The start of a task.
     *
     * @param child the started task
     * @return the event
     */
    public static TraceEvent start(long child) {
        return of(Kind.START, child);
    }

    /**
     * A completed await.
     *
     * @param target the awaited task
     * @return the event
     */
    public static TraceEvent await(long target) {
        return of(Kind.AWAIT, target);
    }

    /**
     * The end of the task.
     *
     * @param failed whether the task's body failed
     * @return the event
     */
    public static TraceEvent finish(boolean failed) {
        return of(Kind.FINISH, failed);
    }

    /**
     * A declared state.
     *
     * @param state the key of the declared value
     * @return the event
     */
    public static TraceEvent checkpoint(ValueKey state) {
        return new TraceEvent(Kind.CHECKPOINT, list(state), List.of(), state);
    }

    /**
     * A receive waiting for its answer.
     *
     * @param model its model
     * @param blocking whether it is a blocking receive
     * @return the request
     */
    public static TraceEvent recvRequest(CommunicationModel model, boolean blocking) {
        return of(Kind.RECV_REQUEST, model, blocking);
    }

    /**
     * A nondeterministic choice waiting for its answer.
     *
     * @param optionCount the number of options
     * @return the request
     */
    public static TraceEvent chooseRequest(int optionCount) {
        return of(Kind.CHOOSE_REQUEST, optionCount);
    }

    /**
     * A send whose emission is deferred.
     *
     * @param model its model
     * @param dst the destination task
     * @param value the key of the message
     * @param sendIndex the index of this send among its sender's sends
     * @return the request
     */
    public static TraceEvent deferredSend(CommunicationModel model, long dst, ValueKey value, long sendIndex) {
        return new TraceEvent(Kind.DEFERRED_SEND, list(model, dst, value), list(sendIndex), null);
    }

    /**
     * An await that was requested and has not completed.
     *
     * @param target the awaited task
     * @return the request
     */
    public static TraceEvent awaitRequest(long target) {
        return of(Kind.AWAIT_REQUEST, target);
    }

    /**
     * An await of a task that ended blocked.
     *
     * @param target the awaited task
     * @return the request
     */
    public static TraceEvent awaitOfBlocked(long target) {
        return of(Kind.AWAIT_OF_BLOCKED, target);
    }

    /**
     * A failed assume.
     *
     * @return the request
     */
    public static TraceEvent assume() {
        return of(Kind.ASSUME);
    }

    /**
     * Main's final request.
     *
     * @return the request
     */
    public static TraceEvent drain() {
        return of(Kind.DRAIN);
    }

    /**
     * The kind of this event.
     *
     * @return the kind
     */
    public Kind kind() {
        return kind;
    }

    /**
     * The declared value of a {@link Kind#CHECKPOINT}.
     *
     * @return its key, or {@code null} for any other kind
     */
    public ValueKey declared() {
        return declared;
    }

    /**
     * What a state key compares of this event.
     *
     * @param identity the identity in force
     * @return an immutable value with value equality
     */
    public Object key(Identity identity) {
        return identity == Identity.FINE ? List.of(kind, value, fine) : List.of(kind, value);
    }

    @Override
    public String toString() {
        return kind + value.toString() + (fine.isEmpty() ? "" : fine.toString());
    }
}
