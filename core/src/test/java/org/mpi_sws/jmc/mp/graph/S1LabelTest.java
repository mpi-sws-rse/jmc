package org.mpi_sws.jmc.mp.graph;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.GraphTestSupport.T2;
import static org.mpi_sws.jmc.mp.GraphTestSupport.T3;
import static org.mpi_sws.jmc.mp.GraphTestSupport.block;
import static org.mpi_sws.jmc.mp.GraphTestSupport.key;
import static org.mpi_sws.jmc.mp.GraphTestSupport.recv;
import static org.mpi_sws.jmc.mp.GraphTestSupport.send;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.consistency.MpConsistency;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.GraphJson;
import org.mpi_sws.jmc.mp.summary.MpValueEncoder;
import org.mpi_sws.jmc.mp.summary.Summary;
import org.mpi_sws.jmc.mp.summary.SummaryExporter;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.mp.summary.WitnessWriter;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.strategies.must.split.TypedGraphEncoding;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The label of a symbolic condition, and what each user of labels does with it (DESIGN-P1, section 7). */
class S1LabelTest {

    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final Map<Long, String> ROLES = Map.of(2L, "s", 3L, "r");

    /** A message. */
    @Tag("Num")
    record Num(int n) implements MpMessage {}

    private static SymBool positive(String name) {
        return SymInt.variable(name).gt(0);
    }

    private static GraphEvent constraint(Tid t, long idx, SymBool f, boolean taken) {
        return GraphEvent.of(key(t, idx), new MpLabel.Constraint(f, taken));
    }

    private static MpValueEncoder encoder() {
        return new MpValueEncoder(t -> ROLES.get(t.raw()));
    }

    /** B1. */
    @Test
    void label_isStructural() {
        MpLabel.Constraint a = new MpLabel.Constraint(positive("x"), true);
        assertEquals(a, new MpLabel.Constraint(positive(new String("x")), true));
        assertEquals(a.hashCode(), new MpLabel.Constraint(positive("x"), true).hashCode());
        assertNotEquals(a, new MpLabel.Constraint(positive("x"), false));
        assertNotEquals(a, new MpLabel.Constraint(positive("y"), true));
        assertNotEquals(a, new MpLabel.Constraint(positive("x").not(), false), "the same meaning, another formula");
        assertNotEquals((MpLabel) a, new MpLabel.Nondet(2, 0));
        assertFalse(a.hidden());
        assertTrue(a.taken());
        assertEquals(positive("x"), a.formula());
        assertThrows(NullPointerException.class, () -> new MpLabel.Constraint(null, true));
    }

    /** The sender sends 1 and 2, the receiver reads one of them; both may end with a condition. */
    private static ExecutionGraph graph(boolean secondFirst, GraphEvent... more) {
        ExecutionGraph.Builder b = new ExecutionGraph.Builder().add(send(T2, 0, P2P, T3, new Num(1)))
                .add(send(T2, 1, P2P, T3, new Num(2))).add(recv(T3, 0, P2P));
        for (GraphEvent e : more) {
            b.add(e);
        }
        return b.readsFrom(key(T3, 0), key(T2, secondFirst ? 1 : 0)).build();
    }

    /** B2. */
    @Test
    void graphs_areComparedByFormulaAndOutcome() {
        GraphCanon a = graph(false, constraint(T3, 1, positive("x"), true)).canon();
        assertEquals(a, graph(false, constraint(T3, 1, positive("x"), true)).canon());
        assertEquals(a.hashCode(), graph(false, constraint(T3, 1, positive("x"), true)).canon().hashCode());
        assertNotEquals(a, graph(false, constraint(T3, 1, positive("x"), false)).canon());
        assertNotEquals(a, graph(false, constraint(T3, 1, positive("y"), true)).canon());
        assertNotEquals(a, graph(false, constraint(T2, 2, positive("x"), true)).canon());
        assertNotEquals(a, graph(false).canon());
        GraphEvent e = constraint(T3, 1, positive("x"), true);
        assertFalse(e.isRecv() || e.isSend() || e.isRead() || e.isWrite());
        assertTrue(graph(false, e).porfBefore(key(T2, 0), key(T3, 1)), "the received message is before the condition");
    }

    /** B3: conditions neither hide nor cause a violation. */
    @Test
    void consistency_isThatOfTheGraphWithoutConditions() {
        GraphEvent[] more = {constraint(T3, 1, positive("x"), true), constraint(T2, 2, positive("x"), false)};
        assertEquals(Optional.empty(), MpConsistency.check(graph(false)));
        assertEquals(Optional.empty(), MpConsistency.check(graph(false, more)));
        Optional<MpConsistency.Violation> plain = MpConsistency.check(graph(true));
        assertTrue(plain.isPresent(), "p2p: the second message cannot be read first");
        assertEquals(plain, MpConsistency.check(graph(true, more)));
    }

    // ------------------------------------------------------------------ the summary

    private static Summary summarize(ExecutionGraph g, String... visible) {
        return SummaryExporter.summarize(g, ROLES, List.of(visible), encoder());
    }

    private static void refusedBySummary(String what, ExecutionGraph g, String... visible) {
        // Another exception type would leave MustStrategy.resetIteration, which catches this one only.
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> summarize(g, visible), what);
        assertTrue(e.getMessage().contains("symbolic condition"), what + ": " + e.getMessage());
    }

    /** B4. */
    @Test
    void summary_isRefused() {
        assertDoesNotThrow(() -> summarize(graph(false), "s", "r"), "the control: the graph without a condition");
        for (boolean taken : new boolean[] {true, false}) {
            GraphEvent inReceiver = constraint(T3, 1, positive("x"), taken);
            refusedBySummary("last event of a visible thread", graph(false, inReceiver), "s", "r");
            refusedBySummary("last event of an invisible thread", graph(false, inReceiver), "s");
            refusedBySummary("before a block", graph(false, inReceiver, block(T3, 2)), "s", "r");
            refusedBySummary("before a send", graph(false, constraint(T2, 2, positive("x"), taken),
                    send(T2, 3, P2P, T3, new Num(3))), "s", "r");
            refusedBySummary("of an invisible sender", graph(false, constraint(T2, 2, positive("x"), taken)), "r");
        }
    }

    /** A condition in a thread without a role (main) is no less a part of the path. */
    @Test
    void summary_isRefused_forAThreadWithoutARole() {
        refusedBySummary("in main", graph(false, constraint(Tid.of(1), 0, positive("x"), true)), "s", "r");
    }

    // ------------------------------------------------------------------ witnesses, stored graphs, split runs

    /** B5, B6. */
    @Test
    void writers_refuseTheLabel() {
        ExecutionGraph g = graph(false, constraint(T3, 1, positive("x"), true));
        List<WitnessWriter.Inserted> made =
                List.of(new WitnessWriter.Creation(1, 0, 2), new WitnessWriter.Creation(1, 0, 3));
        Map<Long, String> names = Map.of(1L, "main", 2L, "s", 3L, "r");
        assertDoesNotThrow(() -> GraphJson.threads(graph(false), made, names, Set.of(), Set.of(2L, 3L), encoder()));
        assertDoesNotThrow(() -> WitnessWriter.write(1, "{}", graph(false), made, names, Set.of(), encoder()));
        for (Set<Long> visible : List.of(Set.of(2L, 3L), Set.<Long>of())) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> GraphJson.threads(g, made, names, Set.of(), visible, encoder()));
            assertTrue(e.getMessage().contains("Constraint"), e.getMessage());
        }
        IllegalArgumentException w = assertThrows(IllegalArgumentException.class,
                () -> WitnessWriter.write(1, "{}", g, made, names, Set.of(), encoder()));
        assertTrue(w.getMessage().contains("Constraint"), w.getMessage());
        IllegalArgumentException s = assertThrows(IllegalArgumentException.class,
                () -> TypedGraphEncoding.label(new MpLabel.Constraint(positive("x"), true), names::get));
        assertTrue(s.getMessage().contains("split mode refuses"), s.getMessage());
    }
}
