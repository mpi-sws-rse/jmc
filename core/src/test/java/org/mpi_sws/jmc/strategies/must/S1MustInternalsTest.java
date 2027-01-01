package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.consistency.MpConsistency;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * The label of a symbolic condition in the backward revisits of {@code must} (DESIGN-P1, sections 4.2, 7 and 9). No run
 * can produce the label in this step, so the graphs are made by hand and the private methods are called directly.
 */
class S1MustInternalsTest {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final long RECEIVER = 2;
    private static final long SENDER = 3;
    private static final long WORKER = 4;

    /** A message. */
    record Num(int n) implements MpMessage {}

    private static SymBool positive() {
        return SymInt.variable("x").gt(0);
    }

    private static MpLabel condition(boolean taken) {
        return new MpLabel.Constraint(positive(), taken);
    }

    private static Field field(String name) throws NoSuchFieldException {
        Field f = MustStrategy.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    /** A strategy whose current graph is {@code g}. */
    private static MustStrategy strategy(Graph g) throws ReflectiveOperationException {
        MustStrategy s = new MustStrategy(1L, "build/test-results/s1-internals");
        field("graph").set(s, g);
        return s;
    }

    private static Collection<?> stack(MustStrategy s) throws ReflectiveOperationException {
        return (Collection<?>) field("stack").get(s);
    }

    /** Calls a private method; the exception it threw, or its result. */
    private static Object call(MustStrategy s, String name, Object... args) throws ReflectiveOperationException {
        Class<?>[] types = new Class<?>[args.length];
        Arrays.fill(types, Graph.Node.class);
        Method m = MustStrategy.class.getDeclaredMethod(name, types);
        m.setAccessible(true);
        try {
            return m.invoke(s, args);
        } catch (InvocationTargetException e) {
            return e.getCause();
        }
    }

    /** A non-blocking receive that read nothing, the given labels of the worker, and a send to the receiver. */
    private static final class Case {
        final Graph graph = new Graph();
        final Graph.Node receive;
        final Graph.Node send;

        Case(List<MpLabel> before, List<MpLabel> deleted, List<MpLabel> inSender) {
            before.forEach(l -> graph.append(WORKER, l, null));
            receive = graph.append(RECEIVER, new MpLabel.Recv(ASYN, false), m -> true);
            graph.setBottom(receive.key);
            deleted.forEach(l -> graph.append(WORKER, l, null));
            inSender.forEach(l -> graph.append(SENDER, l, null));
            send = graph.append(SENDER, new MpLabel.Send(ASYN, Tid.of(RECEIVER), new Num(1)), null);
        }

        /** The result of the search for revisits: the number of items, or the exception. */
        Object revisits() throws ReflectiveOperationException {
            MustStrategy s = strategy(graph);
            Object r = call(s, "backwardRevisits", send);
            if (r instanceof Throwable t) {
                assertEquals(0, stack(s).size(), "an item was pushed before " + t);
                return t;
            }
            return stack(s).size();
        }
    }

    private static Case deleted(MpLabel... labels) {
        return new Case(List.of(), List.of(labels), List.of());
    }

    private static void unsupported(Object result) {
        assertTrue(result instanceof Throwable, "silently accepted, result " + result);
        String message = ((Throwable) result).getMessage();
        assertTrue(message != null && message.contains("symbolic condition") && message.contains("not supported"),
                "message " + message);
    }

    /** B7. */
    @Test
    void revisitCondition_neverAcceptsACondition() throws Exception {
        for (boolean taken : new boolean[] {true, false}) {
            Case c = deleted(condition(taken));
            Graph.Node e = c.graph.task(WORKER).get(0);
            unsupported(call(strategy(c.graph), "revisitCondition", e, c.send));
        }
        Case control = deleted(new MpLabel.Nondet(2, 0), new MpLabel.Nondet(2, 1));
        MustStrategy s = strategy(control.graph);
        assertEquals(true, call(s, "revisitCondition", control.graph.task(WORKER).get(0), control.send));
        assertEquals(false, call(s, "revisitCondition", control.graph.task(WORKER).get(1), control.send));
        assertEquals(true, call(s, "revisitCondition", control.receive, control.send));
    }

    /** B8: the whole path, with controls in place of the condition. */
    @Test
    void revisitThatDeletesACondition_isUnsupported() throws Exception {
        assertEquals(1, deleted().revisits(), "nothing deleted: one revisit");
        assertEquals(1, deleted(new MpLabel.Nondet(2, 0)).revisits());
        assertEquals(0, deleted(new MpLabel.Nondet(2, 1)).revisits());
        for (boolean taken : new boolean[] {true, false}) {
            unsupported(deleted(condition(taken)).revisits());
            unsupported(deleted(new MpLabel.Nondet(2, 0), condition(taken)).revisits());
        }
        Case c = deleted(condition(true));
        MustStrategy s = strategy(c.graph);
        call(s, "backwardRevisits", c.send);
        assertNotNull(field("fault").get(s), "recorded as the fault, so that the program cannot swallow it");
    }

    /** The conditions that a revisit keeps do not matter: those before the receive, and those before the send. */
    @Test
    void revisitThatKeepsTheConditions_isMade() throws Exception {
        assertEquals(1, new Case(List.of(condition(true)), List.of(), List.of()).revisits());
        assertEquals(1, new Case(List.of(), List.of(), List.of(condition(false))).revisits());
    }

    /**
     * Section 9: the run halts "if a candidate revisit passes all other conditions and has a deleted constraint". Here
     * another deleted event fails its condition, so there is no revisit, with or without symbolic conditions.
     */
    @Test
    void revisitThatFailsForAnotherReason_doesNotHalt() throws Exception {
        assertEquals(0, deleted(new MpLabel.Nondet(2, 1), condition(true)).revisits(), "the other event is earlier");
        assertEquals(0, deleted(condition(true), new MpLabel.Nondet(2, 1)).revisits(), "the other event is later");
    }

    /** The revisits found: the position among the receives of each revisited one, and whether the search halted. */
    private record Found(List<Integer> revisited, boolean halted) {}

    private static Found search(Graph g, Graph.Node send) throws ReflectiveOperationException {
        MustStrategy s = strategy(g);
        Object r = call(s, "backwardRevisits", send);
        if (r != null) {
            unsupported(r);
        }
        List<Integer> revisited = new ArrayList<>();
        for (Object item : stack(s)) {
            Method graph = item.getClass().getDeclaredMethod("g");
            graph.setAccessible(true);
            int position = 0;
            for (Graph.Node n : ((Graph) graph.invoke(item)).task(RECEIVER)) {
                if (n.isRecv()) {
                    if (send.key.equals(n.rf)) {
                        revisited.add(position);
                    }
                    position++;
                }
            }
        }
        // the stack gives the last item first
        Collections.sort(revisited);
        return new Found(revisited, r != null);
    }

    /** One event of a random graph; {@code source} chooses the send that a receive reads. */
    private record Step(long task, char kind, int number, int source) {}

    /** The graph of the steps, with or without the conditions; the send of the revisit comes last. */
    private static Graph build(List<Step> steps, boolean conditions) {
        Graph g = new Graph();
        int n = 100;
        for (Step x : steps) {
            n++;
            switch (x.kind()) {
                case 'c' -> {
                    if (conditions) {
                        g.append(x.task(), condition(x.number() == 0), null);
                    }
                }
                case 'n' -> g.append(x.task(), new MpLabel.Nondet(2, x.number()), null);
                case 's' -> g.append(x.task(), new MpLabel.Send(ASYN, Tid.of(x.number()), new Num(n)), null);
                default -> {
                    List<Graph.Node> unread = new ArrayList<>();
                    for (Graph.Node e : g.nodesByStamp()) {
                        if (e.isSend() && ((MpLabel.Send) e.label).dst().raw() == x.task()
                                && g.readerOf(e.key) == null) {
                            unread.add(e);
                        }
                    }
                    boolean blocking = x.kind() == 'r' && !unread.isEmpty();
                    Graph.Node r = g.append(x.task(), new MpLabel.Recv(ASYN, blocking), m -> true);
                    if (unread.isEmpty() || x.kind() == 't' && x.number() == 0) {
                        g.setBottom(r.key);
                    } else {
                        g.setRf(r.key, unread.get(x.source() % unread.size()).key);
                    }
                }
            }
        }
        g.append(SENDER, new MpLabel.Send(ASYN, Tid.of(RECEIVER), new Num(1)), null);
        return g;
    }

    private static Graph.Node last(Graph g) {
        List<Graph.Node> l = g.task(SENDER);
        return l.get(l.size() - 1);
    }

    /**
     * Random graphs of up to nine events before the send, among them conditions anywhere, receives that read any send
     * or nothing, choices, and sends. Derived without the code under test: a condition has no effect on the condition
     * of another event, so the revisits are those of the same graph without conditions, up to the first one that would
     * delete a condition; and there the search halts, and only there.
     */
    @Test
    void conditionsAnywhere_haltExactlyWhereARevisitWouldDeleteThem() throws Exception {
        Random random = new Random(20261226L);
        int halted = 0;
        int ruledOut = 0;
        int kept = 0;
        int several = 0;
        int afterAnItem = 0;
        for (int k = 0; k < 40_000; k++) {
            List<Step> steps = new ArrayList<>();
            int size = 2 + random.nextInt(8);
            for (int i = 0; i < size; i++) {
                long task = 2 + random.nextInt(4);
                char kind = "ccnsrt".charAt(random.nextInt(6));
                int number = kind == 's' ? 2 + random.nextInt(4) : random.nextInt(4) == 0 ? 1 : 0;
                steps.add(new Step(task, kind, number, random.nextInt(4)));
            }
            Graph without = build(steps, false);
            Graph with = build(steps, true);
            Found base = search(without, last(without));
            assertFalse(base.halted());
            List<Graph.Node> receives = with.task(RECEIVER).stream().filter(Graph.Node::isRecv).toList();
            List<Integer> expected = new ArrayList<>();
            boolean halts = false;
            Graph.Node s = last(with);
            for (int p : base.revisited()) {
                long deleted = with.nodesByStamp().stream().filter(e -> e.label instanceof MpLabel.Constraint
                        && e.stamp > receives.get(p).stamp && !s.inPrefix(e.key)).count();
                several += deleted > 1 ? 1 : 0;
                if (deleted > 0) {
                    halts = true;
                    afterAnItem += expected.isEmpty() ? 0 : 1;
                    break;
                }
                expected.add(p);
            }
            assertEquals(new Found(expected, halts), search(with, s), "steps " + steps);
            halted += halts ? 1 : 0;
            boolean condition = steps.stream().anyMatch(x -> x.kind() == 'c');
            kept += condition && !halts && !expected.isEmpty() ? 1 : 0;
            ruledOut += condition && base.revisited().isEmpty() && !receives.isEmpty() ? 1 : 0;
        }
        System.out.println("S1 random graphs: halted " + halted + " (several conditions " + several
                + ", after an item " + afterAnItem + "), conditions kept " + kept + ", no revisit " + ruledOut);
        assertTrue(halted > 1000 && several > 100 && kept > 1000 && ruledOut > 1000, "each case is reached");
    }

    /**
     * The halt also comes for a revisit whose graph is inconsistent and would be dropped when it is explored: with
     * p2p, an earlier message of the same sender would be overtaken. The run then ends with an error, so the halt is
     * unneeded there but hides nothing.
     */
    @Test
    void revisitThatWouldBeDropped_haltsToo() throws Exception {
        for (boolean conditions : new boolean[] {false, true}) {
            Graph g = new Graph();
            Graph.Node r = g.append(RECEIVER, new MpLabel.Recv(CommunicationModel.P2P, false), m -> true);
            g.setBottom(r.key);
            if (conditions) {
                g.append(WORKER, condition(true), null);
            }
            g.append(SENDER, new MpLabel.Send(CommunicationModel.P2P, Tid.of(RECEIVER), new Num(1)), null);
            g.append(SENDER, new MpLabel.Send(CommunicationModel.P2P, Tid.of(RECEIVER), new Num(2)), null);
            MustStrategy s = strategy(g);
            Object result = call(s, "backwardRevisits", last(g));
            if (conditions) {
                unsupported(result);
                assertNotNull(field("fault").get(s));
                assertEquals(0, stack(s).size());
            } else {
                assertNull(result);
                assertEquals(1, stack(s).size());
                Object item = stack(s).iterator().next();
                Method graph = item.getClass().getDeclaredMethod("g");
                graph.setAccessible(true);
                assertTrue(MpConsistency.check(((Graph) graph.invoke(item)).toExecutionGraph()).isPresent(),
                        "the graph of the revisit is inconsistent");
            }
        }
    }

    /** B9: no item of the stack comes from a condition yet, so the view of a split run cannot meet one. */
    @Test
    void stackItems_areThoseOfTheBase() throws Exception {
        Class<?> item = Class.forName(MustStrategy.class.getName() + "$Item");
        Set<String> names = new TreeSet<>();
        for (Class<?> c : item.getPermittedSubclasses()) {
            names.add(c.getSimpleName());
        }
        assertEquals(new TreeSet<>(List.of("Backward", "Branch", "Forward", "ForwardRead", "ForwardWrite",
                "Nondet")), names,
                "with a new item, splitView must handle or refuse it, and needs a test");
    }

    /** The working graph keeps the label in copies, restrictions and the immutable form. */
    @Test
    void workingGraph_keepsTheLabel() {
        Case c = new Case(List.of(condition(true)), List.of(condition(false)), List.of());
        Graph.Node first = c.graph.task(WORKER).get(0);
        assertEquals(c.graph.toExecutionGraph().canon(), c.graph.copy().toExecutionGraph().canon());
        Graph r = c.graph.restrictTo(Set.of(first.key));
        assertEquals(condition(true), r.node(first.key).label);
        assertEquals(1, r.size());
        assertFalse(first.isSend() || first.isRecv() || first.isRead() || first.isWrite());
        assertNull(first.location());
    }
}
