package org.mpi_sws.jmc.mp.witness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.witness.WitnessSupport.Out;
import org.mpi_sws.jmc.strategies.must.split.TypedGraphEncoding;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Per-event visibility ({@code Channel} overloads with {@code Visibility}) and the receive of ⊥, end to end through
 * the launcher: the exported words leave out hidden events and receives of ⊥, the counts go through them; a hidden
 * receive that parks and is woken stays hidden; {@code VISIBLE} on an undeclared role fails, under {@code must} and
 * {@code mp-random}; an annotation that changes on replay is nondeterminism; graph files carry {@code "hidden":true}
 * and replay compares it; the online check sees the hidden form; the split encoding of an annotated label. Expected
 * lines are derived by hand in each fixture's comment.
 */
class HidingTest {

    private static final String P = WitnessSupport.PKG;

    private static String a(int v) {
        return "{\"t\":\"A\",\"f\":[" + v + "]}";
    }

    /** An export (and graph store) of {@code program} under {@code strategy}, in a fresh directory. */
    private static Out export(String dir, String program, String strategy, String iterations, String... extra)
            throws Exception {
        Path d = WitnessSupport.fresh(dir);
        List<String> a = new ArrayList<>(List.of(program, strategy, iterations, "7", "rep", "export.jsonl", "300"));
        a.addAll(List.of(extra));
        return WitnessSupport.launch(d, a.toArray(new String[0]));
    }

    private static TreeSet<String> exported(String dir, String program, String strategy, String iterations,
            String... extra) throws Exception {
        Out o = export(dir, program, strategy, iterations, extra);
        assertEquals(0, o.exit(), o.text());
        return readLines(dir);
    }

    private static TreeSet<String> readLines(String dir) throws Exception {
        Path f = WitnessSupport.ROOT.resolve(dir).resolve("export.jsonl");
        List<String> l = Files.readAllLines(f, StandardCharsets.UTF_8);
        TreeSet<String> out = new TreeSet<>();
        for (String s : l.subList(1, l.size())) {
            out.add(s.replaceFirst(",\"n\":\\d+}$", "}"));
        }
        return out;
    }

    private static String field(Out o, String key) {
        for (String l : o.stdout().split("\n")) {
            if (l.startsWith(key + ": ")) {
                return l.substring(key.length() + 2).trim();
            }
        }
        return null;
    }

    static final String CHAIN_1 = "{\"statuses\":{\"a\":\"done\",\"b\":\"done\",\"c\":\"done\"},\"words\":{\"a\":[{\"s\":"
            + a(0) + "}],\"b\":[{\"s\":" + a(3) + "}],\"c\":[{\"r\":" + a(0) + "},{\"r\":" + a(3) + "}]},"
            + "\"counts\":[0,0,1,0,1,0,1,1]}";
    static final String CHAIN_2 = "{\"statuses\":{\"a\":\"done\",\"b\":\"done\",\"c\":\"done\"},\"words\":{\"a\":[{\"s\":"
            + a(0) + "}],\"b\":[{\"s\":" + a(3) + "}],\"c\":[{\"r\":" + a(3) + "},{\"r\":" + a(0) + "}]},"
            + "\"counts\":[0,0,1,0,1,1,1,1]}";

    @Test
    void chain_countsThroughHiddenEvents_mustAndSplit() throws Exception {
        Out o = export("hiding-chain", P + "HidingChain", "must", "0");
        assertEquals(0, o.exit(), o.text());
        assertEquals(new TreeSet<>(List.of(CHAIN_1, CHAIN_2)), readLines("hiding-chain"));
        // The same graphs as the unannotated twin: visibility has no operational effect.
        Out plain = export("hiding-chain-plain", P + "HidingChain:plain", "must", "0");
        assertEquals(0, plain.exit(), plain.text());
        assertEquals(field(plain, "completed"), field(o, "completed"));
        assertEquals("2", field(o, "completed").split(" ")[0], o.stdout());
        assertNotEquals(readLines("hiding-chain-plain"), readLines("hiding-chain"));
        // Visible words' events (4 here, 6 in the twin) and every message event (6 in both).
        assertEquals("4", field(o, "max_visible_events"), o.stdout());
        assertEquals("6", field(plain, "max_visible_events"), plain.stdout());
        assertEquals("6", field(o, "max_message_events"), o.stdout());
        assertEquals("4.000", field(o, "mean_visible_events"), o.stdout());
        assertEquals("6.000", field(plain, "mean_visible_events"), plain.stdout());
        // Split: the same lines.
        assertEquals(readLines("hiding-chain"),
                exported("hiding-chain-split", P + "HidingChain", "must", "0", "--split", "2", "--k", "1"));
    }

    @Test
    void chain_annotatedAlternativeReceives_oneSummary() throws Exception {
        // c's receives, the ones Must revisits, are hidden: the same two graphs, both with c's word empty.
        Out o = export("hiding-chain-c", P + "HidingChain:hiddenC", "must", "0");
        assertEquals(0, o.exit(), o.text());
        assertEquals("2", field(o, "completed"), o.stdout());
        String line = "{\"statuses\":{\"a\":\"done\",\"b\":\"done\",\"c\":\"done\"},\"words\":{\"a\":[{\"s\":"
                + a(0) + "}],\"b\":[{\"s\":" + a(3) + "}],\"c\":[]},\"counts\":[0,0,1,0]}";
        assertEquals(new TreeSet<>(List.of(line)), readLines("hiding-chain-c"));
        List<String> raw = Files.readAllLines(WitnessSupport.ROOT.resolve("hiding-chain-c").resolve("export.jsonl"),
                StandardCharsets.UTF_8);
        assertTrue(raw.get(1).endsWith(",\"n\":2}"), raw.get(1));
    }

    @Test
    void spawn_countsThroughHiddenEventAndSpawnEdge() throws Exception {
        String line = "{\"statuses\":{\"a\":\"done\",\"b\":\"done\",\"c\":\"done\"},\"words\":{\"a\":[{\"s\":"
                + a(0) + "}],\"b\":[{\"r\":" + a(7) + "}],\"c\":[{\"r\":" + a(0) + "}]},\"counts\":[0,0,1,0,1,0]}";
        assertEquals(new TreeSet<>(List.of(line)), exported("hiding-spawn", P + "HidingSpawn", "must", "0"));
    }

    @Test
    void chain_mpRandom_subsetOfMust() throws Exception {
        TreeSet<String> r = exported("hiding-chain-random", P + "HidingChain", "mp-random", "40");
        assertTrue(!r.isEmpty());
        assertTrue(new TreeSet<>(List.of(CHAIN_1, CHAIN_2)).containsAll(r), r.toString());
    }

    @Test
    void mixed_deliveryAcrossVisibilities() throws Exception {
        String line = "{\"statuses\":{\"a\":\"done\",\"b\":\"done\"},\"words\":{\"a\":[{\"s\":" + a(2) + "}],"
                + "\"b\":[{\"r\":" + a(1) + "}]},\"counts\":[0,0]}";
        assertEquals(new TreeSet<>(List.of(line)), exported("hiding-mixed", P + "HidingMixed", "must", "0"));
        assertEquals(new TreeSet<>(List.of(line)), exported("hiding-mixed-random", P + "HidingMixed", "mp-random",
                "20"));
    }

    @Test
    void bottom_notInTheWord_hiddenOrNot() throws Exception {
        String line = "{\"statuses\":{\"a\":\"done\",\"b\":\"done\"},\"words\":{\"a\":[{\"r\":" + a(5) + "}],"
                + "\"b\":[{\"s\":" + a(5) + "}]},\"counts\":[1,0]}";
        Out o = export("hiding-bottom", P + "HidingBottom", "must", "0", "--graphs", "s.jsonl");
        assertEquals(0, o.exit(), o.text());
        assertEquals(new TreeSet<>(List.of(line)), readLines("hiding-bottom"));
        assertEquals("2", field(o, "max_visible_events"), o.stdout());
        assertEquals("4", field(o, "max_message_events"), o.stdout());
        // Both receives of ⊥ stay in the graph; the hidden one is marked.
        String g = graphs("hiding-bottom").get(0);
        assertTrue(g.contains("{\"e\":\"RECV\",\"mode\":\"try\",\"rf\":null},{\"e\":\"RECV\",\"mode\":\"try\","
                + "\"rf\":null,\"hidden\":true}"), g);
    }

    @Test
    void visibleOnUndeclaredRole_fails() throws Exception {
        for (String strategy : List.of("must", "mp-random")) {
            Out o = export("hiding-undeclared-" + strategy, P + "HidingUndeclared", strategy, "5");
            assertNotEquals(0, o.exit(), o.text());
            assertTrue(o.text().contains("marks an event visible but is not a declared visible role"), o.text());
        }
        // A counting run has no roles: nothing to check against, it runs.
        Path cnt = WitnessSupport.fresh("hiding-undeclared-count");
        Out counting = WitnessSupport.launch(cnt, P + "HidingUndeclared", "must", "0", "7");
        assertEquals(0, counting.exit(), counting.text());
        String line = "{\"statuses\":{\"a\":\"done\"},\"words\":{\"a\":[{\"r\":" + a(1) + "}]},\"counts\":[]}";
        assertEquals(new TreeSet<>(List.of(line)),
                exported("hiding-undeclared-inv", P + "HidingUndeclared:invisible", "must", "0"));
        assertEquals(new TreeSet<>(List.of(line)),
                exported("hiding-undeclared-vis", P + "HidingUndeclared:visibleOnVisible", "must", "0"));
    }

    @Test
    void annotationChangedOnReplay_isNondeterminism() throws Exception {
        for (String arg : List.of("", ":invisible", ":send", ":sendinvisible")) {
            Out o = export("hiding-drift" + arg.replace(':', '-'), P + "HidingDrift" + arg, "must", "0");
            assertNotEquals(0, o.exit(), o.text());
            assertTrue(o.text().contains(arg.startsWith(":send") ? "a send annotated " : "a receive annotated "),
                    o.text());
        }
    }

    /** The graph lines of the store {@code s.jsonl} in {@code dir}. */
    private static List<String> graphs(String dir) throws Exception {
        List<String> l = Files.readAllLines(WitnessSupport.ROOT.resolve(dir).resolve("s.jsonl"), StandardCharsets.UTF_8);
        return l.subList(1, l.size());
    }

    private static Out replay(String dir, String graph) throws Exception {
        Path d = WitnessSupport.ROOT.resolve(dir);
        Path g = d.resolve("g-" + Math.abs(graph.hashCode()) + ".json");
        Files.writeString(g, graph + "\n", StandardCharsets.UTF_8);
        return WitnessSupport.launch(d, "--replay", g.getFileName().toString(), "--allow-source-change",
                "--allow-tool-change");
    }

    private static String replayLine(Out o) {
        for (String l : o.stdout().split("\n")) {
            if (l.startsWith("replay: ")) {
                return l;
            }
        }
        return "";
    }

    @Test
    void graphFiles_carryHidden_andReplayComparesIt() throws Exception {
        Out o = export("hiding-graphs", P + "HidingChain", "must", "0", "--graphs", "s.jsonl");
        assertEquals(0, o.exit(), o.text());
        List<String> gs = graphs("hiding-graphs");
        assertEquals(2, gs.size());
        for (String g : gs) {
            assertEquals(2, g.split("\"hidden\":true", -1).length - 1, g);
            Out r = replay("hiding-graphs", g);
            assertEquals(0, r.exit(), g + "\n" + r.text());
            assertTrue(replayLine(r).startsWith("replay: reproduced ("), r.stdout());
        }
        // The unannotated twin writes no hidden member.
        Out p = export("hiding-graphs-plain", P + "HidingChain:plain", "must", "0", "--graphs", "s.jsonl");
        assertEquals(0, p.exit(), p.text());
        for (String g : graphs("hiding-graphs-plain")) {
            assertTrue(!g.contains("hidden"), g);
        }
        // A hidden event shown visible, and a visible one shown hidden: deviations of kind visibility.
        String g = gs.get(0);
        Out un = replay("hiding-graphs", g.replaceFirst(",\"hidden\":true", ""));
        assertEquals(1, un.exit(), un.text());
        assertTrue(replayLine(un).contains(": visibility: expected visible, got hidden"), un.stdout());
        JsonObject flipped = JsonParser.parseString(g).getAsJsonObject();
        JsonObject firstVisibleSend = null;
        for (JsonElement t : flipped.getAsJsonArray("threads")) {
            for (JsonElement e : t.getAsJsonObject().getAsJsonArray("events")) {
                JsonObject eo = e.getAsJsonObject();
                if (firstVisibleSend == null && eo.get("e").getAsString().equals("SEND") && !eo.has("hidden")) {
                    firstVisibleSend = eo;
                }
            }
        }
        firstVisibleSend.addProperty("hidden", true);
        Out added = replay("hiding-graphs", flipped.toString());
        assertEquals(1, added.exit(), added.text());
        assertTrue(replayLine(added).contains(": visibility: expected hidden, got visible"), added.stdout());
        // The same on receives: b's hidden receive shown visible, c's first (visible) receive shown hidden.
        Out recvUn = replay("hiding-graphs", g.replaceFirst("(\\{\"e\":\"RECV\",\"mode\":\"block\",\"rf\":\\[[0-9]+,[0-9]+\\]),"
                + "\"hidden\":true}", "$1}"));
        assertEquals(1, recvUn.exit(), recvUn.text());
        assertTrue(replayLine(recvUn).contains(": visibility: expected visible, got hidden"), recvUn.stdout());
        Out recvAdded = replay("hiding-graphs", g.replaceFirst("(\\{\"e\":\"RECV\",\"mode\":\"block\",\"rf\":\\[[0-9]+,[0-9]+\\])}",
                "$1,\"hidden\":true}"));
        assertEquals(1, recvAdded.exit(), recvAdded.text());
        assertTrue(replayLine(recvAdded).contains(": visibility: expected hidden, got visible"), recvAdded.stdout());
        // hidden must be true: false is refused as malformed (exit 2).
        Out bad = replay("hiding-graphs", g.replaceFirst(",\"hidden\":true", ",\"hidden\":false"));
        assertEquals(2, bad.exit(), bad.text());
    }

    @Test
    void onlineCheck_seesTheHiddenForm() throws Exception {
        exported("hiding-online-spec", P + "HidingChain", "must", "0");
        Path spec = WitnessSupport.ROOT.resolve("hiding-online-spec").resolve("export.jsonl");
        Path d = WitnessSupport.fresh("hiding-online");
        Out ok = WitnessSupport.launch(d, "--spec", spec.toString(), P + "HidingChain", "must", "0", "7", "rep", "-",
                "300");
        assertEquals(0, ok.exit(), ok.text());
        assertTrue(ok.stdout().contains("uncovered:  0 graphs"), ok.stdout());
        // Against the spec without CHAIN_2's line: one graph uncovered.
        List<String> l = Files.readAllLines(spec, StandardCharsets.UTF_8);
        List<String> kept = new ArrayList<>();
        for (String s : l) {
            if (!s.replaceFirst(",\"n\":\\d+}$", "}").equals(CHAIN_2)) {
                kept.add(s);
            }
        }
        assertEquals(l.size() - 1, kept.size());
        Path less = d.resolve("less.jsonl");
        Files.write(less, kept, StandardCharsets.UTF_8);
        Out miss = WitnessSupport.launch(d, "--spec", less.toString(), P + "HidingChain", "must", "0", "7", "rep2",
                "-", "300");
        assertTrue(miss.stdout().contains("uncovered:  1 graphs"), miss.stdout());
    }

    @Test
    void splitEncoding_annotatedLabelOnly() {
        Tid dst = Tid.of(2);
        java.util.function.LongFunction<String> names = id -> "m/" + id;
        MpLabel.Send plain = new MpLabel.Send(CommunicationModel.P2P, dst, new HidingChain.A(1));
        assertEquals(TypedGraphEncoding.label(plain, names),
                TypedGraphEncoding.label(new MpLabel.Send(CommunicationModel.P2P, dst, new HidingChain.A(1),
                        Annotation.DEFAULT), names));
        String hidden = TypedGraphEncoding.label(new MpLabel.Send(CommunicationModel.P2P, dst, new HidingChain.A(1),
                Annotation.INVISIBLE), names);
        String visible = TypedGraphEncoding.label(new MpLabel.Send(CommunicationModel.P2P, dst, new HidingChain.A(1),
                Annotation.VISIBLE), names);
        assertNotEquals(TypedGraphEncoding.label(plain, names), hidden);
        assertNotEquals(hidden, visible);
        assertTrue(hidden.endsWith("9:INVISIBLE"), hidden);
        assertEquals(TypedGraphEncoding.label(new MpLabel.Recv(CommunicationModel.P2P, true), names),
                "4:recv1:23:P2P4:true");
        assertTrue(TypedGraphEncoding.label(new MpLabel.Recv(CommunicationModel.P2P, true, Annotation.INVISIBLE), names)
                .endsWith("9:INVISIBLE"));
    }
}
