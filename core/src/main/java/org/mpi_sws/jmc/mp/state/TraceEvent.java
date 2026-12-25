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
        /**
         * A declared state: the task states that its behaviour from here on depends only on the given value.
         * Limitation: only the state layer supports it. The strategy {@code mp-state} offers programs no call
         * for it, so its traces contain none.
         */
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
        /** Main's final request; also recorded as an event when it is answered. */
        DRAIN
    }

    /**
     * Stands in the key for the message of a receive that read nothing. A message is held as a {@link
     * ValueKey}, never as a string, so the two cannot be equal.
     */
    private static final String BOTTOM = "⊥";

    /** What the event is; part of every key. */
    private final Kind kind;

    /** The parts that both identities compare, in the order the factory method lists them; unmodifiable. */
    private final List<Object> value;

    /**
     * The parts that only {@link Identity#FINE} compares, which say which send a message is; empty for an
     * event that involves no message.
     */
    private final List<Object> fine;

    /** The declared value of a {@link Kind#CHECKPOINT}; {@code null} for every other kind. */
    private final ValueKey declared;

    /**
     * Creates an event from its parts.
     *
     * @param kind the kind
     * @param value the parts both identities compare; unmodifiable
     * @param fine the parts only {@link Identity#FINE} compares; unmodifiable
     * @param declared the declared value, or {@code null}
     */
    private TraceEvent(Kind kind, List<Object> value, List<Object> fine, ValueKey declared) {
        this.kind = kind;
        this.value = value;
        this.fine = fine;
        this.declared = declared;
    }

    /**
     * Creates an event that is the same under both identities and declares no state.
     *
     * @param kind the kind
     * @param value its parts
     * @return the event
     */
    private static TraceEvent of(Kind kind, Object... value) {
        return new TraceEvent(kind, list(value), List.of(), null);
    }

    /**
     * The given parts as an unmodifiable list.
     *
     * @param parts the parts
     * @return the list
     */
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
     * Main's final request; the same event is recorded again when the request is answered.
     *
     * @return the event of the request or of its answer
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
        // The kind comes first: events of two kinds can have the same parts, as the creation and the start of
        // one task do.
        return identity == Identity.FINE ? List.of(kind, value, fine) : List.of(kind, value);
    }

    /**
     * The kind and the parts, those that say which send a message is last; for messages to the user.
     *
     * @return the text
     */
    @Override
    public String toString() {
        return kind + value.toString() + (fine.isEmpty() ? "" : fine.toString());
    }
}
