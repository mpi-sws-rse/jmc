package org.mpi_sws.jmc.strategies.must.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Shared memory in the split fingerprint and the outcome encoding: a stack entry or a graph that differs only in a
 * memory choice (the write a read takes, the initial value instead, a write's coherence position, the coherence order
 * of a graph) has a different fingerprint text, and a graph without memory has the text it had before memory events
 * existed (no {@code co} field). The outcome encoding of a graph with memory differs by its reads-from, initial-value
 * reads and coherence order, and a graph without memory encodes as before (four components).
 */
class MemoryFingerprintTest {

    private static final SortedMap<String, Long> NAMES = new TreeMap<>(java.util.Map.of("m", 1L, "m/0", 2L,
            "m/1", 3L));

    private static final EventKey W0 = new EventKey(2, 0);
    private static final EventKey W1 = new EventKey(3, 0);

    private static MustStrategy.NodeView node(EventKey k, MpLabel l, int stamp) {
        return new MustStrategy.NodeView(k, l, stamp, null, false, new TreeSet<>(), new TreeSet<>());
    }

    private static MustStrategy.GraphView graph(List<EventKey> co) {
        SortedMap<String, List<EventKey>> c = new TreeMap<>();
        if (!co.isEmpty()) {
            c.put("x", co);
        }
        return new MustStrategy.GraphView(List.of(node(W0, new MpLabel.Write("x", "I:1"), 0),
                node(W1, new MpLabel.Write("x", "I:2"), 1)), 2, c);
    }

    private static String text(MustStrategy.EntryView e) {
        return StackFingerprint.text("p", 1, new MustStrategy.SplitView(0, List.of(e), NAMES, 4), List.of());
    }

    private static MustStrategy.EntryView read(EventKey write) {
        return new MustStrategy.EntryView("ForwardRead", graph(List.of(W0, W1)), 2, new MpLabel.Read("x"), write, -1,
                -1, new TreeSet<>());
    }

    private static MustStrategy.EntryView write(int position) {
        return new MustStrategy.EntryView("ForwardWrite", graph(List.of(W0)), 3, new MpLabel.Write("x", "I:2"), null,
                -1, position, new TreeSet<>());
    }

    @Test
    void readSourceChangesTheFingerprint() {
        assertNotEquals(text(read(W0)), text(read(W1)));
        assertNotEquals(text(read(W0)), text(read(null)));
        assertTrue(text(read(null)).contains("4:init"), text(read(null)));
    }

    @Test
    void writePositionChangesTheFingerprint() {
        assertNotEquals(text(write(0)), text(write(1)));
    }

    @Test
    void coherenceOrderChangesTheFingerprint() {
        MustStrategy.EntryView a = new MustStrategy.EntryView("Backward", graph(List.of(W0, W1)), -1, null, null, -1,
                -1, new TreeSet<>());
        MustStrategy.EntryView b = new MustStrategy.EntryView("Backward", graph(List.of(W1, W0)), -1, null, null, -1,
                -1, new TreeSet<>());
        assertNotEquals(text(a), text(b));
    }

    @Test
    void graphWithoutMemory_encodesAsBefore() {
        MustStrategy.GraphView plain = new MustStrategy.GraphView(List.of(), 0);
        MustStrategy.GraphView empty = new MustStrategy.GraphView(List.of(), 0, Collections.emptySortedMap());
        MustStrategy.EntryView a = new MustStrategy.EntryView("Backward", plain, -1, null, null, -1, -1,
                new TreeSet<>());
        MustStrategy.EntryView b = new MustStrategy.EntryView("Backward", empty, -1, null, null, -1, -1,
                new TreeSet<>());
        assertEquals(text(a), text(b));
        // g(nextStamp) only: tag, field count 1, the stamp.
        assertTrue(text(a).contains("1:g1:11:0"), text(a));
    }

    @Test
    void exclusiveAccessesEncodeApart_plainOnesAsBefore() {
        java.util.function.LongFunction<String> names = id -> "t" + id;
        String read = TypedGraphEncoding.label(new MpLabel.Read("x"), names);
        String write = TypedGraphEncoding.label(new MpLabel.Write("x", "I:1"), names);
        assertEquals("4:read1:11:x", read);
        assertEquals("5:write1:21:x3:I:1", write);
        assertEquals("4:read1:21:x9:exclusive", TypedGraphEncoding.label(new MpLabel.Read("x", true), names));
        assertEquals("5:write1:31:x3:I:19:exclusive",
                TypedGraphEncoding.label(new MpLabel.Write("x", "I:1", true), names));
    }

    private static ExecutionGraph twoWritesOneRead(boolean readsInit, boolean swapped) {
        ExecutionGraph.Builder b = new ExecutionGraph.Builder();
        b.add(GraphEvent.of(W0, new MpLabel.Write("x", "I:1")));
        b.add(GraphEvent.of(W1, new MpLabel.Write("x", "I:2")));
        EventKey r = new EventKey(2, 1);
        b.add(GraphEvent.of(r, new MpLabel.Read("x")));
        if (readsInit) {
            b.readsInit(r);
        } else {
            b.readsFromWrite(r, W1);
        }
        b.co("x", swapped ? List.of(W1, W0) : List.of(W0, W1));
        return b.build();
    }

    @Test
    void outcomeEncoding_coversMemory() {
        java.util.function.LongFunction<String> names = id -> id == 1 ? "m" : "m/" + (id - 2);
        String a = TypedGraphEncoding.outcome(twoWritesOneRead(false, false).canon(), names);
        String b = TypedGraphEncoding.outcome(twoWritesOneRead(true, false).canon(), names);
        String c = TypedGraphEncoding.outcome(twoWritesOneRead(false, true).canon(), names);
        assertNotEquals(a, b);
        assertNotEquals(a, c);
        assertTrue(a.contains("3:mrf") && a.contains("4:init") && a.contains("2:co"), a);
        ExecutionGraph plain = new ExecutionGraph.Builder().add(GraphEvent.of(W0, new MpLabel.Block())).build();
        String p = TypedGraphEncoding.outcome(plain.canon(), names);
        // Without memory: graph(threads, rf, bot, hb), four fields.
        assertTrue(p.startsWith("5:graph1:4"), p);
    }
}
