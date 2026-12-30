package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * The search for backward revisits against the loops of commit 7ab24645, which are copied here: the version before the
 * label of a symbolic condition existed. The copies share only {@code Graph}, {@code deliverable} and {@code
 * consistentTie} with the code under test; these are the same in both versions. The graphs are made at random, with
 * porf-closed shared memory, messages of the three models, spawn edges, choices and conditions.
 */
class S1RevisitReferenceTest {

    private static final int GRAPHS = 30_000;
    private static final long REVISITOR = 2;

    /** A message. */
    record Num(int n) implements MpMessage {}

    // ------------------------------------------------------------------ the reference

    /** What a search does: the revisits, as lists of the revisited event, the revisiting one and the deleted ones. */
    private record Found(List<String> items, List<List<EventKey>> log, boolean halted) {}

    /** The loops of the base on one graph. A deleted condition is not in the base; see {@link #accepts}. */
    private static final class Reference {
        private final Graph graph;
        private final boolean memory;
        private final List<String> items = new ArrayList<>();
        private final List<List<EventKey>> log = new ArrayList<>();

        Reference(Graph graph, boolean memory) {
            this.graph = graph;
            this.memory = memory;
        }

        /** The loop of both callers in the base; {@code null}: the run must end here (DESIGN-P1, section 9). */
        private Boolean accepts(Graph.Node r, Set<EventKey> deleted, Graph.Node s) {
            boolean ok = revisitCondition(r, s);
            boolean condition = false;
            for (Graph.Node e : graph.nodesByStamp()) {
                if (!ok) {
                    break;
                }
                if (deleted.contains(e.key)) {
                    if (e.label instanceof MpLabel.Constraint) {
                        condition = true;
                    } else {
                        ok = revisitCondition(e, s);
                    }
                }
            }
            return ok && condition ? null : (Boolean) ok;
        }

        private Set<EventKey> deleted(Graph.Node r, Graph.Node s) {
            Set<EventKey> deleted = new HashSet<>();
            for (Graph.Node e : graph.nodesByStamp()) {
                if (e.stamp > r.stamp && e != s && !s.inPrefix(e.key)) {
                    deleted.add(e.key);
                }
            }
            return deleted;
        }

        private Set<EventKey> keep(Set<EventKey> deleted) {
            Set<EventKey> keep = new HashSet<>();
            for (Graph.Node e : graph.nodesByStamp()) {
                if (!deleted.contains(e.key)) {
                    keep.add(e.key);
                }
            }
            return keep;
        }

        private void log(EventKey r, EventKey e, Set<EventKey> deleted) {
            List<EventKey> l = new ArrayList<>(List.of(r, e));
            l.addAll(new TreeSet<>(deleted));
            log.add(l);
        }

        Found backwardRevisits(Graph.Node s) {
            MpLabel.Send sl = (MpLabel.Send) s.label;
            List<Graph.Node> candidates = new ArrayList<>();
            for (Graph.Node r : graph.nodesByStamp()) {
                if (!(r.label instanceof MpLabel.Recv rl) || r.key.tid() != sl.dst().raw()
                        || rl.model() != sl.model()) {
                    continue;
                }
                if (r == s || !r.guard.test(sl.value()) || s.inPrefix(r.key)) {
                    continue;
                }
                candidates.add(r);
            }
            for (Graph.Node r : candidates) {
                Set<EventKey> deleted = deleted(r, s);
                Boolean ok = accepts(r, deleted, s);
                if (ok == null) {
                    return new Found(items, log, true);
                }
                if (!ok) {
                    continue;
                }
                Graph restricted = graph.restrictTo(keep(deleted));
                restricted.setRf(r.key, s.key);
                items.add(text(restricted));
                log(r.key, s.key, deleted);
            }
            return new Found(items, log, false);
        }

        Found writeRevisits(Graph.Node w) {
            String x = w.location();
            List<Graph.Node> candidates = new ArrayList<>();
            for (Graph.Node r : graph.nodesByStamp()) {
                if (r.isRead() && x.equals(r.location()) && !w.inPrefix(r.key)) {
                    candidates.add(r);
                }
            }
            for (Graph.Node r : candidates) {
                Set<EventKey> deleted = deleted(r, w);
                Boolean ok = accepts(r, deleted, w);
                if (ok == null) {
                    return new Found(items, log, true);
                }
                if (!ok) {
                    continue;
                }
                log(r.key, w.key, deleted);
                Graph kept = graph.restrictTo(keep(deleted));
                int positions = kept.co(x).size() - 1;
                for (int pos = positions; pos >= 0; pos--) {
                    Graph g = kept.copy();
                    g.placeCo(w.key, pos);
                    g.setMrf(r.key, w.key);
                    items.add(text(g));
                }
            }
            return new Found(items, log, false);
        }

        private boolean revisitCondition(Graph.Node e, Graph.Node s) {
            if (e.label instanceof MpLabel.Recv r && !r.blocking()) {
                return e.bottom;
            }
            if (e.label instanceof MpLabel.Nondet nd) {
                return nd.chosen() == 0;
            }
            Set<EventKey> previous = new HashSet<>();
            for (Graph.Node x : graph.nodesByStamp()) {
                if (x.stamp <= e.stamp || s.inPrefix(x.key)) {
                    previous.add(x.key);
                }
            }
            if (e.isRead()) {
                EventKey latest = null;
                for (EventKey y : graph.co(e.location())) {
                    if (previous.contains(y) && !y.equals(e.key)) {
                        latest = y;
                    }
                }
                return latest == null ? e.bottom : latest.equals(e.rf);
            }
            if (e.isWrite()) {
                for (Graph.Node q : graph.nodesByStamp()) {
                    if (q.isRead() && e.key.equals(q.rf) && previous.contains(q.key)) {
                        return false;
                    }
                }
                List<EventKey> c = graph.co(e.location());
                for (int i = c.indexOf(e.key) + 1; i < c.size(); i++) {
                    if (previous.contains(c.get(i))) {
                        return false;
                    }
                }
                return true;
            }
            if (!e.isRecv()) {
                if (!e.isSend()) {
                    return true;
                }
                EventKey reader = graph.readerOf(e.key);
                return reader == null || !previous.contains(reader);
            }
            MpLabel.Recv r = (MpLabel.Recv) e.label;
            List<EventKey> options = deliverable(graph, e.key.tid(), r.model(), e.guard, previous, e.key);
            if (memory && graph.hasMemory()) {
                return e.rf != null && e.rf.equals(MustStrategy.consistentTie(graph, e, previous, options));
            }
            return !options.isEmpty() && options.get(0).equals(e.rf);
        }
    }

    @SuppressWarnings("unchecked")
    private static List<EventKey> deliverable(Graph g, long task, CommunicationModel model,
            Predicate<MpMessage> guard, Set<EventKey> within, EventKey self) {
        try {
            Method m = MustStrategy.class.getDeclaredMethod("deliverable", Graph.class, long.class,
                    CommunicationModel.class, Predicate.class, Set.class, EventKey.class);
            m.setAccessible(true);
            return (List<EventKey>) m.invoke(null, g, task, model, guard, within, self);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    // ------------------------------------------------------------------ the code under test

    private static String text(Graph g) {
        return g + " co=" + g.coLists();
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field f = MustStrategy.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static MustStrategy strategy(Graph g, boolean memory) throws ReflectiveOperationException {
        String old = System.getProperty("jmc.must.memory");
        System.setProperty("jmc.must.memory", Boolean.toString(memory));
        MustStrategy s;
        try {
            s = new MustStrategy(1L, "build/test-results/s1-reference");
        } finally {
            if (old == null) {
                System.clearProperty("jmc.must.memory");
            } else {
                System.setProperty("jmc.must.memory", old);
            }
        }
        assertEquals(memory, field("memory").get(s), "the mode");
        field("graph").set(s, g);
        s.revisitLog = new ArrayList<>();
        return s;
    }

    /** Calls {@code backwardRevisits} or {@code writeRevisits}. */
    private static Found search(String caller, Graph g, Graph.Node last, boolean memory) throws Exception {
        MustStrategy s = strategy(g, memory);
        Method m = MustStrategy.class.getDeclaredMethod(caller, Graph.Node.class);
        m.setAccessible(true);
        boolean halted = false;
        try {
            m.invoke(s, last);
        } catch (InvocationTargetException e) {
            String message = String.valueOf(e.getCause().getMessage());
            if (!message.contains("deletes a symbolic condition")) {
                throw e;
            }
            halted = true;
        }
        assertEquals(halted, field("fault").get(s) != null, "a halt is recorded as the fault");
        List<String> items = new ArrayList<>();
        for (Object item : (Collection<?>) field("stack").get(s)) {
            Method graph = item.getClass().getDeclaredMethod("g");
            graph.setAccessible(true);
            items.add(text((Graph) graph.invoke(item)));
        }
        // the stack gives the last item first
        Collections.reverse(items);
        return new Found(items, s.revisitLog, halted);
    }

    // ------------------------------------------------------------------ random graphs

    /** What is counted, to know that the comparison is not empty. */
    private static final class Counts {
        int revisits;
        int none;
        int halts;
        int haltsAfterAnItem;
        int several;

        void add(Found f) {
            revisits += f.log().size();
            none += f.log().isEmpty() && !f.halted() ? 1 : 0;
            halts += f.halted() ? 1 : 0;
            haltsAfterAnItem += f.halted() && !f.log().isEmpty() ? 1 : 0;
            several += f.log().size() > 1 ? 1 : 0;
        }

        @Override
        public String toString() {
            return "revisits " + revisits + ", graphs with several " + several + ", with none " + none + ", halts "
                    + halts + ", after an item " + haltsAfterAnItem;
        }
    }

    private static MpLabel condition(Random r) {
        return new MpLabel.Constraint(SymInt.variable("x").lt(r.nextInt(3)), r.nextBoolean());
    }

    /**
     * A random graph of up to eleven events of the tasks 2 to 5, then the revisiting event of task 2.
     *
     * @param kinds one letter for each kind of event: c condition, n choice, s send, r blocking receive, t
     *     non-blocking receive, W write, R read
     */
    private static Graph random(Random random, String kinds, boolean write) {
        CommunicationModel[] models = {CommunicationModel.ASYN, CommunicationModel.P2P, CommunicationModel.CD};
        CommunicationModel model = models[random.nextInt(3)];
        Graph g = new Graph();
        int size = 1 + random.nextInt(11);
        for (int i = 0; i < size; i++) {
            long task = REVISITOR + random.nextInt(4);
            char kind = kinds.charAt(random.nextInt(kinds.length()));
            // a spawn or join edge now and then
            Set<EventKey> before = Set.of();
            List<Graph.Node> nodes = new ArrayList<>(g.nodesByStamp());
            if (!nodes.isEmpty() && random.nextInt(8) == 0) {
                before = Set.of(nodes.get(random.nextInt(nodes.size())).key);
            }
            switch (kind) {
                case 'c' -> g.append(task, condition(random), null, before);
                case 'n' -> g.append(task, new MpLabel.Nondet(2, random.nextInt(4) == 0 ? 1 : 0), null, before);
                case 's' -> g.append(task, new MpLabel.Send(model, Tid.of(REVISITOR + random.nextInt(4)),
                        new Num(random.nextInt(4))), null, before);
                case 'W' -> {
                    String x = random.nextInt(3) == 0 ? "y" : "x";
                    Graph.Node w = g.append(task, new MpLabel.Write(x, "" + i), null, before);
                    int writes = g.co(x).size();
                    g.placeCo(w.key, random.nextInt(3) == 0 ? random.nextInt(writes + 1) : writes);
                }
                case 'R' -> {
                    String x = random.nextInt(3) == 0 ? "y" : "x";
                    List<EventKey> writes = g.co(x);
                    Graph.Node r = g.append(task, new MpLabel.Read(x), null, before);
                    if (writes.isEmpty() || random.nextInt(4) == 0) {
                        g.setInit(r.key);
                    } else {
                        g.setMrf(r.key, writes.get(random.nextInt(2) == 0 ? writes.size() - 1
                                : random.nextInt(writes.size())));
                    }
                }
                default -> {
                    int modulus = random.nextInt(3) == 0 ? 2 : 1;
                    Predicate<MpMessage> guard = m -> ((Num) m).n() % modulus == 0;
                    List<EventKey> options = deliverable(g, task, model, guard, null, null);
                    boolean blocking = kind == 'r' && !options.isEmpty();
                    Graph.Node r = g.append(task, new MpLabel.Recv(model, blocking), guard, before);
                    if (options.isEmpty() || !blocking && random.nextInt(4) != 0) {
                        g.setBottom(r.key);
                    } else {
                        g.setRf(r.key, options.get(random.nextInt(2) == 0 ? 0 : random.nextInt(options.size())));
                    }
                }
            }
        }
        if (write) {
            Graph.Node w = g.append(REVISITOR, new MpLabel.Write("x", "last"), null);
            g.placeCo(w.key, g.co("x").size());
        } else {
            g.append(REVISITOR, new MpLabel.Send(model, Tid.of(REVISITOR + 1), new Num(random.nextInt(4))), null);
        }
        return g;
    }

    private static Counts compare(String caller, String kinds, boolean memory, long seed) throws Exception {
        Random random = new Random(seed);
        Counts counts = new Counts();
        for (int k = 0; k < GRAPHS; k++) {
            boolean write = caller.equals("writeRevisits");
            Graph g = random(random, kinds, write);
            List<Graph.Node> own = g.task(REVISITOR);
            Graph.Node last = own.get(own.size() - 1);
            String before = text(g);
            Reference reference = new Reference(g, memory);
            Found expected = write ? reference.writeRevisits(last) : reference.backwardRevisits(last);
            assertEquals(expected, search(caller, g, last, memory), "graph " + k + ": " + before);
            assertEquals(before, text(g), "the search changed the graph");
            counts.add(expected);
        }
        System.out.println("S1 reference, " + caller + " " + kinds + ": " + counts);
        assertTrue(counts.revisits > 1000 && counts.none > 1000 && counts.several > 100, counts.toString());
        return counts;
    }

    /** Without conditions both callers do what the base does. */
    @Test
    void messages_withoutConditions() throws Exception {
        assertEquals(0, compare("backwardRevisits", "nssrtt", false, 1).halts);
    }

    @Test
    void messagesAndMemory_withoutConditions() throws Exception {
        assertEquals(0, compare("backwardRevisits", "nssrttWR", true, 2).halts);
    }

    @Test
    void writes_withoutConditions() throws Exception {
        assertEquals(0, compare("writeRevisits", "nWWRRR", true, 3).halts);
        assertEquals(0, compare("writeRevisits", "nsrtWWRRR", true, 4).halts);
    }

    /** With them: the same, up to the first revisit that the base would make and that deletes a condition. */
    @Test
    void messages_withConditions() throws Exception {
        Counts c = compare("backwardRevisits", "cnssrtt", false, 5);
        assertTrue(c.halts > 1000, c.toString());
        // a later candidate deletes less, so the first accepted one would have halted already
        assertEquals(0, c.haltsAfterAnItem);
    }

    @Test
    void writes_withConditions() throws Exception {
        Counts c = compare("writeRevisits", "cnWWRRR", true, 6);
        assertTrue(c.halts > 1000, c.toString());
        assertEquals(0, c.haltsAfterAnItem);
    }

    // ------------------------------------------------------------------ hand-built, for writeRevisits

    /** The initial value read by task 3, then the events of task 4, then the write of task 2, with one before it. */
    private static Found byHand(boolean before, MpLabel own, MpLabel... deleted) throws Exception {
        Graph g = new Graph();
        if (before) {
            g.append(4, new MpLabel.Constraint(SymInt.variable("x").lt(0), true), null);
        }
        Graph.Node r = g.append(3, new MpLabel.Read("x"), null);
        g.setInit(r.key);
        for (MpLabel l : deleted) {
            g.append(4, l, null);
        }
        if (own != null) {
            g.append(REVISITOR, own, null);
        }
        Graph.Node w = g.append(REVISITOR, new MpLabel.Write("x", "1"), null);
        g.placeCo(w.key, 0);
        return search("writeRevisits", g, w, true);
    }

    @Test
    void writes_theConditionByItsPlace() throws Exception {
        MpLabel c = new MpLabel.Constraint(SymInt.variable("x").lt(0), false);
        MpLabel first = new MpLabel.Nondet(2, 0);
        MpLabel second = new MpLabel.Nondet(2, 1);
        assertEquals(1, byHand(false, null).items().size(), "the control");
        assertEquals(1, byHand(false, null, first).items().size());
        assertEquals(1, byHand(true, null).items().size(), "kept: before the read");
        assertEquals(1, byHand(false, c).items().size(), "kept: before the write, in its process");
        for (Found f : List.of(byHand(true, null), byHand(false, c))) {
            assertTrue(f.items().get(0).contains("Constraint"), "the condition stays: " + f);
        }
        for (List<MpLabel> deleted : List.of(List.of(c), List.of(c, first), List.of(first, c), List.of(c, c))) {
            Found f = byHand(false, null, deleted.toArray(new MpLabel[0]));
            assertTrue(f.halted() && f.items().isEmpty(), deleted + ": " + f);
        }
        for (List<MpLabel> deleted : List.of(List.of(c, second), List.of(second, c), List.of(c, second, c))) {
            assertEquals(new Found(List.of(), List.of(), false), byHand(false, null, deleted.toArray(new MpLabel[0])),
                    "ruled out by the choice: " + deleted);
        }
    }

    /** The control of the reference: a changed loop is seen. The graphs contain what each part of the loop tests. */
    @Test
    void theReference_needsEveryPartOfTheLoop() throws Exception {
        for (String caller : List.of("backwardRevisits", "writeRevisits")) {
            boolean write = caller.equals("writeRevisits");
            Random random = new Random(7);
            int byR = 0;
            int byDeleted = 0;
            for (int k = 0; k < 20_000; k++) {
                Graph g = random(random, write ? "nWWRRR" : "nssrtt", write);
                List<Graph.Node> own = g.task(REVISITOR);
                Graph.Node last = own.get(own.size() - 1);
                Reference ref = new Reference(g, write);
                for (Graph.Node r : g.nodesByStamp()) {
                    boolean candidate = write ? r.isRead() && "x".equals(r.location())
                            : r.isRecv() && r.key.tid() == REVISITOR + 1;
                    if (!candidate || last.inPrefix(r.key)) {
                        continue;
                    }
                    boolean itself = ref.revisitCondition(r, last);
                    boolean others = ref.deleted(r, last).stream().allMatch(e -> ref.revisitCondition(g.node(e), last));
                    byR += !itself && others ? 1 : 0;
                    byDeleted += itself && !others ? 1 : 0;
                }
            }
            System.out.println("S1 reference, " + caller + ": ruled out by the revisited event alone " + byR
                    + ", by a deleted one alone " + byDeleted);
            assertTrue(byR > 200 && byDeleted > 200, byR + " " + byDeleted);
        }
    }
}
