package org.mpi_sws.jmc.mp.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.List;

/**
 * {@link TaskTrace} and {@link LocalKey}: the key of a task is its anchor, the keys of its events
 * since the anchor, and its pending request. Under {@code VALUE} a checkpoint becomes the anchor;
 * under {@code FINE} it is an ordinary event. The identity of a message (sender and send index) is
 * compared under {@code FINE} only.
 */
class TaskTraceTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    private static TaskTrace main(Identity id, TraceEvent... events) {
        TaskTrace t = TaskTrace.ofMain(id);
        for (TraceEvent e : events) {
            t.append(e);
        }
        return t;
    }

    /** Under VALUE a checkpoint replaces the anchor and empties the suffix. */
    @Test
    void checkpointUnderValue() {
        TaskTrace t = main(Identity.VALUE, TraceEvent.chose(2, 1), TraceEvent.send(P2P, 3, ValueKey.of(7), 0));
        assertEquals(2, t.key().suffix().size());
        t.append(TraceEvent.checkpoint(ValueKey.of("idle")));
        LocalKey k = t.key();
        assertEquals(List.of(), k.suffix());
        assertNotEquals(LocalKey.MAIN, k.anchor());

        // Two different histories ending in the same declared state have one key.
        TaskTrace u = main(Identity.VALUE, TraceEvent.chose(2, 0), TraceEvent.checkpoint(ValueKey.of("idle")));
        assertEquals(k, u.key());
        assertEquals(k.hashCode(), u.key().hashCode());

        // A different declared value is a different key.
        TaskTrace w = main(Identity.VALUE, TraceEvent.checkpoint(ValueKey.of("busy")));
        assertNotEquals(k, w.key());

        // Events after the checkpoint form the new suffix.
        t.append(TraceEvent.chose(3, 2));
        u.append(TraceEvent.chose(3, 2));
        assertEquals(1, t.key().suffix().size());
        assertEquals(t.key(), u.key());
    }

    /** Under FINE a checkpoint is an ordinary event: the anchor stays, the suffix grows by one. */
    @Test
    void checkpointUnderFine() {
        TaskTrace t = main(Identity.FINE, TraceEvent.chose(2, 1));
        t.append(TraceEvent.checkpoint(ValueKey.of("idle")));
        LocalKey k = t.key();
        assertSame(LocalKey.MAIN, k.anchor());
        assertEquals(2, k.suffix().size());

        TaskTrace u = main(Identity.FINE, TraceEvent.chose(2, 0), TraceEvent.checkpoint(ValueKey.of("idle")));
        assertNotEquals(k, u.key());
        assertNotEquals(main(Identity.FINE).key(), main(Identity.FINE, TraceEvent.checkpoint(ValueKey.of(1))).key());
    }

    /** A send's index is compared under FINE only. */
    @Test
    void sendIndexFineOnly() {
        TraceEvent s0 = TraceEvent.send(P2P, 3, ValueKey.of(7), 0);
        TraceEvent s5 = TraceEvent.send(P2P, 3, ValueKey.of(7), 5);
        assertEquals(main(Identity.VALUE, s0).key(), main(Identity.VALUE, s5).key());
        assertNotEquals(main(Identity.FINE, s0).key(), main(Identity.FINE, s5).key());
        // The value, the destination and the model are compared under both.
        for (Identity id : Identity.values()) {
            assertNotEquals(main(id, s0).key(), main(id, TraceEvent.send(P2P, 3, ValueKey.of(8), 0)).key());
            assertNotEquals(main(id, s0).key(), main(id, TraceEvent.send(P2P, 4, ValueKey.of(7), 0)).key());
            assertNotEquals(main(id, s0).key(),
                    main(id, TraceEvent.send(CommunicationModel.ASYN, 3, ValueKey.of(7), 0)).key());
        }
    }

    /** A receive's sender and send index are compared under FINE only. */
    @Test
    void receiveSenderFineOnly() {
        TraceEvent fromA = TraceEvent.recv(P2P, true, ValueKey.of(7), 2, 0);
        TraceEvent fromB = TraceEvent.recv(P2P, true, ValueKey.of(7), 4, 0);
        TraceEvent fromA1 = TraceEvent.recv(P2P, true, ValueKey.of(7), 2, 1);
        assertEquals(main(Identity.VALUE, fromA).key(), main(Identity.VALUE, fromB).key());
        assertEquals(main(Identity.VALUE, fromA).key(), main(Identity.VALUE, fromA1).key());
        assertNotEquals(main(Identity.FINE, fromA).key(), main(Identity.FINE, fromB).key());
        assertNotEquals(main(Identity.FINE, fromA).key(), main(Identity.FINE, fromA1).key());
        for (Identity id : Identity.values()) {
            // Value, blocking flag and a read of nothing are compared under both.
            assertNotEquals(main(id, fromA).key(), main(id, TraceEvent.recv(P2P, true, ValueKey.of(8), 2, 0)).key());
            assertNotEquals(main(id, fromA).key(), main(id, TraceEvent.recv(P2P, false, ValueKey.of(7), 2, 0)).key());
            assertNotEquals(
                    main(id, TraceEvent.recvBottom(P2P)).key(),
                    main(id, TraceEvent.recv(P2P, false, ValueKey.of("⊥"), 2, 0)).key());
        }
    }

    /** Two tasks with equal traces are told apart by their starting contexts. */
    @Test
    void startingContextDistinguishes() {
        LocalKey ctxA = main(Identity.VALUE, TraceEvent.chose(2, 0), TraceEvent.start(2)).key();
        LocalKey ctxB = main(Identity.VALUE, TraceEvent.chose(2, 1), TraceEvent.start(2)).key();
        assertNotEquals(ctxA, ctxB);
        TaskTrace a = TaskTrace.ofStarted(Identity.VALUE, ctxA);
        TaskTrace b = TaskTrace.ofStarted(Identity.VALUE, ctxB);
        TaskTrace a2 = TaskTrace.ofStarted(Identity.VALUE,
                main(Identity.VALUE, TraceEvent.chose(2, 0), TraceEvent.start(2)).key());
        for (TaskTrace t : List.of(a, b, a2)) {
            t.append(TraceEvent.send(P2P, 1, ValueKey.of(1), 0));
        }
        assertNotEquals(a.key(), b.key());
        assertEquals(a.key(), a2.key());
        assertEquals(ctxA, a.key().anchor());
        // A started task is not main even with an empty starting trace.
        assertNotEquals(TaskTrace.ofMain(Identity.VALUE).key(),
                TaskTrace.ofStarted(Identity.VALUE, TaskTrace.ofMain(Identity.VALUE).key()).key());
    }

    /** A pending request is part of the key and is cleared by the event that completes it. */
    @Test
    void pendingRequest() {
        TaskTrace t = main(Identity.VALUE, TraceEvent.chose(2, 0));
        TaskTrace plain = main(Identity.VALUE, TraceEvent.chose(2, 0));
        assertFalse(t.waiting());
        assertNull(t.key().pending());

        t.request(TraceEvent.recvRequest(P2P, true));
        assertTrue(t.waiting());
        assertNotNull(t.key().pending());
        assertNotEquals(plain.key(), t.key());

        TaskTrace nb = main(Identity.VALUE, TraceEvent.chose(2, 0));
        nb.request(TraceEvent.recvRequest(P2P, false));
        assertNotEquals(nb.key(), t.key());
        TaskTrace ch = main(Identity.VALUE, TraceEvent.chose(2, 0));
        ch.request(TraceEvent.chooseRequest(3));
        assertNotEquals(ch.key(), t.key());

        TraceEvent answer = TraceEvent.recv(P2P, true, ValueKey.of(5), 3, 0);
        t.append(answer);
        plain.append(answer);
        assertFalse(t.waiting());
        assertNull(t.key().pending());
        assertEquals(plain.key(), t.key());
    }

    /** A deferred send's index is in the pending request under FINE only. */
    @Test
    void deferredSendIndexFineOnly() {
        TaskTrace v0 = main(Identity.VALUE);
        TaskTrace v1 = main(Identity.VALUE);
        v0.request(TraceEvent.deferredSend(CommunicationModel.MBOX, 3, ValueKey.of(1), 0));
        v1.request(TraceEvent.deferredSend(CommunicationModel.MBOX, 3, ValueKey.of(1), 1));
        assertEquals(v0.key(), v1.key());
        TaskTrace f0 = main(Identity.FINE);
        TaskTrace f1 = main(Identity.FINE);
        f0.request(TraceEvent.deferredSend(CommunicationModel.MBOX, 3, ValueKey.of(1), 0));
        f1.request(TraceEvent.deferredSend(CommunicationModel.MBOX, 3, ValueKey.of(1), 1));
        assertNotEquals(f0.key(), f1.key());
    }

    /** A key is a snapshot: later appends do not change it. */
    @Test
    void keyIsSnapshot() {
        TaskTrace t = main(Identity.VALUE, TraceEvent.chose(2, 0));
        LocalKey before = t.key();
        t.append(TraceEvent.chose(2, 1));
        assertEquals(1, before.suffix().size());
        assertNotEquals(before, t.key());
    }

    /**
     * A created, not started task: its key has the CREATED anchor, no event and no request; it
     * differs from main's and from a started task's key; two created tasks have equal keys. After
     * {@code start(ctx)} its key equals that of {@code ofStarted(ctx)}, under both identities, and
     * differs from the key before.
     */
    @Test
    void createdThenStarted() {
        for (Identity id : Identity.values()) {
            LocalKey ctx = main(id, TraceEvent.chose(2, 0), TraceEvent.start(2)).key();
            TaskTrace t = TaskTrace.ofCreated(id);
            LocalKey before = t.key();
            assertSame(LocalKey.CREATED, before.anchor());
            assertEquals(List.of(), before.suffix());
            assertNull(before.pending());
            assertFalse(t.waiting());
            assertEquals(before, TaskTrace.ofCreated(id).key());
            assertNotEquals(TaskTrace.ofMain(id).key(), before);
            assertNotEquals(TaskTrace.ofStarted(id, ctx).key(), before);
            assertNotEquals(TaskTrace.ofStarted(id, TaskTrace.ofMain(id).key()).key(), before);

            t.start(ctx);
            assertNotEquals(before, t.key());
            assertEquals(TaskTrace.ofStarted(id, ctx).key(), t.key());
            assertEquals(ctx, t.key().anchor());
            assertEquals(LocalKey.CREATED, before.anchor(), "an earlier key is a snapshot");

            TraceEvent e = TraceEvent.send(P2P, 1, ValueKey.of(1), 0);
            t.append(e);
            TaskTrace s = TaskTrace.ofStarted(id, ctx);
            s.append(e);
            assertEquals(s.key(), t.key());
        }
    }

    /**
     * {@code start} is refused unless the task is created and not started: a second start; a start
     * after an event or a request of the task; a start of main or of a started task.
     */
    @Test
    void startRefusedUnlessCreated() {
        for (Identity id : Identity.values()) {
            LocalKey ctx = main(id, TraceEvent.start(2)).key();
            TaskTrace twice = TaskTrace.ofCreated(id);
            twice.start(ctx);
            assertThrows(IllegalStateException.class, () -> twice.start(ctx),
                    "start twice under " + id);
            TaskTrace afterEvent = TaskTrace.ofCreated(id);
            afterEvent.append(TraceEvent.chose(2, 0));
            assertThrows(IllegalStateException.class,
                    () -> afterEvent.start(ctx), "start after an event under " + id);
            TaskTrace afterRequest = TaskTrace.ofCreated(id);
            afterRequest.request(TraceEvent.recvRequest(P2P, true));
            assertThrows(IllegalStateException.class,
                    () -> afterRequest.start(ctx), "start after a request under " + id);
            TaskTrace mainTask = TaskTrace.ofMain(id);
            assertThrows(IllegalStateException.class,
                    () -> mainTask.start(ctx), "start of main under " + id);
            TaskTrace started = TaskTrace.ofStarted(id, ctx);
            assertThrows(IllegalStateException.class,
                    () -> started.start(ctx), "start of a started task under " + id);
        }
    }
}
