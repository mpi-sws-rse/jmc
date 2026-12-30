package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.runtime.scheduling.MpDeliveryValue;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.RecordComponent;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The only place of the commit-5 tests ({@code C5*}) with a name that DESIGN-A.md does not fix, or that is read by
 * reflection. Reconciled with the signatures of the production code of commit 5. {@link #checkNames} and {@link
 * #checkDebugChecks} make a name that is gone a failure of every case: an error inside a callback alone would be
 * turned into UNKNOWN(ENGINE) by {@link RunControl}, which some cases accept.
 */
final class C5Adapter {

    private static final String DEBUG_PROPERTY = "jmc.must.checkCutoff";
    /** Switches the engine's debug checks on in the child JVMs. */
    static final String DEBUG_CHECKS = "-D" + DEBUG_PROPERTY + "=true";

    /** The reason for two events with equal states and answers but different next actions. */
    static final String INCONSISTENT_DECLARATION = "DECLARATION";
    /** The reason for a receive whose guard rejects its own source at the end of the iteration. */
    static final String GUARD_CHANGED = "DRIFT";

    private C5Adapter() {}

    /** The engine of {@code must} in the cutoff mode. */
    static CutoffEngine engine(RunControl control) {
        return new MustStrategy(control);
    }

    static <T> T evaluate(RunControl control, Supplier<T> program, T onFailure) {
        return control.evaluate(program, onFailure);
    }

    static void drift(RunControl control) {
        control.drift(2L, "a test");
    }

    /** Fails if a name used by reflection does not exist. Initialises no class of the engine. */
    static void checkNames() {
        field(MustStrategy.class, "graph");
        field(MustStrategy.class, "stack");
        field(MustStrategy.class, "segments");
        field(MustStrategy.class, "CHECK_CUTOFF");
        field(SegmentDeclarations.class, "current");
        field(Graph.Node.class, "messageKey");
        field(RunControl.class, "evaluating");
        field(RunControl.class, "itemInProgress");
        field(MpThread.class, "EPOCH");
        field(MustStrategy.class, "cutoff");
        field(Graph.class, "initial");
        field(Graph.class, "readerOf");
        field(Graph.class, "tasks");
        field(Graph.Node.class, "hbIn");
        Class<?> mode = field(MustStrategy.class, "cutoff").getType();
        field(mode, "evidence");
        field(mode, "requests");
        Class<?> evidence = evidenceClass(mode);
        for (String part : List.of("iteration", "node", "source", "message", "answer")) {
            field(evidence, part);
        }
        for (String item : List.of("Forward", "Nondet", "Backward")) {
            boolean found = Arrays.stream(MustStrategy.class.getDeclaredClasses())
                    .filter(c -> c.isRecord() && c.getSimpleName().equals(item))
                    .flatMap(c -> Arrays.stream(c.getRecordComponents()))
                    .anyMatch(c -> c.getName().equals("g") && c.getType() == Graph.class);
            if (!found) {
                throw new AssertionError("C5Adapter: reconcile the item " + item + "(Graph g, ...)");
            }
        }
    }

    /** Fails if the debug checks were not as the case asks. To be called after the run. */
    static void checkDebugChecks(boolean on, boolean prefixes) {
        if (Boolean.getBoolean(DEBUG_PROPERTY) != on || (Boolean) get(MustStrategy.class, "CHECK_CUTOFF", null) != on
                || Graph.CHECK != prefixes) {
            throw new AssertionError("C5Adapter: the debug checks of the engine are not " + (on ? "on" : "off"));
        }
    }

    /** The live graph of the engine. */
    static Graph graph(CutoffEngine engine) {
        return (Graph) get(MustStrategy.class, "graph", engine);
    }

    /** The queued items, the next one first. */
    static List<Object> queue(CutoffEngine engine) {
        return new ArrayList<>((Collection<?>) get(MustStrategy.class, "stack", engine));
    }

    static Graph graphOf(Object item) {
        return P4Must.graphOf(item);
    }

    /** The text of the graph that an item stands for: its graph, with the event it adds if it has one. */
    static String meaning(Object item, int processes) {
        ExecutionGraph g = graphOf(item).toExecutionGraph();
        List<List<String>> texts = C5Program.graphTexts(g, processes);
        String kind = item.getClass().getSimpleName();
        if (kind.equals("Backward")) {
            return C5Program.join(texts);
        }
        int process = (int) ((Long) get(item.getClass(), "task", item) - 2);
        String text;
        if (kind.equals("Nondet")) {
            text = C5Program.choiceText((Integer) get(item.getClass(), "optionCount", item),
                    (Integer) get(item.getClass(), "chosen", item));
        } else if (kind.equals("Forward")) {
            EventKey s = (EventKey) get(item.getClass(), "send", item);
            boolean blocking = ((MpLabel.Recv) get(item.getClass(), "label", item)).blocking();
            text = s == null ? C5Program.BOTTOM_TEXT : C5Program.readText(blocking, (int) s.tid() - 2,
                    g.threads().get(s.tid()).stream().filter(e -> e.isSend() && e.key().idx() < s.idx()).count());
        } else {
            throw new AssertionError("C5Adapter: unknown item " + kind);
        }
        texts.get(process).add(text);
        return C5Program.join(texts);
    }

    /** The events of the graph that an item stands for. */
    static List<C5Axioms.Event> events(Object item) {
        Graph g = graphOf(item);
        List<C5Axioms.Event> out = C5Axioms.events(g);
        String kind = item.getClass().getSimpleName();
        if (!kind.equals("Backward")) {
            long task = (Long) get(item.getClass(), "task", item);
            EventKey key = new EventKey(task, g.task(task).size());
            if (kind.equals("Nondet")) {
                out.add(new C5Axioms.Event(key, new MpLabel.Nondet((Integer) get(item.getClass(), "optionCount", item),
                        (Integer) get(item.getClass(), "chosen", item)), null, null, false));
            } else if (kind.equals("Forward")) {
                EventKey send = (EventKey) get(item.getClass(), "send", item);
                @SuppressWarnings("unchecked")
                Predicate<MpMessage> guard = (Predicate<MpMessage>) get(item.getClass(), "guard", item);
                out.add(new C5Axioms.Event(key, (MpLabel.Recv) get(item.getClass(), "label", item), guard, send,
                        send == null));
            } else {
                throw new AssertionError("C5Adapter: unknown item " + kind);
            }
        }
        return out;
    }

    /** For each send that is read, its reader; the live map. */
    @SuppressWarnings("unchecked")
    static Map<EventKey, EventKey> readers(Graph g) {
        return (Map<EventKey, EventKey>) get(Graph.class, "readerOf", g);
    }

    /** The events of a task; the live list. */
    @SuppressWarnings("unchecked")
    static List<Graph.Node> tasks(Graph g, long task) {
        return ((Map<Long, List<Graph.Node>>) get(Graph.class, "tasks", g)).get(task);
    }

    /** Replaces the spawn and join predecessors of an event, and leaves its clock. */
    static void setPredecessors(Graph.Node n, Set<EventKey> predecessors) {
        try {
            field(Graph.Node.class, "hbIn").set(n, predecessors);
        } catch (IllegalAccessException e) {
            throw new AssertionError("C5Adapter: cannot write Graph.Node.hbIn", e);
        }
    }

    /** Takes all queued items away without a report. */
    static void loseQueue(CutoffEngine engine) {
        ((Collection<?>) get(MustStrategy.class, "stack", engine)).clear();
    }

    /** Makes the graph forget what a process declared before its first request. */
    static void forgetInitial(Graph g, long task) {
        ((Map<?, ?>) get(Graph.class, "initial", g)).remove(task);
    }

    private static Class<?> evidenceClass(Class<?> mode) {
        return Arrays.stream(mode.getDeclaredClasses()).filter(c -> c.getSimpleName().equals("Evidence")).findFirst()
                .orElseThrow(() -> new AssertionError("C5Adapter: reconcile the record Evidence"));
    }

    /** What was established about each event in this iteration; the live map. */
    @SuppressWarnings("unchecked")
    static Map<EventKey, Object> evidence(CutoffEngine engine) {
        Object mode = get(MustStrategy.class, "cutoff", engine);
        return (Map<EventKey, Object>) get(mode.getClass(), "evidence", mode);
    }

    /** A copy of the evidence of a receive in which the send has another index; same source, message and node. */
    static Object evidenceWithNextIndex(Object e) {
        MpDeliveryValue d = (MpDeliveryValue) get(e.getClass(), "answer", e);
        return evidenceWith(e, 0, null, MpDeliveryValue.of(d.src(), d.sendIndex() + 1, d.value()));
    }

    /** A copy of an evidence record from {@code iterationsBack} iterations before, or for another node. */
    static Object evidenceWith(Object e, int iterationsBack, Graph.Node node) {
        return evidenceWith(e, iterationsBack, node, get(e.getClass(), "answer", e));
    }

    private static Object evidenceWith(Object e, int iterationsBack, Graph.Node node, Object answer) {
        try {
            Class<?> c = e.getClass();
            Constructor<?> k = c.getDeclaredConstructor(Arrays.stream(c.getRecordComponents())
                    .map(RecordComponent::getType).toArray(Class<?>[]::new));
            k.setAccessible(true);
            return k.newInstance((Integer) get(c, "iteration", e) - iterationsBack,
                    node == null ? get(c, "node", e) : node, get(c, "source", e), get(c, "message", e),
                    answer);
        } catch (ReflectiveOperationException x) {
            throw new AssertionError("C5Adapter: reconcile the record Evidence", x);
        }
    }

    /** The declarations of the running segments. */
    @SuppressWarnings("unchecked")
    static Map<Long, Object> running(CutoffEngine engine) {
        return (Map<Long, Object>) get(SegmentDeclarations.class, "current",
                get(MustStrategy.class, "segments", engine));
    }

    /** The held requests by task; the live map. */
    @SuppressWarnings("unchecked")
    static Map<Long, Object> requests(CutoffEngine engine) {
        Object mode = get(MustStrategy.class, "cutoff", engine);
        return (Map<Long, Object>) get(mode.getClass(), "requests", mode);
    }

    static Object messageKey(Graph.Node n) {
        return get(Graph.Node.class, "messageKey", n);
    }

    /** How deep the calling thread is inside evaluations of program code. */
    static int depth(RunControl control) {
        return ((int[]) ((ThreadLocal<?>) get(RunControl.class, "evaluating", control)).get())[0];
    }

    static Object itemInProgress(RunControl control) {
        return get(RunControl.class, "itemInProgress", control);
    }

    static long epoch() {
        return ((AtomicLong) get(MpThread.class, "EPOCH", null)).get();
    }

    private static Field field(Class<?> c, String name) {
        try {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            return f;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("C5Adapter: reconcile the field " + c.getSimpleName() + "." + name, e);
        }
    }

    private static Object get(Class<?> c, String name, Object of) {
        try {
            return field(c, name).get(of);
        } catch (IllegalAccessException e) {
            throw new AssertionError("C5Adapter: cannot read " + c.getSimpleName() + "." + name, e);
        }
    }
}
