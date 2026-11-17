package org.mpi_sws.jmc.mp.state;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.consistency.TaskClocks;
import org.mpi_sws.jmc.mp.consistency.VectorClock;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Envelope;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.semantics.Buffers;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * {@link StateKey} over real {@link Buffers}: pending messages are compared per model in the shape
 * the delivery rules read them (asyn and cd bags per destination, p2p sequences per channel, mbox
 * sequences per destination), by {@link ValueKey}, without sender and send index under
 * {@code VALUE} where the shape does not hold them, with both under {@code FINE}.
 *
 * <p>Tasks: 1 is main, 2 and 4 are senders, 3 is a receiver.
 */
class StateKeyTest {

    private record Msg(int n) implements MpMessage {}

    private record TidMsg(Tid t) implements MpMessage {}

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final CommunicationModel MBOX = CommunicationModel.MBOX;
    private static final CommunicationModel CD = CommunicationModel.CD;

    private static Envelope env(long src, long idx, long dst, CommunicationModel m, MpMessage v) {
        return new Envelope(Tid.of(src), idx, Tid.of(dst), m, v);
    }

    /** Four tasks, each with a one-event trace naming it. */
    private static Map<Long, LocalKey> locals() {
        Map<Long, LocalKey> m = new TreeMap<>();
        for (long t = 1; t <= 4; t++) {
            m.put(t, new LocalKey(LocalKey.MAIN, List.of("task " + t), null));
        }
        return m;
    }

    private static Buffers emit(Envelope... es) {
        Buffers b = Buffers.withoutClocks();
        for (Envelope e : es) {
            b = b.emit(e, null);
        }
        return b;
    }

    private static StateKey key(Buffers b, Identity id) {
        return StateKey.of(locals(), b, null, id);
    }

    private static void same(Buffers x, Buffers y, Identity id) {
        StateKey kx = key(x, id);
        StateKey ky = key(y, id);
        assertEquals(kx, ky, id + ": " + kx + " vs " + ky);
        assertEquals(kx.hashCode(), ky.hashCode());
    }

    private static void differ(Buffers x, Buffers y, Identity id) {
        assertNotEquals(key(x, id), key(y, id), id + ": " + x + " vs " + y);
    }

    /** Two asyn sends to one destination, emitted in either order: one state. */
    @Test
    void asynEmissionOrderIrrelevant() {
        Envelope a = env(2, 0, 3, ASYN, new Msg(1));
        Envelope b = env(4, 0, 3, ASYN, new Msg(2));
        for (Identity id : Identity.values()) {
            same(emit(a, b), emit(b, a), id);
        }
        Envelope a1 = env(2, 1, 3, ASYN, new Msg(2));
        for (Identity id : Identity.values()) {
            same(emit(a, a1), emit(a1, a), id);
        }
    }

    /**
     * The asyn buffer is a bag of values: sender 2 sends 1 and sender 4 sends 2, against sender 2
     * sends 2 and sender 4 sends 1. Under VALUE the bag is {1, 2} in both; under FINE they differ.
     */
    @Test
    void asynBagIsMultisetOfValues() {
        Buffers x = emit(env(2, 0, 3, ASYN, new Msg(1)), env(4, 0, 3, ASYN, new Msg(2)));
        Buffers y = emit(env(2, 0, 3, ASYN, new Msg(2)), env(4, 0, 3, ASYN, new Msg(1)));
        same(x, y, Identity.VALUE);
        differ(x, y, Identity.FINE);
        // Multiplicity counts.
        Buffers twice = emit(env(2, 0, 3, ASYN, new Msg(1)), env(4, 0, 3, ASYN, new Msg(1)));
        Buffers once = emit(env(2, 0, 3, ASYN, new Msg(1)));
        differ(twice, once, Identity.VALUE);
    }

    /** Sends on two different p2p channels to one destination, in either order: one state. */
    @Test
    void p2pTwoChannelsOrderIrrelevant() {
        Envelope a = env(2, 0, 3, P2P, new Msg(1));
        Envelope b = env(4, 0, 3, P2P, new Msg(2));
        for (Identity id : Identity.values()) {
            same(emit(a, b), emit(b, a), id);
        }
    }

    /** Within one p2p channel the order is the FIFO order and matters. */
    @Test
    void p2pOrderWithinChannelMatters() {
        Buffers x = emit(env(2, 0, 3, P2P, new Msg(1)), env(2, 1, 3, P2P, new Msg(2)));
        Buffers y = emit(env(2, 0, 3, P2P, new Msg(2)), env(2, 1, 3, P2P, new Msg(1)));
        for (Identity id : Identity.values()) {
            differ(x, y, id);
        }
    }

    /** The channel is part of a p2p entry even under VALUE: 2 to 3 is not 4 to 3. */
    @Test
    void differentChannel() {
        for (Identity id : Identity.values()) {
            differ(emit(env(2, 0, 3, P2P, new Msg(1))), emit(env(4, 0, 3, P2P, new Msg(1))), id);
        }
    }

    /** A different value, destination or model is a different state. */
    @Test
    void differentValueDestinationModel() {
        for (Identity id : Identity.values()) {
            differ(emit(env(2, 0, 3, ASYN, new Msg(1))), emit(env(2, 0, 3, ASYN, new Msg(2))), id);
            differ(emit(env(2, 0, 3, P2P, new Msg(1))), emit(env(2, 0, 3, P2P, new Msg(2))), id);
            differ(emit(env(2, 0, 3, MBOX, new Msg(1))), emit(env(2, 0, 3, MBOX, new Msg(2))), id);
            differ(emit(env(2, 0, 3, ASYN, new Msg(1))), emit(env(2, 0, 4, ASYN, new Msg(1))), id);
            differ(emit(env(2, 0, 3, ASYN, new Msg(1))), emit(env(2, 0, 3, MBOX, new Msg(1))), id);
            differ(emit(env(2, 0, 3, ASYN, new Msg(1))), emit(env(2, 0, 3, P2P, new Msg(1))), id);
            differ(emit(env(2, 0, 3, MBOX, new Msg(1))), emit(env(2, 0, 3, P2P, new Msg(1))), id);
            differ(emit(env(2, 0, 3, ASYN, new Msg(1))), emit(), id);
        }
    }

    /**
     * Values are compared by ValueKey, not by equals: two messages holding task 2 with and without
     * a role are equal messages, and buffers holding them are equal buffers, yet the states differ.
     */
    @Test
    void valuesComparedByValueKey() {
        Buffers x = emit(env(2, 0, 3, ASYN, new TidMsg(Tid.of(2, "a"))));
        Buffers y = emit(env(2, 0, 3, ASYN, new TidMsg(Tid.of(2))));
        assertEquals(x, y);
        for (Identity id : Identity.values()) {
            differ(x, y, id);
        }
    }

    /** Under mbox the order of emissions to one destination matters, across senders too. */
    @Test
    void mboxEmissionOrderMatters() {
        Envelope a = env(2, 0, 3, MBOX, new Msg(1));
        Envelope b = env(4, 0, 3, MBOX, new Msg(2));
        for (Identity id : Identity.values()) {
            differ(emit(a, b), emit(b, a), id);
        }
        // Emissions to two destinations commute.
        Envelope c = env(4, 0, 2, MBOX, new Msg(2));
        for (Identity id : Identity.values()) {
            same(emit(a, c), emit(c, a), id);
        }
    }

    /**
     * FINE separates what VALUE merges: an equal value from two senders under asyn and under mbox;
     * one sender's equal value with two send indices under asyn, p2p and mbox.
     */
    @Test
    void fineSeparatesWhatValueMerges() {
        for (CommunicationModel m : List.of(ASYN, MBOX)) {
            Buffers x = emit(env(2, 0, 3, m, new Msg(1)));
            Buffers y = emit(env(4, 0, 3, m, new Msg(1)));
            same(x, y, Identity.VALUE);
            differ(x, y, Identity.FINE);
        }
        for (CommunicationModel m : List.of(ASYN, P2P, MBOX)) {
            Buffers x = emit(env(2, 0, 3, m, new Msg(1)));
            Buffers y = emit(env(2, 7, 3, m, new Msg(1)));
            same(x, y, Identity.VALUE);
            differ(x, y, Identity.FINE);
        }
    }

    /** A different suffix, starting context or pending request of one task is a different state. */
    @Test
    void differentLocals() {
        Buffers b = emit(env(2, 0, 3, ASYN, new Msg(1)));
        StateKey base = StateKey.of(locals(), b, null, Identity.VALUE);
        assertEquals(base, StateKey.of(locals(), b, null, Identity.VALUE));

        Map<Long, LocalKey> suffix = locals();
        suffix.put(3L, new LocalKey(LocalKey.MAIN, List.of("task 3", "more"), null));
        assertNotEquals(base, StateKey.of(suffix, b, null, Identity.VALUE));

        LocalKey ctxA = new LocalKey(LocalKey.MAIN, List.of("a"), null);
        LocalKey ctxB = new LocalKey(LocalKey.MAIN, List.of("b"), null);
        Map<Long, LocalKey> withA = locals();
        withA.put(3L, new LocalKey(ctxA, List.of("task 3"), null));
        Map<Long, LocalKey> withB = locals();
        withB.put(3L, new LocalKey(ctxB, List.of("task 3"), null));
        assertNotEquals(StateKey.of(withA, b, null, Identity.VALUE), StateKey.of(withB, b, null, Identity.VALUE));

        Map<Long, LocalKey> pending = locals();
        pending.put(3L, new LocalKey(LocalKey.MAIN, List.of("task 3"), "waiting"));
        assertNotEquals(base, StateKey.of(pending, b, null, Identity.VALUE));

        // The same task keys under other task ids are another state.
        Map<Long, LocalKey> swapped = locals();
        swapped.put(2L, locals().get(4L));
        swapped.put(4L, locals().get(2L));
        assertNotEquals(base, StateKey.of(swapped, b, null, Identity.VALUE));

        // The iteration order of the given map does not matter.
        Map<Long, LocalKey> reversed = new TreeMap<>(java.util.Comparator.reverseOrder());
        reversed.putAll(locals());
        assertEquals(base, StateKey.of(reversed, b, null, Identity.VALUE));
    }

    /**
     * With clocks: a message's stamp is part of its entry, so equal values from two senders, which
     * VALUE merges without clocks under asyn, differ when stamped; the task clocks are part of the
     * key; equal clocks built separately give equal keys.
     */
    @Test
    void withClocks() {
        TaskClocks k0 = TaskClocks.EMPTY;
        TaskClocks.Emission e2 = k0.emit(2);
        TaskClocks.Emission e4 = k0.emit(4);
        Buffers from2 = Buffers.withClocks().emit(env(2, 0, 3, CD, new Msg(1)), e2.stamp());
        Buffers from4 = Buffers.withClocks().emit(env(4, 0, 3, CD, new Msg(1)), e4.stamp());
        Buffers from2again = Buffers.withClocks().emit(env(2, 0, 3, CD, new Msg(1)), k0.emit(2).stamp());

        StateKey a = StateKey.of(locals(), from2, e2.clocks(), Identity.VALUE);
        StateKey b = StateKey.of(locals(), from4, e2.clocks(), Identity.VALUE);
        StateKey a2 = StateKey.of(locals(), from2again, k0.emit(2).clocks(), Identity.VALUE);
        assertNotEquals(a, b);
        assertEquals(a, a2);
        assertEquals(a.hashCode(), a2.hashCode());
        assertNotEquals(a, StateKey.of(locals(), from2, e4.clocks(), Identity.VALUE));

        // Asyn under clocks: the stamp encodes the sender.
        Buffers asyn2 = Buffers.withClocks().emit(env(2, 0, 3, ASYN, new Msg(1)), e2.stamp());
        Buffers asyn4 = Buffers.withClocks().emit(env(4, 0, 3, ASYN, new Msg(1)), e4.stamp());
        assertNotEquals(
                StateKey.of(locals(), asyn2, TaskClocks.EMPTY, Identity.VALUE),
                StateKey.of(locals(), asyn4, TaskClocks.EMPTY, Identity.VALUE));

        // Same value and sender, different stamps (an earlier delivery joined into 2's clock).
        VectorClock later = k0.deliver(2, e4.stamp()).emit(2).stamp();
        Buffers stampedLater = Buffers.withClocks().emit(env(2, 0, 3, CD, new Msg(1)), later);
        assertNotEquals(a, StateKey.of(locals(), stampedLater, e2.clocks(), Identity.VALUE));

        // The cd bag is order-insensitive.
        Buffers both = from2.emit(env(4, 0, 3, CD, new Msg(2)), e4.stamp());
        Buffers bothRev = Buffers.withClocks().emit(env(4, 0, 3, CD, new Msg(2)), e4.stamp())
                .emit(env(2, 0, 3, CD, new Msg(1)), e2.stamp());
        assertEquals(
                StateKey.of(locals(), both, TaskClocks.EMPTY, Identity.VALUE),
                StateKey.of(locals(), bothRev, TaskClocks.EMPTY, Identity.VALUE));
    }

    /** One message under {@code m} from {@code src} to {@code dst}, stamped when the model is cd. */
    private static Buffers one(long src, long dst, CommunicationModel m) {
        Envelope e = env(src, 0, dst, m, new Msg(1));
        return m == CD
                ? Buffers.withClocks().emit(e, TaskClocks.EMPTY.emit(src).stamp())
                : Buffers.withoutClocks().emit(e, null);
    }

    private static StateKey keyOf(Buffers b, Identity id) {
        return StateKey.of(locals(), b, b.clocksEnabled() ? TaskClocks.EMPTY : null, id);
    }

    /**
     * A pending message whose destination is not among the tasks (task 5; the tasks are 1 to 4) is
     * refused under every model and identity, alone or next to a message that is in place; so is a
     * p2p message whose sender is not among the tasks. The same messages within the tasks are
     * accepted.
     */
    @Test
    void refusesMessageToUnknownTask() {
        for (Identity id : Identity.values()) {
            for (CommunicationModel m : CommunicationModel.values()) {
                Buffers b = one(2, 5, m);
                assertThrows(IllegalArgumentException.class, () -> keyOf(b, id), m + " 2->5 under " + id);
                Buffers ok = one(2, 3, m);
                assertDoesNotThrow(() -> keyOf(ok, id), m + " 2->3 under " + id);
            }
            Buffers mixed = emit(env(2, 0, 3, ASYN, new Msg(1)), env(2, 1, 5, ASYN, new Msg(1)));
            assertThrows(IllegalArgumentException.class, () -> keyOf(mixed, id), "mixed under " + id);
            Buffers p2pFrom5 = one(5, 3, P2P);
            assertThrows(IllegalArgumentException.class, () -> keyOf(p2pFrom5, id), "p2p 5->3 under " + id);
        }
    }

    /**
     * A pending message whose sender is not among the tasks is refused, as the contract of
     * {@link StateKey#of} states (sender or destination), also under the models whose buffer is
     * kept per destination (asyn, cd, mbox).
     */
    @Test
    void refusesMessageFromUnknownTask() {
        List<String> accepted = new java.util.ArrayList<>();
        for (Identity id : Identity.values()) {
            for (CommunicationModel m : CommunicationModel.values()) {
                try {
                    keyOf(one(5, 3, m), id);
                    accepted.add(m + " 5->3 under " + id);
                } catch (IllegalArgumentException expected) {
                    // refused, as stated
                }
            }
        }
        assertEquals(List.of(), accepted, "messages from task 5 that were not refused");
    }

    private record Text(String s) implements MpMessage {}

    /**
     * A pending message to a task that is created and not started (CREATED anchor) is accepted
     * under every model and identity; the key is stable when built twice, and differs from the
     * same configuration without the message, with the task started, or with the task's key
     * replaced by an empty main-anchored one.
     */
    @Test
    void messageToCreatedTask() {
        LocalKey ctx = new LocalKey(LocalKey.MAIN, List.of("task 1", "start"), null);
        for (Identity id : Identity.values()) {
            for (CommunicationModel m : CommunicationModel.values()) {
                Map<Long, LocalKey> created = locals();
                created.put(3L, TaskTrace.ofCreated(id).key());
                Buffers b = one(2, 3, m);
                TaskClocks c = b.clocksEnabled() ? TaskClocks.EMPTY : null;
                String what = m + " 2->3 under " + id;
                StateKey k = assertDoesNotThrow(() -> StateKey.of(created, b, c, id), what);
                assertEquals(k, StateKey.of(created, b, c, id), what);
                assertEquals(k.hashCode(), StateKey.of(created, b, c, id).hashCode(), what);
                assertNotEquals(k, StateKey.of(created, b.clocksEnabled() ? Buffers.withClocks()
                        : Buffers.withoutClocks(), c, id), what);
                Map<Long, LocalKey> started = locals();
                started.put(3L, TaskTrace.ofStarted(id, ctx).key());
                assertNotEquals(k, StateKey.of(started, b, c, id), what);
                Map<Long, LocalKey> asMain = locals();
                asMain.put(3L, TaskTrace.ofMain(id).key());
                assertNotEquals(k, StateKey.of(asMain, b, c, id), what);
                assertEquals(LocalKey.CREATED, k.local(3).anchor(), what);
            }
        }
    }

    /**
     * Keys are compared by their parts, not by hash alone. Task 3's suffix {@code ["Aa"]} against
     * {@code ["BB"]}, and a message {@code Text("Aa")} against {@code Text("BB")}: the hash codes
     * collide, at the level of the local key and of the whole state key, yet the states differ.
     */
    @Test
    void equalHashesDifferentStates() {
        Buffers b = emit(env(2, 0, 3, ASYN, new Msg(1)));
        Map<Long, LocalKey> aa = locals();
        aa.put(3L, new LocalKey(LocalKey.MAIN, List.of("Aa"), null));
        Map<Long, LocalKey> bb = locals();
        bb.put(3L, new LocalKey(LocalKey.MAIN, List.of("BB"), null));
        assertEquals(aa.get(3L).hashCode(), bb.get(3L).hashCode(), "local keys collide");
        for (Identity id : Identity.values()) {
            StateKey ka = StateKey.of(aa, b, null, id);
            StateKey kb = StateKey.of(bb, b, null, id);
            assertEquals(ka.hashCode(), kb.hashCode(), "state keys collide under " + id);
            assertNotEquals(ka, kb, "locals under " + id);

            Buffers ma = emit(env(2, 0, 3, ASYN, new Text("Aa")));
            Buffers mb = emit(env(2, 0, 3, ASYN, new Text("BB")));
            StateKey xa = StateKey.of(locals(), ma, null, id);
            StateKey xb = StateKey.of(locals(), mb, null, id);
            assertEquals(xa.hashCode(), xb.hashCode(), "buffer keys collide under " + id);
            assertNotEquals(xa, xb, "buffers under " + id);
        }
    }
}
