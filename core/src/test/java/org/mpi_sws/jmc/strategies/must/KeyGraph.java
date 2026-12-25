package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * A {@link Graph} built by hand for the key tests, and the only place of these tests that calls the implementation.
 * Every event is given with what its process declared in the segment after it: a state (also {@code null}), {@link
 * #NONE} or {@link #UNKNOWN}. It computes no expected value.
 */
final class KeyGraph {

    /** The segment is complete and declared nothing. */
    static final Object NONE = new Object();
    /** The segment is not complete. */
    static final Object UNKNOWN = new Object();

    /** A message. */
    record Msg(String name, Object value) implements MpMessage {}

    /** The answers of the cutoff test, and its two refusals: an unknown key, equal keys with different actions. */
    enum Verdict { CUTOFF, NOT, UNKNOWN, INCONSISTENT }

    private final Graph g;
    private final CommunicationModel model;

    KeyGraph(CommunicationModel model) {
        this(new Graph(), model);
    }

    private KeyGraph(Graph g, CommunicationModel model) {
        this.g = g;
        this.model = model;
    }

    Graph graph() {
        return g;
    }

    KeyGraph initial(long task, Object state) {
        g.addProcess(task);
        if (state != UNKNOWN) {
            assertTrue(g.setInitial(task, declaration(state)), "initial set twice");
        }
        return this;
    }

    void after(EventKey e, Object state) {
        if (state != UNKNOWN) {
            assertTrue(g.setAfter(e, declaration(state)), "after set twice");
        }
    }

    private static Declaration declaration(Object state) {
        return state == NONE ? Declaration.NONE : Declaration.of(ValueKey.of(state));
    }

    private EventKey append(long task, MpLabel label, Predicate<MpMessage> guard) {
        return g.append(task, label, guard).key;
    }

    EventKey send(long task, long dst, Msg value, Object after) {
        EventKey e = append(task, new MpLabel.Send(model, Tid.of(dst), value), null);
        after(e, after);
        return e;
    }

    EventKey recv(long task, EventKey send, Object after) {
        return recvGuarded(task, send, m -> true, after);
    }

    EventKey recvGuarded(long task, EventKey send, Predicate<MpMessage> guard, Object after) {
        EventKey e = append(task, new MpLabel.Recv(model, true), guard);
        g.setRf(e, send);
        after(e, after);
        return e;
    }

    EventKey recvNonBlocking(long task, EventKey send, Object after) {
        EventKey e = append(task, new MpLabel.Recv(model, false), m -> true);
        g.setRf(e, send);
        after(e, after);
        return e;
    }

    /** A non-blocking receive that reads nothing. */
    EventKey bottom(long task, Object after) {
        EventKey e = append(task, new MpLabel.Recv(model, false), m -> true);
        g.setBottom(e);
        after(e, after);
        return e;
    }

    EventKey choose(long task, int options, int chosen, Object after) {
        EventKey e = append(task, new MpLabel.Nondet(options, chosen), null);
        after(e, after);
        return e;
    }

    void setRf(EventKey recv, EventKey send) {
        g.setRf(recv, send);
    }

    void setBottom(EventKey recv) {
        g.setBottom(recv);
    }

    KeyGraph copy() {
        return new KeyGraph(g.copy(), model);
    }

    KeyGraph restrict(EventKey... keep) {
        return new KeyGraph(g.restrictTo(Set.of(keep)), model);
    }

    /** The key of [e]. */
    PrefixKey key(EventKey e, KeyMode mode) {
        return known(PrefixKey.of(g, g.node(e), mode));
    }

    boolean keyIsUnknown(EventKey e, KeyMode mode) {
        return PrefixKey.of(g, g.node(e), mode).isUnknown();
    }

    /** The key of the empty set of events. */
    PrefixKey emptyKey(KeyMode mode) {
        return known(PrefixKey.initial(g, mode));
    }

    /** The key of all events, computed as a cut and not through a cached key. */
    PrefixKey fullKey(KeyMode mode) {
        int[] cut = new int[0];
        for (List<Graph.Node> nodes : g.tasks().values()) {
            Graph.Node last = nodes.get(nodes.size() - 1);
            int slot = last.slots.find(last.key.tid());
            if (slot >= cut.length) {
                int old = cut.length;
                cut = Arrays.copyOf(cut, slot + 1);
                Arrays.fill(cut, old, cut.length, -1);
            }
            cut[slot] = (int) last.key.idx();
        }
        return known(PrefixKey.of(g, cut, mode));
    }

    private static PrefixKey known(PrefixKey k) {
        assertFalse(k.isUnknown(), "the metadata this key needs is known");
        return k;
    }

    /** Each refusal has its own exception type; any other exception fails the test. */
    Verdict verdict(EventKey e, KeyMode mode) {
        try {
            return PrefixKey.isCutoff(g, g.node(e), mode) ? Verdict.CUTOFF : Verdict.NOT;
        } catch (PrefixKey.UnknownKeyException unknown) {
            return Verdict.UNKNOWN;
        } catch (PrefixKey.InconsistentDeclarationException inconsistent) {
            return Verdict.INCONSISTENT;
        }
    }
}
