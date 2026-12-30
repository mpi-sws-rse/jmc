package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.strategies.must.C5Program.Kind;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/** The child JVM of {@link C6Jvm}: one case, one result line, then a halt. */
public final class C6Child {
    static final String RESULT = "C6-RESULT";
    /** The beginning of a line that {@link C6Jvm} prints also if the case passes. */
    static final String CASE = "CASE ";
    /** Partial executions that the oracle may look at. */
    private static final int LIMIT = 150_000;

    private C6Child() {}

    /**
     * Runs the case.
     *
     * @param args the name of the case
     */
    public static void main(String[] args) {
        List<String> differences = new ArrayList<>();
        String verdict = "none";
        String note = "";
        long ms = 0;
        try {
            C5Adapter.checkNames();
            C6Case c = C6Cases.byName(args[0]);
            Function<String, C6Oracle.One> single = null;
            C6Oracle.Result oracle = C6Oracle.explore(c.program, c.mode,
                    c.maxEvents < 0 ? Integer.MAX_VALUE : (int) c.maxEvents, LIMIT);
            if (oracle.overflow()) {
                if (c.machine == null) {
                    throw new IllegalStateException("the oracle gave up: " + oracle.gaveUp());
                }
                c.verdicts = verdictOfMachine(c);
                single = C6Oracle.single(c.program, c.mode);
                note = "EXECUTIONS NOT COMPARED with the set of all, only one by one, the oracle gave up at "
                        + oracle.gaveUp() + "; verdict compared with " + c.verdicts + " of the state search: ";
                oracle = null;
            }
            C6Oracle.Result known = oracle;
            Function<String, C6Oracle.One> one = single;
            UnaryOperator<String> statuses = known != null ? known.status()::get : text -> {
                C6Oracle.One found = one.apply(text);
                return found == null ? null : found.statuses();
            };
            CutoffRun.Options options = CutoffRun.Options.defaults().withLimits(30_000, c.iterationMillis, c.drainMillis)
                    .withFailures(List.of(C5Program.Declared.class))
                    .withReportPath("build/test-results/c6/run-" + ProcessHandle.current().pid());
            if (c.maxEvents >= 0) {
                options = C6Adapter.withMaxEvents(options, c.maxEvents);
            }
            long budget = c.maxEvents >= 0 ? c.maxEvents : C6Adapter.defaultMaxEvents();
            C5Recorder[] made = new C5Recorder[1];
            C5Probe.bombAt = c.bombAt;
            C5Probe.mode = c.bomb;
            long start = System.nanoTime();
            CutoffRun.Result r = CutoffRun.run(c.init, options, control -> {
                CutoffEngine engine = C6Adapter.engine(control, c.mode);
                if (c.keep != null) {
                    C6Adapter.keepGraphs(engine, c.keep);
                }
                made[0] = new C5Recorder(control, engine, c.hook, known == null || c.tampered ? null
                        : known.status().keySet(), statuses, budget);
                C5Probe.recorder = made[0];
                C5Probe.active = true;
                return made[0];
            });
            ms = (System.nanoTime() - start) / 1_000_000;
            C5Probe.active = false;
            C5Adapter.checkDebugChecks(c.debug, c.debug && c.prefixChecks);
            verdict = note + text(r.verdict()) + " (" + counts(r) + ") missing " + r.certificate().missing() + " "
                    + r.verdict().detail();
            if (single != null && !c.tampered) {
                oneByOne(single, r, made[0], differences);
            }
            compare(c, known, r, made[0], differences);
            if (args[0].startsWith("loop/bad-lock/")) {
                int seen = made[0].executions.size();
                System.out.println();
                System.out.println(CASE + args[0] + ": verdict=" + text(r.verdict()) + " (" + counts(r)
                        + ") executions compared one by one: " + (single != null ? seen
                        : "0, compared with the set of all: " + seen));
            }
        } catch (Throwable t) {
            t.printStackTrace();
            differences.add("the child threw " + t.getClass().getName());
        }
        String line = String.join("\t", RESULT, clean(verdict), Long.toString(ms),
                clean(String.join(" ;; ", differences)), clean(C5Probe.sites()));
        System.out.println();
        System.out.println(line);
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(differences.isEmpty() ? C5Child.OK : C5Child.WRONG);
    }

    private static String clean(String s) {
        return s.replaceAll("\\s+", " ");
    }

    private static String text(Verdict v) {
        return v.kind() == Verdict.Kind.UNKNOWN ? v.reason().name() : v.kind().name();
    }

    private static String counts(CutoffRun.Result r) {
        return C6Adapter.cut(r) + "/" + r.complete() + "/" + r.blocked();
    }

    private static List<String> failures(Set<Kind> kinds) {
        return kinds.stream().map(k -> k.isUnsafe() ? C5Case.UNSAFE : k.reason).distinct().toList();
    }

    private static List<String> verdictOfMachine(C6Case c) {
        C6Machine.Reach reach = c.machine.reach(c.program.model(), 100_000, 16, 20_000_000);
        if (reach.kinds().isEmpty() && (!reach.finite() || c.hand == null)) {
            throw new IllegalStateException("no verdict without the oracle; the state search: " + reach.gaveUp());
        }
        List<String> allowed = new ArrayList<>(reach.kinds().isEmpty() ? List.of(C5Case.SAFE)
                : failures(reach.kinds()));
        if (!reach.finite()) {
            // The failures found are real, so SAFE is wrong; but the tool may meet one of its limits first.
            allowed.addAll(List.of(C6Adapter.BUDGET, "TIME"));
        }
        return allowed;
    }

    /** What the oracle allows. If something ends the run without SAFE, SAFE is wrong. */
    private static List<String> expected(C6Oracle.Result o) {
        List<String> all = new ArrayList<>(failures(o.kinds()));
        if (o.inconsistent()) {
            all.add(C5Adapter.INCONSISTENT_DECLARATION);
        }
        if (o.exceeded()) {
            all.add(C6Adapter.BUDGET);
        }
        return all.isEmpty() ? List.of(C5Case.SAFE) : all;
    }

    private static void compare(C6Case c, C6Oracle.Result oracle, CutoffRun.Result r, C5Recorder rec,
                                List<String> d) {
        Verdict v = r.verdict();
        List<String> allowed = c.verdicts.isEmpty() ? expected(oracle) : c.verdicts;
        if (!allowed.contains(text(v)) && !(allowed.contains("*") && v.kind() == Verdict.Kind.UNKNOWN)) {
            d.add("verdict " + text(v) + " of " + v.failureClass() + ", expected " + allowed);
        }
        CommunicationModel m = c.program.model();
        if (v.kind() == Verdict.Kind.SAFE && c.hand != null && c.hand.counts(m) != null
                && !counts(r).equals(c.hand.counts(m))) {
            d.add("cut/complete/blocked " + counts(r) + ", by hand " + c.hand.counts(m));
        }
        String stuckByHand = v.kind() == Verdict.Kind.SAFE && c.hand != null ? c.hand.stuck() : null;
        if (stuckByHand != null && !C6Adapter.stuck(r).equals(stuckByHand)) {
            d.add("blocked at receive/assume " + C6Adapter.stuck(r) + ", by hand " + stuckByHand);
        }
        d.addAll(C6Adapter.badNumbers(r));
        List<String> missing = r.certificate().missing();
        if (v.kind() == Verdict.Kind.SAFE && !missing.isEmpty()) {
            d.add("SAFE without " + missing);
        }
        boolean endsAtOnce = C6Adapter.isBudget(v) || text(v).equals(C5Adapter.INCONSISTENT_DECLARATION);
        if (!missing.containsAll(c.missing)
                || endsAtOnce && !missing.containsAll(List.of("itemInProgress", "exhausted"))) {
            d.add("the certificate misses only " + missing);
        }
        if (C6Adapter.hasRecord(r) != (v.kind() == Verdict.Kind.UNSAFE)) {
            d.add("a failure record: " + C6Adapter.hasRecord(r));
        }
        if (!c.tampered) {
            d.addAll(C5Probe.problems());
        }
        if (v.kind() == Verdict.Kind.UNSAFE) {
            if (rec.confirms != 1) {
                d.add("UNSAFE after " + rec.confirms + " confirmations");
            }
            if (C6Adapter.hasRecord(r)) {
                record(c, r, rec, d);
            }
        }
        if (oracle != null && !c.tampered) {
            executions(c, oracle, r, rec, d);
        }
        if (c.bombAt > 0) {
            bomb(c, rec, d);
        }
        c.check.accept(new C6Case.Check(r, rec, d));
    }

    /** Without the set of all executions: each one that was seen is a terminal one of P^c, and a failure is real. */
    private static void oneByOne(Function<String, C6Oracle.One> single, CutoffRun.Result r, C5Recorder rec,
                                 List<String> d) {
        if (Set.copyOf(rec.executions).size() != rec.executions.size()) {
            d.add("an execution was explored twice: " + rec.executions);
        }
        for (String e : rec.executions) {
            int end = e.lastIndexOf(' ');
            C6Oracle.One found = single.apply(e.substring(0, end));
            if (found == null || found.statuses().contains(" ") || !found.statuses().equals(e.substring(end + 1))) {
                d.add("no terminal execution of P^c: " + e + ", by the oracle " + found);
            }
        }
        if (r.verdict().kind() == Verdict.Kind.UNSAFE) {
            C6Oracle.One found = single.apply(rec.failurePrefix);
            realFailure(found == null ? Set.of() : found.failing(), r.verdict(), rec, d);
        }
    }

    /** UNSAFE names a process, a class and a causal prefix; one of the given failures of the oracle must have them. */
    private static void realFailure(Set<String> failing, Verdict v, C5Recorder rec, List<String> d) {
        boolean real = Arrays.stream(Kind.values()).anyMatch(k -> k.isUnsafe()
                && k.thrown.getName().equals(v.failureClass())
                && failing.contains(C6Oracle.failure(v.process() - 2, k, rec.failurePrefix)));
        if (!real || rec.failing != v.process()) {
            d.add("UNSAFE for a failure that no execution has: " + v.process() + " " + v.failureClass() + " "
                    + rec.failurePrefix);
        }
    }

    private static void executions(C6Case c, C6Oracle.Result oracle, CutoffRun.Result r, C5Recorder rec,
                                   List<String> d) {
        Set<String> seen = new HashSet<>(rec.executions);
        if (seen.size() != rec.executions.size()) {
            d.add("an execution was explored twice: " + rec.executions);
        }
        seen.stream().filter(e -> !oracle.terminals().contains(e))
                .forEach(e -> d.add("no terminal execution of P^c: " + e));
        Verdict v = r.verdict();
        if (v.kind() == Verdict.Kind.SAFE) {
            Set<String> lost = new HashSet<>(oracle.terminals());
            lost.removeAll(seen);
            if (!lost.isEmpty()) {
                d.add("SAFE without the executions " + lost);
            }
            if (!counts(r).equals(oracle.counts())) {
                d.add("cut/complete/blocked " + counts(r) + ", by the oracle " + oracle.counts());
            }
            String stuck = C6Oracle.stuck(oracle.terminals());
            if (!C6Adapter.stuck(r).equals(stuck)) {
                d.add("blocked at receive/assume " + C6Adapter.stuck(r) + ", by the oracle " + stuck);
            }
            if (rec.iterations != oracle.terminals().size()) {
                d.add(rec.iterations + " iterations for " + oracle.terminals().size() + " executions");
            }
        }
        if (v.kind() == Verdict.Kind.UNSAFE) {
            realFailure(oracle.failing(), v, rec, d);
        }
    }

    /**
     * The failure record of 4.5 against what the recorder saw outside the engine: the events of [e] only; a declaration
     * only for a segment that was completed in this iteration; <em>ended</em> only if no event is left out.
     */
    private static void record(C6Case c, CutoffRun.Result r, C5Recorder rec, List<String> d) {
        C6Adapter.View x = C6Adapter.view(r);
        int n = c.program.processes().size();
        List<String> inventory = new ArrayList<>();
        for (int p = 0; p < n; p++) {
            inventory.add(C5Program.task(p) + " r" + p + " " + p);
        }
        same(d, "inventory", x.inventory(), inventory);
        same(d, "process", x.process(), r.verdict().process());
        same(d, "class", x.failureClass(), r.verdict().failureClass());
        same(d, "main", x.mainPhase() + " " + x.created() + " " + x.started(), "WAITING " + n + " " + n);
        same(d, "key mode", x.mode(), c.mode.name());
        same(d, "budget", x.maxEvents(), c.maxEvents < 0 ? C6Adapter.defaultMaxEvents() : c.maxEvents);
        same(d, "[e]", C5Program.join(new ArrayList<>(x.prefix().values())), rec.failurePrefix);
        x.prefix().forEach((p, events) -> {
            List<String> made = rec.segmentsAtFailure.getOrDefault(p, List.of());
            List<String> segments = new ArrayList<>();
            for (int i = 0; i <= events.size(); i++) {
                segments.add(i < made.size() ? made.get(i) : "unknown");
            }
            List<String> recorded = new ArrayList<>(List.of(x.initial().get(p)));
            recorded.addAll(x.after().get(p));
            same(d, "segments of " + p, recorded, segments);
            boolean ended = Integer.valueOf(events.size()).equals(rec.endedAtFailure.get(p));
            same(d, "status of " + p, x.status().get(p), p == x.process() ? "failing" : ended ? "ended" : "open");
        });
        same(d, "events of the process", x.ownEvents(), (long) x.prefix().get(x.process()).size());
        if (!x.payloads().stream().allMatch(m -> C5Probe.isOriginal((MpMessage) m))) {
            d.add("the record has a message that the program did not send");
        }
        if (x.version() < 1 || !x.text().contains(x.failureClass())
                || List.of("M[", "State[", "leaf").stream().anyMatch(x.text()::contains)) {
            d.add("the printed record: " + x.text());
        }
        Map<Boolean, List<String>> cut = rec.executions.stream().map(e -> e.substring(e.lastIndexOf(' ') + 1))
                .collect(Collectors.partitioningBy(s -> s.indexOf('#') >= 0));
        long complete = cut.get(false).stream().filter(s -> s.chars().allMatch(k -> k == '.')).count();
        if (!c.tampered) {
            same(d, "statistics", x.statistics(), rec.iterations + " " + cut.get(true).size() + "/" + complete + "/"
                    + (cut.get(false).size() - complete));
        }
    }

    private static void same(List<String> d, String what, Object found, Object expected) {
        if (!found.equals(expected)) {
            d.add("record, " + what + ": " + found + ", expected " + expected);
        }
    }

    private static void bomb(C6Case c, C5Recorder rec, List<String> d) {
        if (C5Probe.bombState == null) {
            d.add("the chosen call was never made: " + c.bombAt);
        } else if (c.bomb == C5Probe.Mode.LOOP) {
            return;
        } else if (rec.stateAtTeardown == null) {
            d.add("no tear-down");
        } else if (!rec.stateAtTeardown.equals(C5Probe.bombState)) {
            d.add("graph, worklist or declarations changed after the latch, at " + C5Probe.bombSite);
        }
    }
}
