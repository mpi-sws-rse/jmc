package org.mpi_sws.jmc.strategies.must.split;

import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.LongFunction;

/**
 * The replay-state fingerprint of a split run: the hex SHA-256 of a versioned text describing what
 * a JVM that replays the root must reproduce exactly before it may explore items — the program and
 * configuration, the root's outcomes in order, the exploration stack at the boundary, and the
 * process-name table. Guards are not part of it (they cannot be compared; the program's
 * determinism contract covers them).
 *
 * <p>The text, in {@link TypedGraphEncoding}'s grammar, is {@code fp(version, program, K, R,
 * transcript(o…), stack(entry…), names(n…), nextId)}:
 *
 * <ul>
 *   <li>{@code o = outcome(complete|blocked, outcome digest)}, one per root iteration in order, except those that
 *       ended at a collision, which have no outcome: {@code R} is the outcomes and the collisions;</li>
 *   <li>the stack top first; an entry is {@code Forward(g, task, label, send, hb(…))}, {@code
 *       Nondet(g, task, optionCount, chosen, hb(…))}, {@code ForwardRead(g, task, label, write, hb(…))},
 *       {@code ForwardWrite(g, task, label, position, hb(…))} or {@code Backward(g)}, with {@code send} the
 *       event read or {@code bot()} for {@code ⊥}, and {@code write} the write read or {@code init()};</li>
 *   <li>a graph is {@code g(node…, nextStamp)}, nodes in stamp order, each {@code node(key, label,
 *       stamp, rf or none(), bottom, hb(…), prefix(…))} with sorted event sets; a graph with shared memory has a
 *       last field {@code co(loc(location, write…)…)}, its coherence lists by location;</li>
 *   <li>{@code n = name(creation-path name, stable id)}, sorted by name.</li>
 * </ul>
 */
public final class StackFingerprint {

    /** The version of the text's layout; changes whenever the layout does. */
    public static final String VERSION = "j8-fp-3";

    /** The version of a re-split node's fingerprint text; the root keeps {@link #VERSION}. */
    public static final String NODE_VERSION = "j8r-fp-1";

    private StackFingerprint() {}

    /**
     * Computes the fingerprint.
     *
     * @param program the program and configuration identity (class, arguments, model)
     * @param k the split threshold
     * @param view the strategy's state at the boundary
     * @param transcript the root's outcomes in order
     * @return the hex SHA-256 of the fingerprint text
     * @throws IllegalArgumentException if a label or value is refused by the typed encoding
     */
    public static String of(String program, int k, MustStrategy.SplitView view, List<ItemResult.Outcome> transcript) {
        return TypedGraphEncoding.sha256(text(program, k, view, transcript));
    }

    /**
     * The fingerprint text (before hashing), for diagnostics and tests.
     *
     * @param program the program and configuration identity
     * @param k the split threshold
     * @param view the strategy's state at the boundary
     * @param transcript the root's outcomes in order
     * @return the text
     */
    public static String text(String program, int k, MustStrategy.SplitView view,
                              List<ItemResult.Outcome> transcript) {
        Map<Long, String> byId = new java.util.TreeMap<>();
        for (Map.Entry<String, Long> e : view.names().entrySet()) {
            byId.put(e.getValue(), e.getKey());
        }
        LongFunction<String> names = byId::get;
        List<String> outcomes = new ArrayList<>();
        for (ItemResult.Outcome o : transcript) {
            outcomes.add(TypedGraphEncoding.composite("outcome", o.blocked() ? "blocked" : "complete", o.digest()));
        }
        List<String> entries = new ArrayList<>();
        for (MustStrategy.EntryView e : view.stackTopFirst()) {
            entries.add(entry(e, names));
        }
        List<String> table = new ArrayList<>();
        for (Map.Entry<String, Long> e : view.names().entrySet()) {
            table.add(TypedGraphEncoding.composite("name", e.getKey(), Long.toString(e.getValue())));
        }
        return TypedGraphEncoding.composite("fp", VERSION, program, Integer.toString(k),
                Integer.toString(view.finishedIterations()), TypedGraphEncoding.composite("transcript", outcomes),
                TypedGraphEncoding.composite("stack", entries), TypedGraphEncoding.composite("names", table),
                Long.toString(view.nextId()));
    }

    /**
     * A re-split node p's fingerprint: the SHA-256 of a text holding the version, the parent's fingerprint (the
     * root fingerprint for a depth-1 item), the address, R (the iterations p ran before it split), N (its children,
     * the stack's size), the SHA-256 of p's prefix transcript (one {@code complete|blocked digest} line per iteration
     * that did not end at a collision, in order), and p's stack (top first), the name table and its next id, encoded as in {@link #text}.
     *
     * @param parent the parent's fingerprint
     * @param address the node's address, dot-joined
     * @param r the iterations p ran before it split
     * @param transcriptSha256 the hex SHA-256 of p's prefix transcript
     * @param view the strategy's state at the re-split
     * @return the hex SHA-256
     */
    public static String ofNode(String parent, String address, int r, String transcriptSha256,
                                MustStrategy.SplitView view) {
        return TypedGraphEncoding.sha256(nodeText(parent, address, r, transcriptSha256, view));
    }

    /**
     * The text of {@link #ofNode} before hashing.
     *
     * @param parent the parent's fingerprint
     * @param address the node's address, dot-joined
     * @param r the iterations p ran before it split
     * @param transcriptSha256 the hex SHA-256 of p's prefix transcript
     * @param view the strategy's state at the re-split
     * @return the text
     */
    public static String nodeText(String parent, String address, int r, String transcriptSha256,
                                  MustStrategy.SplitView view) {
        Map<Long, String> byId = new java.util.TreeMap<>();
        for (Map.Entry<String, Long> e : view.names().entrySet()) {
            byId.put(e.getValue(), e.getKey());
        }
        LongFunction<String> names = byId::get;
        List<String> entries = new ArrayList<>();
        for (MustStrategy.EntryView e : view.stackTopFirst()) {
            entries.add(entry(e, names));
        }
        List<String> table = new ArrayList<>();
        for (Map.Entry<String, Long> e : view.names().entrySet()) {
            table.add(TypedGraphEncoding.composite("name", e.getKey(), Long.toString(e.getValue())));
        }
        return TypedGraphEncoding.composite("node", NODE_VERSION, parent, address, Integer.toString(r),
                Integer.toString(view.stackTopFirst().size()), transcriptSha256,
                TypedGraphEncoding.composite("stack", entries), TypedGraphEncoding.composite("names", table),
                Long.toString(view.nextId()));
    }

    /**
     * The beginning of {@link #nodeText}: its tag, field count and fields up to and including the transcript's
     * hash, so that a reader holding only the published text can check which transcript it binds.
     *
     * @param parent the parent's fingerprint
     * @param address the node's address, dot-joined
     * @param r the iterations p ran before it split
     * @param n its children
     * @param transcriptSha256 the hex SHA-256 of p's prefix transcript
     * @return the text's first fields, framed as in {@link #nodeText}
     */
    static String nodeTextHead(String parent, String address, int r, int n, String transcriptSha256) {
        StringBuilder b = new StringBuilder(TypedGraphEncoding.frame("node")).append(TypedGraphEncoding.frame("9"));
        for (String f : List.of(NODE_VERSION, parent, address, Integer.toString(r), Integer.toString(n),
                transcriptSha256)) {
            b.append(TypedGraphEncoding.frame(f));
        }
        return b.toString();
    }

    private static String entry(MustStrategy.EntryView e, LongFunction<String> names) {
        String g = graph(e.g(), names);
        switch (e.variant()) {
            case "Forward":
                return TypedGraphEncoding.composite("Forward", g, Long.toString(e.task()),
                        TypedGraphEncoding.label(e.label(), names),
                        e.send() == null ? TypedGraphEncoding.composite("bot")
                                : TypedGraphEncoding.key(e.send(), names),
                        keys("hb", e.hbIn(), names));
            case "Nondet":
                return TypedGraphEncoding.composite("Nondet", g, Long.toString(e.task()),
                        Integer.toString(e.optionCount()), Integer.toString(e.chosen()), keys("hb", e.hbIn(), names));
            case "ForwardRead":
                return TypedGraphEncoding.composite("ForwardRead", g, Long.toString(e.task()),
                        TypedGraphEncoding.label(e.label(), names),
                        e.send() == null ? TypedGraphEncoding.composite("init")
                                : TypedGraphEncoding.key(e.send(), names),
                        keys("hb", e.hbIn(), names));
            case "ForwardWrite":
                return TypedGraphEncoding.composite("ForwardWrite", g, Long.toString(e.task()),
                        TypedGraphEncoding.label(e.label(), names), Integer.toString(e.chosen()),
                        keys("hb", e.hbIn(), names));
            case "Backward":
                return TypedGraphEncoding.composite("Backward", g);
            default:
                throw new IllegalStateException("unknown stack entry variant " + e.variant());
        }
    }

    private static String graph(MustStrategy.GraphView g, LongFunction<String> names) {
        List<String> fields = new ArrayList<>();
        for (MustStrategy.NodeView n : g.nodesByStamp()) {
            fields.add(TypedGraphEncoding.composite("node", TypedGraphEncoding.key(n.key(), names),
                    TypedGraphEncoding.label(n.label(), names), Integer.toString(n.stamp()),
                    n.rf() == null ? TypedGraphEncoding.composite("none") : TypedGraphEncoding.key(n.rf(), names),
                    Boolean.toString(n.bottom()), keys("hb", n.hbIn(), names), keys("prefix", n.prefix(), names)));
        }
        fields.add(Integer.toString(g.nextStamp()));
        if (!g.co().isEmpty()) {
            // Only a graph with shared memory has this field; other graphs encode as before.
            List<String> co = new ArrayList<>();
            for (Map.Entry<String, List<EventKey>> c : g.co().entrySet()) {
                List<String> ws = new ArrayList<>();
                ws.add(c.getKey());
                for (EventKey w : c.getValue()) {
                    ws.add(TypedGraphEncoding.key(w, names));
                }
                co.add(TypedGraphEncoding.composite("loc", ws));
            }
            fields.add(TypedGraphEncoding.composite("co", co));
        }
        return TypedGraphEncoding.composite("g", fields);
    }

    private static String keys(String tag, Iterable<EventKey> keys, LongFunction<String> names) {
        List<String> fields = new ArrayList<>();
        for (EventKey k : keys) {
            fields.add(TypedGraphEncoding.key(k, names));
        }
        return TypedGraphEncoding.composite(tag, fields);
    }
}
