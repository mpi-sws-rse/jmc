package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The only place of the commit-6 tests with a name that DESIGN-A.md does not fix. The names are those the implementer
 * gave; no expectation comes from there.
 *
 * <p>Not fixed by the design: {@code Verdict.Reason.BUDGET}, {@code Options.withMaxEvents}, {@code MustStrategy(
 * RunControl, KeyMode)}, {@code Result.cut} and {@code Result.failure}, all parts of {@code FailureRecord}, {@code
 * endGraphs} and {@code cutEndGraphs}, and, by reflection, the fields {@code *Ends} of the engine's cutoff mode. A name
 * that is gone does not compile, or fails here.
 */
final class C6Adapter {

    static final String BUDGET = Verdict.Reason.BUDGET.name();

    private C6Adapter() {}

    static boolean isBudget(Verdict v) {
        return v != null && v.reason() == Verdict.Reason.BUDGET;
    }

    static CutoffRun.Options withMaxEvents(CutoffRun.Options o, long maxEvents) {
        return o.withMaxEvents(maxEvents);
    }

    static long defaultMaxEvents() {
        return CutoffRun.Options.defaults().maxEvents();
    }

    /** The engine; DECLARED is the default, so nothing is said about the mode. */
    static CutoffEngine engine(RunControl control, C6Oracle.Mode mode) {
        return mode == C6Oracle.Mode.DECLARED ? C5Adapter.engine(control) : new MustStrategy(control, KeyMode.RAW);
    }

    static long cut(CutoffRun.Result r) {
        return r.cut();
    }

    /** The two kinds of blocked ends, as {@link C6Oracle#stuck}. */
    static String stuck(CutoffRun.Result r) {
        return r.receiveDeadlock() + "/" + r.assumeOnly();
    }

    /** What is wrong with the numbers of a result in themselves, and in the line that is printed. */
    static List<String> badNumbers(CutoffRun.Result r) {
        List<String> bad = new ArrayList<>();
        if (r.receiveDeadlock() < 0 || r.assumeOnly() < 0 || r.blocked() != r.receiveDeadlock() + r.assumeOnly()) {
            bad.add("blocked " + r.blocked() + " is not the sum of receive/assume " + stuck(r));
        }
        String numbers = " complete=" + r.complete() + " blocked=" + r.blocked() + " cut=" + r.cut()
                + " receiveDeadlock=" + r.receiveDeadlock() + " assumeOnly=" + r.assumeOnly() + " missing=";
        String line = CutoffRun.resultLine(r);
        if (!line.startsWith("CUTOFF-RESULT verdict=" + r.verdict().kind() + " ") || !line.contains(numbers)) {
            bad.add("the printed line: " + line);
        }
        return bad;
    }

    /** Queues the next item a second time, if it is of the given kind, which must copy its graph when it is taken. */
    @SuppressWarnings("unchecked")
    static boolean duplicateNext(CutoffEngine engine, String kind) {
        try {
            Field stack = MustStrategy.class.getDeclaredField("stack");
            stack.setAccessible(true);
            Deque<Object> items = (Deque<Object>) stack.get(engine);
            if (items.isEmpty() || !items.peek().getClass().getSimpleName().equals(kind)) {
                return false;
            }
            items.push(items.peek());
            return true;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("C6Adapter: reconcile MustStrategy.stack", e);
        }
    }

    /** What the engine calls before it ends an iteration: 4.8 (12). */
    static void cut(RunControl control, Set<Long> processes) {
        control.cut(processes);
    }

    /** What the engine calls when an event would pass the budget: 4.8 (13). */
    static void budgetPassed(RunControl control, long process) {
        control.budgetPassed(process);
    }

    static void keepGraphs(CutoffEngine engine, boolean keep) {
        ((MustStrategy) engine).setKeepGraphs(keep);
    }

    /** The end graphs of cut, complete and blocked iterations; only if they are kept. */
    static List<Integer> endGraphs(CutoffEngine engine) {
        MustStrategy s = (MustStrategy) engine;
        return List.of(s.cutEndGraphs().size(), s.endGraphs(false).size(), s.endGraphs(true).size());
    }

    /** How many entries the maps of end graphs have, whether or not a method shows them. */
    static int storedEnds(CutoffEngine engine) {
        try {
            Field mode = MustStrategy.class.getDeclaredField("cutoff");
            mode.setAccessible(true);
            Object of = mode.get(engine);
            int maps = 0;
            int stored = 0;
            for (Field f : mode.getType().getDeclaredFields()) {
                if (f.getName().endsWith("Ends") && Map.class.isAssignableFrom(f.getType())) {
                    f.setAccessible(true);
                    maps++;
                    stored += ((Map<?, ?>) f.get(of)).size();
                }
            }
            if (maps < 2) {
                throw new AssertionError("C6Adapter: reconcile the maps of end graphs, found " + maps);
            }
            return stored;
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("C6Adapter: reconcile MustStrategy.cutoff", e);
        }
    }

    // ---------------------------------------------------------------- the failure record

    /**
     * The failure record in the words of the tests.
     *
     * @param prefix the events of [e] by process, as texts of {@link C5Program}
     * @param after for each of these events {@code declared}, {@code none} or {@code unknown}
     * @param initial the same for the initial segments
     * @param inventory {@code id role index} in the order given
     * @param status {@code failing}, {@code ended} or {@code open}
     * @param payloads the message objects of the sends
     * @param text what is printed
     * @param statistics the iteration, and the counts before it as {@code cut/complete/blocked}
     */
    record View(int version, long process, String failureClass, long ownEvents, String mainPhase, long created,
                long started, List<String> inventory, Map<Long, List<String>> prefix, Map<Long, List<String>> after,
                Map<Long, String> initial, Map<Long, String> status, List<Object> payloads, String mode, String text,
                long maxEvents, String statistics) {}

    static boolean hasRecord(CutoffRun.Result r) {
        return r.failure() != null;
    }

    static View view(CutoffRun.Result r) {
        FailureRecord x = r.failure();
        Map<EventKey, FailureRecord.Event> byKey = new HashMap<>();
        x.processes().forEach(p -> p.trace().events().forEach(e -> byKey.put(e.key(), e)));
        List<String> inventory = new ArrayList<>();
        Map<Long, List<String>> prefix = new TreeMap<>();
        Map<Long, List<String>> after = new TreeMap<>();
        Map<Long, String> initial = new TreeMap<>();
        Map<Long, String> status = new TreeMap<>();
        List<Object> payloads = new ArrayList<>();
        for (FailureRecord.ProcessTrace p : x.processes()) {
            inventory.add(p.id() + " " + p.role() + " " + p.index());
            status.put(p.id(), low(p.trace().status()));
            initial.put(p.id(), low(p.trace().initial().known()));
            List<String> texts = new ArrayList<>();
            List<String> segments = new ArrayList<>();
            for (FailureRecord.Event e : p.trace().events()) {
                texts.add((e.key().equals(new EventKey(p.id(), texts.size())) ? "" : "misplaced ") + text(e, byKey));
                segments.add(low(e.after().known()));
                if (e.label() instanceof MpLabel.Send s) {
                    payloads.add(s.value());
                }
            }
            prefix.put(p.id(), texts);
            after.put(p.id(), segments);
        }
        FailureRecord.Statistics s = x.statistics();
        return new View(x.version(), x.process(), x.failureClass(), x.events(), x.mainPhase().name(), x.created(),
                x.started(), inventory, prefix, after, initial, status, payloads, x.keyMode(),
                String.join("\n", x.lines()), x.options().maxEvents(), s.iteration() + " " + s.cut() + "/"
                + s.complete() + "/" + s.blocked());
    }

    private static String text(FailureRecord.Event e, Map<EventKey, FailureRecord.Event> byKey) {
        if (e.label() instanceof MpLabel.Send s) {
            return C5Program.sendText((int) s.dst().raw() - 2, s.value());
        }
        if (e.label() instanceof MpLabel.Nondet n) {
            return C5Program.choiceText(n.optionCount(), n.chosen());
        }
        if (!(e.label() instanceof MpLabel.Recv r)) {
            return "unexpected label";
        }
        EventKey source = e.source();
        if (source == null) {
            return e.bottom() && !r.blocking() ? C5Program.BOTTOM_TEXT : "unanswered";
        }
        if (e.bottom() || !byKey.containsKey(source)) {
            return "source not in the record";
        }
        long index = byKey.values().stream().filter(o -> o.key().tid() == source.tid()
                && o.key().idx() < source.idx() && o.label() instanceof MpLabel.Send).count();
        return C5Program.readText(r.blocking(), (int) source.tid() - 2, index);
    }

    private static String low(Enum<?> e) {
        return e.name().toLowerCase(Locale.ROOT);
    }
}
