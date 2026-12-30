package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** The child JVM of {@link C8Jvm}: one case, one result line, then a halt. */
public final class C8Child {
    static final String RESULT = "C8-RESULT";

    /** For programs that must end by the limit of the time. */
    static final long ITERATION = 2_000;
    static final long DRAIN = 500;

    /** Codes of a verdict and of a refusal. */
    static final Set<Integer> OTHER_CODES = Set.of(0, 1, 10, 20, 30);

    static final String AGENT = "c8.agent";
    /** Printed if code runs that must not: a shutdown hook, or the caller after {@code reportAndHalt}. */
    static final String NOT_HALTED = "C8-NOT-HALTED";
    /** The limit of the whole run in the case {@code jvm/total-limit}. */
    static final long TOTAL = 1_500;

    private C8Child() {}

    /**
     * Runs the case {@code program@model@mode@B}, or one of {@code jvm/*}, {@code damage/*}, {@code bomb/*}, {@code
     * latch/*}. The cases {@code halt/*} have no result line: there the tool ends the JVM.
     *
     * @param args the name of the case
     */
    public static void main(String[] args) {
        List<String> d = new ArrayList<>();
        String shown = "";
        long start = System.nanoTime();
        try {
            shown = switch (args[0].substring(0, args[0].indexOf('/'))) {
                case "jvm" -> jvm(args[0], d);
                case "damage" -> damage(args[0].split("/")[1], d);
                case "bomb" -> bomb(args[0].split("/"), d);
                case "latch" -> latch(args[0].split("/"), d);
                case "halt" -> halt(args[0].split("/"));
                default -> check(args[0], d);
            };
        } catch (Throwable t) {
            t.printStackTrace();
            d.add("the child threw " + t);
        }
        long ms = (System.nanoTime() - start) / 1_000_000;
        System.out.println();
        System.out.println(String.join("\t", RESULT, clean(shown), Long.toString(ms), clean(String.join(" ;; ", d))));
        System.out.flush();
        System.err.flush();
        Runtime.getRuntime().halt(d.isEmpty() ? 0 : 1);
    }

    private static String clean(String s) {
        return s.replaceAll("\\s+", " ");
    }

    private static CutoffRun.Options options(C8Programs.Prog p) {
        boolean time = "TIME".equals(p.instead());
        CutoffRun.Options o = CutoffRun.Options.defaults()
                .withLimits(30_000, time ? ITERATION : 60_000, time ? DRAIN : 10_000)
                .withFailures(List.of(C5Program.Declared.class))
                .withReportPath("build/test-results/c8/run-" + ProcessHandle.current().pid());
        return p.maxEvents() < 0 ? o : C6Adapter.withMaxEvents(o, p.maxEvents());
    }

    private static String check(String name, List<String> d) {
        String[] f = name.split("@");
        CommunicationModel m = CommunicationModel.valueOf(f[1]);
        C8Programs.Prog p = C8Programs.byName(f[0], m);
        int bound = Integer.parseInt(f[3]);
        if (f[0].startsWith("random/")) {
            known(p.oracle().apply(m).processes().size());
        }
        C8Adapter.Out o = C8Adapter.check(p.init().apply(m), bound, C6Oracle.Mode.valueOf(f[2]), options(p));
        System.out.println(o.text());
        C8Oracle.Table t = p.oracle() == null ? null : C8Oracle.table(p.oracle().apply(m), bound);
        compare(p, m, bound, o, t, d);
        text(o, bound, d);
        if (C8Programs.REPORTS.containsKey(f[0])) {
            same(d, "report", report(o), o.kind() == C8Adapter.Kind.INCONSISTENT ? C8Programs.REPORTS.get(f[0]) : "");
        }
        if (C8Programs.FAILURES.containsKey(f[0])) {
            same(d, "failures", o.failures(), C8Programs.FAILURES.get(f[0]).stream().sorted().toList());
        }
        return o.kind() + " " + o.reason() + " t" + o.table() + " " + o.key() + " " + o.sides() + " truncated "
                + o.truncated() + " failures " + o.failures() + " counts " + o.counts() + " keys " + o.keys();
    }

    private static String report(C8Adapter.Out o) {
        return o.sides().isEmpty() ? "" : "table " + o.table() + ", process " + o.process() + " " + o.role() + ", key "
                + o.key() + " " + o.answers() + ", differs in " + o.differences() + ": " + String.join(" / ",
                        o.sides().stream().map(s -> "[" + s.trace() + "] " + s.declared() + ", " + s.end()).toList());
    }

    /** All messages of {@link C5Programs#random}. */
    private static void known(int processes) {
        for (Tid who : C6Machine.env(processes).tids()) {
            for (int n = 0; n < 3; n++) {
                for (List<Tid> via : List.of(new LinkedList<>(List.of(who)), new ArrayList<>(List.of(who)))) {
                    C5Program.M message = C5Program.msg(n, who, via);
                    C8Adapter.KNOWN.put(ValueKey.of(message), message.text());
                }
            }
        }
    }

    private static void compare(C8Programs.Prog p, CommunicationModel m, int bound, C8Adapter.Out o,
                                C8Oracle.Table t, List<String> d) {
        same(d, "bound", o.bound(), bound);
        String instead = p.isInstead(bound) ? p.instead() : null;
        if (C8Programs.REJECTED.equals(instead)) {
            if (o.kind() == C8Adapter.Kind.NONE_FOUND) {
                d.add("nothing found, although the program changed");
            }
        } else if (Boolean.getBoolean(AGENT) && p.expected(m, bound) != C8Adapter.Kind.INCOMPLETE) {
            // Nothing is concluded from a run with an agent; other reasons stay as they are.
            same(d, "outcome with an agent", o.kind() + " " + o.reason(), "INCOMPLETE ISOLATION_RUN");
        } else if (!C8Programs.ANY.equals(instead)) {
            same(d, "outcome, with the reason " + o.reason(), o.kind(), p.expected(m, bound));
            if (instead != null) {
                same(d, "reason", o.reason(), instead);
            }
            if (instead != null && p.cut() != null) {
                same(d, "truncated", o.truncated(), p.cut());
            }
        }
        if (instead != null && C8Programs.BEFORE_DRIFT.containsKey(p.name())) {
            same(d, "compared before the DRIFT", o.counts() + " " + o.keys(), C8Programs.BEFORE_DRIFT.get(p.name()));
            same(d, "failures before the DRIFT", o.failures(), List.of());
        }
        if ((o.kind() == C8Adapter.Kind.INCONSISTENT) != (o.sides().size() == 2)) {
            d.add("a report with the outcome " + o.kind() + ": " + o.sides());
        }
        if (o.sides().size() == 2) {
            sides(o, d);
            printed(o, d);
            String executions = C8Programs.executions(p.name(), bound);
            if (executions != null) {
                same(d, "executions of the report", o.sides().get(0).execution() + " " + o.sides().get(1).execution(),
                        executions);
            }
            C8Programs.Ending ending = ending(o);
            if (C8Programs.ENDINGS.containsKey(p.name()) || t != null) {
                same(d, "ending", ending, C8Programs.ENDINGS.getOrDefault(p.name(),
                        C8Programs.Ending.OTHER_TRACE));
            }
        }
        if (t == null) {
            return;
        }
        if (!t.failures().containsAll(o.failures())) {
            d.add("failures " + o.failures() + ", possible are " + t.failures());
        }
        if (o.kind() == C8Adapter.Kind.INCONSISTENT && !p.isRandom()) {
            List<String> listed = C8Programs.reported(p.name());
            if (listed == null && !t.failures().isEmpty()) {
                d.add("no failures by hand for this program, possible are " + t.failures());
            } else {
                same(d, "failures with a report", o.seen(), listed == null ? List.of() : listed);
            }
        }
        if (o.kind() == C8Adapter.Kind.INCONSISTENT && t.pairs().stream().noneMatch(x -> x.isFor(o))) {
            d.add("the report is none of " + C8Oracle.texts(t.pairs()));
        }
        if (o.kind() == C8Adapter.Kind.NONE_FOUND) {
            same(d, "failures", o.failures(), List.copyOf(t.failures()));
            same(d, "failures by execution", o.seen(), t.seen());
            same(d, "complete/blocked/held", o.counts(), t.counts());
            same(d, "keys", o.keys(), t.keys());
            same(d, "missing", o.missing(), List.of());
            same(d, "truncated", o.truncated(), List.of());
        }
    }

    /** What holds for every report: the role, the numbers of the executions, the metadata, and the failed entries. */
    private static void sides(C8Adapter.Out o, List<String> d) {
        same(d, "role", o.role(), "r" + (o.process() - 2));
        C8Adapter.Side a = o.sides().get(0);
        C8Adapter.Side b = o.sides().get(1);
        boolean prefix = (b.trace() + " ").startsWith(a.trace().isEmpty() ? "" : a.trace() + " ");
        if (a.execution() < 1 || a.execution() > b.execution() || a.execution() == b.execution() && !prefix) {
            d.add("executions " + a.execution() + " and " + b.execution() + " of " + o.sides());
        }
        for (C8Adapter.Side s : o.sides()) {
            boolean failed = s.end().equals(C8Oracle.FAILED);
            // In the graph the segment of a failure stays unknown (4.6); the text does not fix the trace of a report.
            if (!s.last().equals(s.declared()) && !(failed && s.last().equals("unknown"))) {
                d.add("the trace of the report and its entry have different declarations: " + s);
            }
            int events = s.trace().isEmpty() ? 0 : s.trace().split(" ").length;
            if (failed && o.failures().stream().noneMatch(f -> f.startsWith(o.process() + " ")
                    && f.endsWith(" " + events))) {
                d.add("the failure of the report is not listed: " + s + ", " + o.failures());
            }
        }
    }

    /** The last sentence of the report; it must fit the data of the report as well. */
    private static C8Programs.Ending ending(C8Adapter.Out o) {
        List<String> all = o.text().lines().filter(l -> l.startsWith("  two compared entries differ")).toList();
        if (all.size() != 1) {
            throw new IllegalStateException("sentences: " + all);
        }
        String s = all.get(0);
        boolean violation = s.startsWith("  two compared entries differ. If (A-det), ")
                && s.contains("(E)") && s.contains("(Lemma U) hold, this is a violation of (O-D)");
        boolean same = s.startsWith("  two compared entries differ after the same answers")
                && s.contains("This cannot be a violation of (O-D)");
        boolean start = same && s.contains("from the start of the process, and no declared state is in their key");
        if (violation == same || same != o.same() || start != (same && o.key().startsWith("start "))) {
            throw new IllegalStateException("the sentence does not fit the report " + o.key() + " " + o.same() + ": "
                    + s);
        }
        return start ? C8Programs.Ending.SAME_WITHOUT_STATE : same ? C8Programs.Ending.SAME
                : C8Programs.Ending.OTHER_TRACE;
    }

    /**
     * 4.6: the key, both entries and both traces are printed. The values are numbered, so the numbers in the text must
     * be equal exactly where the values are; and the two entries of the text must differ.
     */
    private static void printed(C8Adapter.Out o, List<String> d) {
        List<String> lines = o.text().lines().map(String::strip).toList();
        List<String> report = lines.stream().filter(l -> l.matches("(key|first|second|segment): ?.*|\\d+\\.\\d+ .*"))
                .toList();
        List<String> numbers = Pattern.compile("\\bv\\d+\\b").matcher(String.join(" ", report)).results()
                .map(MatchResult::group).toList();
        if (numbers.size() != o.printed().size()) {
            d.add(numbers.size() + " values in the text, " + o.printed().size() + " in the report: " + report);
            return;
        }
        for (int i = 0; i < numbers.size(); i++) {
            for (int j = 0; j < i; j++) {
                if (numbers.get(i).equals(numbers.get(j)) != o.printed().get(i).equals(o.printed().get(j))) {
                    d.add("the values " + j + " and " + i + " of the text are numbered wrongly: " + report);
                    return;
                }
            }
        }
        List<String> entries = report.stream().filter(l -> l.startsWith("segment:")).toList();
        List<String> numbered = report.stream().filter(l -> l.matches("(first|second): .*"))
                .map(l -> l.replaceAll(".*\\bexecution=(\\d+).*", "$1")).toList();
        same(d, "executions in the text", numbered, o.sides().stream().map(x -> "" + x.execution()).toList());
        long events = o.sides().stream().mapToLong(s -> s.values().size()).sum();
        if (entries.size() != 2 || entries.get(0).equals(entries.get(1))) {
            d.add("the two entries are not two different lines: " + entries);
        }
        same(d, "events in the text", report.stream().filter(l -> Character.isDigit(l.charAt(0))).count(), events);
    }

    /** 4.6 and both reviews: what the outcomes rest on is printed with each of them, before the result line. */
    private static void assumptions(C8Adapter.Out o, List<String> d) {
        List<String> lines = o.text().lines().toList();
        List<String> all = C8Adapter.assumptions();
        int from = lines.size() - 1 - all.size();
        if (from < 0 || !lines.subList(from, lines.size() - 1).equals(all)
                || !lines.get(lines.size() - 1).startsWith("DECLARATION-CHECK outcome=" + o.kind() + " ")) {
            d.add("the assumptions are not before the result line");
        }
        String text = String.join(" ", all);
        // Code of a finally block is before the action err (DESIGN-A.md 7), so its checkpoint is allowed; a class without
        // value equality need not break A-det; two entries with the same answers are no violation of O-D, which relates
        // two traces with one declared state (T0.md 1.3).
        for (String sentence : List.of(
                "(E) No checkpoint comes after a failure, that is, a throwable that leaves the body of the process, or "
                        + "after a failed assume. A checkpoint before it is allowed, also in a finally or catch block. "
                        + "Cleanup code that runs while JMC unwinds a process is not meant.",
                "A message or state of a class without value equality can break this.",
                "(Q) The values of a choice are distinct modulo (O-val): the answer of a choice is its index.",
                "A difference needs no finished search. After two different traces of answers it is a violation of "
                        + "(O-D) if (A-det) to (Lemma U) hold; after the same answers it shows that one of these does "
                        + "not hold.",
                "(O-D) is examined, not established, and it is not assumed: the last declared state of a segment, with "
                        + "the identity of the process and its later answers, determines all the process does from the "
                        + "end of that segment on.")) {
            if (!text.contains(sentence)) {
                d.add("not in the assumptions: " + sentence);
            }
        }
        // O-D is not assumed; a choice answers with its index; each process is bounded at once; what is not compared.
        for (String part : List.of("(O-D)[^.]*not assumed", "Every process is bounded at once",
                "(?i)guards, successor sets[^.]*not compared")) {
            if (!Pattern.compile(part.replace("(O-D)", "\\(O-D\\)")).matcher(text).find()) {
                d.add("not in the assumptions: " + part);
            }
        }
    }

    private static void same(List<String> d, String what, Object found, Object expected) {
        if (!found.equals(expected)) {
            d.add(what + ": " + found + ", expected " + expected);
        }
    }

    /** The sentences fixed by 4.6, and the words that must not be there. */
    private static void text(C8Adapter.Out o, int bound, List<String> d) {
        assumptions(o, d);
        String t = clean(o.text());
        // What the outcomes rest on speaks of a completed search and does not say that there was one.
        String claims = t.replace(clean(String.join(" ", C8Adapter.assumptions())), "");
        if (o.kind() == C8Adapter.Kind.NONE_FOUND) {
            if (!t.contains("No compared-entry inconsistency was found in the completed search with at most " + bound
                    + " events per process. Coverage assumes the stated enumeration and engine obligations. This does "
                    + "not establish O-D or safety.")) {
                d.add("the sentence of NONE_FOUND is not in: " + t);
            }
        } else if (Pattern.compile("(?i)no compared-entry|no inconsistency|completed search").matcher(claims).find()) {
            d.add("the text claims a finished search: " + t);
        }
        boolean incomplete = o.kind() == C8Adapter.Kind.INCOMPLETE;
        if (incomplete != t.contains("check incomplete: ") || incomplete != t.contains("check incomplete: "
                + o.reason())) {
            d.add("incomplete in the text: " + t);
        }
        if (o.failures().isEmpty() == t.contains("failures were seen; this check gives no verdict on safety")) {
            d.add("failures in the text: " + t);
        }
        // A failure of the check and a SAFE cutoff run of one program exclude each other if all assumptions hold.
        if (o.failures().isEmpty() == t.contains("if a cutoff run of the same program finds it safe, one of the two "
                + "runs shows a violated assumption, (O-D) or another one, or a defect of the tool: report it")) {
            d.add("the advice on a failure beside a cutoff run that finds none: " + t);
        }
        if (Pattern.compile("\\b(SAFE|UNSAFE|UNKNOWN)\\b").matcher(t).find()) {
            d.add("a word of a verdict in the text: " + t);
        }
        if (List.of("M[", "State[", "leaf").stream().anyMatch(t::contains)) {
            d.add("a message or a state in the text: " + t);
        }
    }

    // ---------------------------------------------------------------- a normal run and a check in one JVM

    private static String jvm(String name, List<String> d) throws Exception {
        String[] f = name.split("/");
        String program = f.length > 2 ? f[2] + "/" + f[3] : "table/ack-mod-2";
        CutoffRun.Options o = options(C8Programs.ALL.get(program));
        switch (f[1]) {
            case "run-then-check" -> {
                String first = normal(program);
                refused(d, () -> CutoffRun.checkDeclarations(() -> { }, o, 1));
                return first;
            }
            case "check-then-run" -> {
                String first = checked(program);
                refused(d, () -> CutoffRun.run(() -> { }, o));
                return first;
            }
            case "bad-bound-then-run" -> {
                for (int b : new int[] {0, -1}) {
                    try {
                        CutoffRun.checkDeclarations(() -> { }, o, b);
                        d.add("the bound " + b + " was accepted");
                    } catch (IllegalArgumentException e) {
                        // as the Javadoc says
                    }
                }
                return normal(program);
            }
            case "unknown-of-an-ended-process", "nothing-changed" -> {
                // Q has ended without an event; its initial segment is complete and has no declaration.
                boolean damage = f[1].startsWith("unknown");
                C8Programs.Prog p = C8Programs.ALL.get("table/row7");
                C8Adapter.Out out = C8Adapter.check(p.init().apply(CommunicationModel.ASYN), 1, o,
                        new C8Adapter.Around() {
                            @Override
                            public void before(String method, CutoffEngine real, RunControl control) {
                                if (damage && method.equals("nextTask")) {
                                    C5Adapter.forgetInitial(C5Adapter.graph(real), 3);
                                }
                            }
                        });
                same(d, "outcome", out.kind() + " " + out.reason(), damage ? "INCOMPLETE ENGINE" : "INCONSISTENT ");
                return out.kind() + " " + out.reason() + " " + out.text();
            }
            case "total-limit" -> {
                // 2 to the power of 24 executions, each of them short.
                C5Program many = new C5Program("many", CommunicationModel.ASYN, List.of(CHOICES, CHOICES));
                C8Adapter.Out out = C8Adapter.check(many.init(), 12, C6Oracle.Mode.DECLARED,
                        o.withLimits(30_000, 60_000, DRAIN).withTotal(TOTAL));
                same(d, "outcome", out.kind() + " " + out.reason(), "INCOMPLETE TIME");
                text(out, 12, d);
                return out.kind() + " " + out.reason() + " " + out.text();
            }
            case "same" -> {
                // CutoffRun has one run per JVM; so each run has its own copies of all classes.
                String before = isolated("normal", program);
                String check = isolated("checked", program);
                String after = isolated("normal", program);
                same(d, "the run after the check", after, before);
                return before + " | " + check + " | " + after;
            }
            default -> throw new IllegalArgumentException(name);
        }
    }

    private static final C5Program.Behaviour CHOICES = (env, got) -> got.size() < 12 ? new C5Program.Choose(2)
            : new C5Program.End();

    // ---------------------------------------------------------------- damaged data (4.6, step 5)

    /**
     * p sends and fails; q ends at once; r chooses. After the failure is published, and before the next selection, the
     * engine forgets what a process declared before its first event. Only the last segment of p may be unknown: that is
     * the one after the send, or the first one if p has no event.
     */
    private static String damage(String what, List<String> d) {
        boolean atStart = what.equals("failed-at-the-start");
        C5Program.Behaviour p = (env, got) -> got.isEmpty() && !atStart ? new C5Program.Send(1, C5Program.msg(1))
                : new C5Program.Fail(C5Program.Kind.ASSERT);
        C5Program program = new C5Program(what, CommunicationModel.ASYN, List.of(p, C5Programs.seq(),
                C5Programs.seq(C5Programs.choose(2))));
        long forget = switch (what) {
            case "nothing", "open-segment" -> 0;
            case "failed-later", "failed-at-the-start" -> 2;
            case "ended-while-another-failed" -> 3;
            default -> throw new IllegalArgumentException(what);
        };
        boolean open = what.equals("open-segment");
        boolean[] did = new boolean[2];
        C8Adapter.Out o = C8Adapter.check(program.init(), 3, options(C8Programs.ALL.get("table/row10")),
                new C8Adapter.Around() {
                    @Override
                    public void before(String method, CutoffEngine real, RunControl control) {
                        if (method.equals("nextTask") && did[0] && forget > 0) {
                            C5Adapter.forgetInitial(C5Adapter.graph(real), forget);
                            did[1] = true;
                        }
                    }

                    @Override
                    public void after(String method, CutoffEngine real, RunControl control) {
                        did[0] |= method.equals("failed");
                        // A segment of q is still open at the end of the execution, though q has ended.
                        if (open && did[0] && !did[1] && method.equals("nextTask")) {
                            C8Adapter.leaveOpen(control, 3);
                            did[1] = true;
                        }
                    }
                });
        if (!did[0] || (forget > 0 || open) && !did[1]) {
            d.add("nothing was damaged after the failure");
        }
        boolean exempt = forget == 0 && !open || atStart;
        same(d, "outcome", o.kind() + " " + o.reason(), exempt ? "NONE_FOUND " : "INCOMPLETE ENGINE");
        // Before the damage the failure was published, once in the first execution; r gives two executions. A damage
        // that is noticed only when the second execution fails is too late: the first one was accepted.
        same(d, "failures", o.seen(), List.of("2 " + AssertionError.class.getName() + " " + (atStart ? 0 : 1) + " x"
                + (exempt ? 2 : 1)));
        text(o, 3, d);
        return o.kind() + " " + o.reason() + " " + o.seen() + " " + o.text();
    }

    // ---------------------------------------------------------------- code of the program that misbehaves

    /** {@code bomb/<consistent|mod2>/<mode>/<number of the call, 0 for none>}. */
    private static String bomb(String[] f, List<String> d) {
        boolean mod2 = f[1].equals("mod2");
        C8Bomb.mode = C5Probe.Mode.valueOf(f[2]);
        C8Bomb.at = Integer.parseInt(f[3]);
        CutoffRun.Options o = options(C8Programs.ALL.get("table/row10"));
        if (C8Bomb.mode == C5Probe.Mode.LOOP) {
            o = o.withLimits(30_000, ITERATION, DRAIN);
        }
        C8Adapter.Out out = C8Adapter.check(C8Bomb.program(CommunicationModel.ASYN, mod2), 4, o, (RunControl c) -> {
            C8Bomb.control = c;
        });
        String calls = C8Bomb.calls();
        d.addAll(C8Bomb.problems());
        same(d, "outcome", out.kind() + " " + out.reason(), C8Bomb.at == 0
                ? mod2 ? "INCONSISTENT " : "NONE_FOUND " : "INCOMPLETE " + switch (C8Bomb.mode) {
                    case THROW, CALL -> "EVALUATION";
                    case LOOP -> "TIME";
                    case LATCH -> "REFUSED";
                });
        if (C8Bomb.onTable) {
            // A segment is complete when it is compared.
            same(d, "truncated", out.truncated(), List.of());
        }
        text(out, 4, d);
        return calls + " " + out.kind() + " " + out.reason();
    }

    // ---------------------------------------------------------------- a latch between two steps

    /**
     * {@code latch/<group>/<program>/<before|after>/<k>/<expected>}: with B = 2 a verdict is latched before or after
     * the k-th call of the engine; k = 0: never, and the calls are numbered. By 4.6 and 4.8 the first latch stays.
     */
    private static String latch(String[] f, List<String> d) {
        C8Programs.Prog p = C8Programs.ALL.get(f[1] + "/" + f[2]);
        int at = Integer.parseInt(f[4]);
        int[] n = new int[4];
        List<String> published = new ArrayList<>();
        C8Adapter.Out o = C8Adapter.check(p.init().apply(CommunicationModel.ASYN), 2, options(p),
                new C8Adapter.Around() {
                    @Override
                    public void before(String method, CutoffEngine real, RunControl control) {
                        n[0]++;
                        n[1] = method.equals("nextTask") ? n[0] : n[1];
                        act("before", method, control);
                        if (method.equals("failed")) {
                            published.add("failed");
                        }
                    }

                    @Override
                    public void after(String method, CutoffEngine real, RunControl control) {
                        n[2] = n[2] == 0 && control.latched() ? n[0] : n[2];
                        act("after", method, control);
                    }

                    private void act(String when, String method, RunControl control) {
                        if (n[0] == at && when.equals(f[3])) {
                            n[3]++;
                            control.refuse("latched by a test " + when + " " + method);
                            published.add("latch " + when + " " + method);
                        }
                    }
                });
        if (at > 0 && n[3] == 0) {
            d.add("the call " + at + " was not made, only " + n[0]);
        }
        String found = o.kind() + " " + o.reason();
        String clean = p.expected(CommunicationModel.ASYN, 2) + " ";
        boolean ok = switch (f[5]) {
            case "clean" -> found.equals(clean);
            case "latched" -> found.equals("INCOMPLETE REFUSED");
            default -> found.equals(clean) || found.equals("INCOMPLETE REFUSED");
        };
        if (!ok) {
            d.add("outcome " + found + ", expected " + f[5] + ", " + published);
        }
        // Step 3: nothing is published if something was latched between the confirmation and the publication.
        if (published.size() > 0 && published.get(0).equals("latch after confirmFailure")) {
            same(d, "failures published after a latch", o.failures(), List.of());
            same(d, "calls after the latch", published, List.of("latch after confirmFailure"));
        }
        // A segment begins when the process is resumed, and at a selection the segments before it are complete.
        if (n[3] > 0 && published.stream().anyMatch(x -> x.matches("latch (before|after) nextTask"))) {
            same(d, "truncated at a selection", o.truncated(), List.of());
        }
        text(o, 2, d);
        return "calls=" + n[0] + " next=" + n[1] + " decided=" + n[2] + " " + found + " " + published + " "
                + o.seen() + " truncated " + o.truncated();
    }

    // ---------------------------------------------------------------- reportAndHalt

    /** {@code halt/<check|run>/<group>/<program>/<B>}. */
    private static String halt(String[] f) {
        C8Programs.Prog p = C8Programs.ALL.get(f[2] + "/" + f[3]);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            System.out.println(NOT_HALTED + " a hook");
            System.out.flush();
        }));
        Runnable init = p.init().apply(CommunicationModel.ASYN);
        if (f[1].equals("run")) {
            C8Adapter.runAndHalt(init, options(p));
        } else {
            C8Adapter.checkAndHalt(init, Integer.parseInt(f[4]), options(p));
        }
        return NOT_HALTED;
    }

    private static void refused(List<String> d, Runnable second) {
        try {
            second.run();
            d.add("a second run in one JVM was accepted");
        } catch (IllegalStateException e) {
            // an exception and no result (DESIGN-A.md 6)
        }
    }

    private static String isolated(String method, String program) throws Exception {
        List<URL> urls = new ArrayList<>();
        for (String s : System.getProperty("java.class.path").split(File.pathSeparator)) {
            urls.add(new File(s).toURI().toURL());
        }
        ClassLoader before = Thread.currentThread().getContextClassLoader();
        URLClassLoader own = new URLClassLoader(urls.toArray(new URL[0]), ClassLoader.getPlatformClassLoader());
        Thread.currentThread().setContextClassLoader(own);
        try {
            Class<?> c = own.loadClass(C8Child.class.getName());
            if (c == C8Child.class) {
                throw new IllegalStateException("not isolated");
            }
            return (String) c.getMethod(method, String.class).invoke(null, program);
        } finally {
            Thread.currentThread().setContextClassLoader(before);
        }
    }

    /**
     * A normal cutoff run of the program.
     *
     * @param program its name
     * @return the verdict, the counts, and all executions explored
     */
    public static String normal(String program) {
        C8Programs.Prog p = C8Programs.ALL.get(program);
        C5Program q = p.oracle().apply(CommunicationModel.ASYN);
        C6Oracle.Result oracle = C6Oracle.explore(q, C6Oracle.Mode.DECLARED, Integer.MAX_VALUE, 100_000);
        C5Recorder[] made = new C5Recorder[1];
        CutoffRun.Result r = CutoffRun.run(q.init(), options(p), control -> {
            made[0] = new C5Recorder(control, C6Adapter.engine(control, C6Oracle.Mode.DECLARED), C5Recorder.NO_HOOK,
                    oracle.status().keySet(), oracle.status()::get, C6Adapter.defaultMaxEvents());
            return made[0];
        });
        return r.verdict().kind() + " " + C6Adapter.cut(r) + "/" + r.complete() + "/" + r.blocked() + " iterations "
                + made[0].iterations + " " + new TreeSet<>(made[0].executions);
    }

    /**
     * A check of the program, with 5 events.
     *
     * @param program its name
     * @return the outcome
     */
    public static String checked(String program) {
        C8Programs.Prog p = C8Programs.ALL.get(program);
        return C8Adapter.check(p.init().apply(CommunicationModel.ASYN), 5, C6Oracle.Mode.DECLARED, options(p)).kind()
                .name();
    }
}
