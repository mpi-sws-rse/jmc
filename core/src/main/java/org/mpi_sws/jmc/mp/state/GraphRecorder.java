package org.mpi_sws.jmc.mp.state;

import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Builds the execution graph of one execution as its events happen.
 *
 * <p>The graph has the message events of every task (sends, receives with what they read,
 * nondeterministic choices) and a block event for a task that ends blocked. A task's start and a
 * completed await order events of different tasks; they are kept as the graph's {@code hb} edges by
 * this rule, the one the Must strategy uses, so that the two produce equal graphs:
 * <ul>
 *   <li>when a task starts, the events its first event must follow are its starter's last event (if
 *       any) and whatever the starter's own next event still has to follow;</li>
 *   <li>when a task completes an await, its next event must follow the awaited task's last event (if
 *       any) and whatever that task's next event still had to follow.</li>
 * </ul>
 * The pending predecessors of a task are attached to the next event the task adds.
 */
public final class GraphRecorder {

    private final ExecutionGraph.Builder builder = new ExecutionGraph.Builder();
    private final Map<Long, Long> length = new HashMap<>();
    private final Map<Long, Set<EventKey>> pending = new HashMap<>();
    private final Map<List<Long>, EventKey> sends = new HashMap<>();

    private EventKey next(long task) {
        long at = length.merge(task, 1L, Long::sum) - 1;
        return new EventKey(task, at);
    }

    private void attach(long task, EventKey key) {
        Set<EventKey> before = pending.remove(task);
        if (before != null) {
            for (EventKey h : before) {
                builder.hb(h, key);
            }
        }
    }

    private EventKey last(long task) {
        long n = length.getOrDefault(task, 0L);
        return n > 0 ? new EventKey(task, n - 1) : null;
    }

    /**
     * Adds a send.
     *
     * @param task the sender
     * @param sendIndex the index of the send among its sender's sends
     * @param model its model
     * @param dst the destination
     * @param value the message
     * @param annotation the visibility the call gave the send
     */
    public void send(
            long task, long sendIndex, CommunicationModel model, Tid dst, MpMessage value, Annotation annotation) {
        EventKey key = next(task);
        builder.add(GraphEvent.of(key, new MpLabel.Send(model, Tid.of(dst.raw()), value, annotation)));
        attach(task, key);
        sends.put(List.of(task, sendIndex), key);
    }

    /**
     * Adds a receive that read a message.
     *
     * @param task the receiver
     * @param model its model
     * @param blocking whether it is blocking
     * @param guard its guard
     * @param src the sender of the message read
     * @param sendIndex the index of the message among its sender's sends
     * @param annotation the visibility the call gave the receive
     * @throws IllegalStateException if that send was not added
     */
    public void recv(
            long task, CommunicationModel model, boolean blocking, Predicate<MpMessage> guard, long src,
            long sendIndex, Annotation annotation) {
        EventKey send = sends.get(List.of(src, sendIndex));
        if (send == null) {
            throw new IllegalStateException("task " + task + " reads send " + sendIndex + " of task " + src
                    + ", which was not recorded");
        }
        EventKey key = next(task);
        builder.add(GraphEvent.receive(key, new MpLabel.Recv(model, blocking, annotation), guard));
        attach(task, key);
        builder.readsFrom(key, send);
    }

    /**
     * Adds a non-blocking receive that read nothing.
     *
     * @param task the receiver
     * @param model its model
     * @param guard its guard
     * @param annotation the visibility the call gave the receive
     */
    public void recvBottom(
            long task, CommunicationModel model, Predicate<MpMessage> guard, Annotation annotation) {
        EventKey key = next(task);
        builder.add(GraphEvent.receive(key, new MpLabel.Recv(model, false, annotation), guard));
        attach(task, key);
        builder.readsBottom(key);
    }

    /**
     * Adds a nondeterministic choice.
     *
     * @param task the choosing task
     * @param optionCount the number of options
     * @param chosen the index chosen
     */
    public void chose(long task, int optionCount, int chosen) {
        EventKey key = next(task);
        builder.add(GraphEvent.of(key, new MpLabel.Nondet(optionCount, chosen)));
        attach(task, key);
    }

    /**
     * Adds the block event of a task that ends blocked.
     *
     * @param task the task
     */
    public void block(long task) {
        EventKey key = next(task);
        builder.add(GraphEvent.of(key, new MpLabel.Block()));
        attach(task, key);
    }

    /**
     * Records that a task started.
     *
     * @param task the started task
     * @param starter the task that started it
     */
    public void started(long task, long starter) {
        Set<EventKey> frontier = new HashSet<>(pending.getOrDefault(starter, Set.of()));
        EventKey l = last(starter);
        if (l != null) {
            frontier.add(l);
        }
        pending.put(task, frontier);
    }

    /**
     * Records that a task completed an await.
     *
     * @param joiner the awaiting task
     * @param joined the awaited task
     */
    public void joined(long joiner, long joined) {
        Set<EventKey> into = pending.computeIfAbsent(joiner, t -> new HashSet<>());
        EventKey l = last(joined);
        if (l != null) {
            into.add(l);
        }
        into.addAll(pending.getOrDefault(joined, Set.of()));
    }

    /**
     * The graph of the events added so far.
     *
     * @return the graph
     */
    public ExecutionGraph build() {
        return builder.build();
    }
}
