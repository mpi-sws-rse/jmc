package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.checker.OneCheck;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.must.PathSolver;

import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Decides the obligations of theorem TS-a for a program, a number {@code K} of steps and templates: the start is in a
 * template, and for each template and each distribution of {@code K} steps to the processes, every execution of {@code
 * K} steps from an instance ends in a template, and no shorter one that cannot go on has a failed assertion.
 *
 * <p>If all hold ({@link Answer#PROVED_UNDER_THE_ASSUMPTIONS}), no execution of the program has a failed assertion,
 * under the communication model {@code asyn}, with mathematical integers, and under the assumptions of {@link
 * StateMachine}, which the text of the answer names. Deadlocks are not reported. Every other answer says nothing about
 * the program. Runs use the strategy {@code must} and its solver, one after the other, in this JVM; no other check may
 * run at the same time.
 */
public final class ObligationRunner {

    /** A template with a budget: one obligation program. */
    record Obligation(int template, List<Integer> budget) {}

    /** Whether a runner of this JVM is in {@link #run}. */
    private static final AtomicBoolean RUNNING = new AtomicBoolean();
    private static final String ALREADY = "this JVM already runs a check, and JMC runs one at a time";
    /** The checker needs a limit; this one, which is not reached in practice, stands for none. */
    private static final int NO_LIMIT = 1 << 30;

    private final StateMachineProgram program;
    private final int steps;
    private final List<Template> templates;
    private int iterationLimit = NO_LIMIT;
    private Duration timeLimit;
    private String reportPath = "build/test-results/jmc-obligations";

    /** Test seam: the listener call, from 0, that is neither counted nor checked, in each run; -1 for none. */
    int skipListenerCall = -1;
    /** Test seam: whether {@link CodeScan} looks at the code before the runs. */
    boolean scanCode = true;
    /** Test seam: the bound on the entries of {@link Transitions}. */
    int tableLimit = Transitions.LIMIT;
    /** Test seam: makes the solver of the layer, once for each {@link #run()}. */
    Supplier<PathSolver> newSolver = () -> new PathSolver(JmcRefusal::ownThread);
    /** Test seam: gets the strategy of each run before its check. */
    Consumer<MustStrategy> onStrategy = s -> { };

    /**
     * A runner.
     *
     * @param program the program
     * @param steps the number {@code K} of steps, at least 1
     * @param templates the templates, with different names
     */
    public ObligationRunner(StateMachineProgram program, int steps, List<Template> templates) {
        this.program = Objects.requireNonNull(program, "program");
        this.steps = steps;
        this.templates = List.copyOf(templates);
        if (steps < 1) {
            throw new IllegalArgumentException("the number of steps must be at least 1, not " + steps);
        }
        if (this.templates.stream().map(Template::name).distinct().count() < this.templates.size()) {
            throw new IllegalArgumentException("two templates have the same name");
        }
    }

    /**
     * Limits the executions of each run. If a run reaches the limit, its answer is {@link Answer#UNKNOWN}, also if the
     * last execution was the last one there is.
     *
     * @param limit the number of executions; 0 for no limit
     * @return this runner
     */
    public ObligationRunner iterationLimit(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("negative limit " + limit);
        }
        iterationLimit = limit == 0 ? NO_LIMIT : limit;
        return this;
    }

    /**
     * Limits the time of each run. It is looked at between executions.
     *
     * @param limit the time; {@code null} for no limit
     * @return this runner
     */
    public ObligationRunner timeLimit(Duration limit) {
        timeLimit = limit;
        return this;
    }

    /**
     * Sets the directory of the checker's files. It must be absent, empty, or made by JMC; its files are deleted.
     *
     * @param path the directory
     * @return this runner
     */
    public ObligationRunner reportPath(String path) {
        reportPath = Objects.requireNonNull(path, "path");
        return this;
    }

    /**
     * Decides all obligations, also after one that fails. No other check of this JVM can begin before it returns, also
     * not between two of its own. It waits a while for the end of another check that still runs.
     *
     * @return the answers
     * @throws IllegalStateException if this JVM runs a check or another runner; JMC runs one at a time. If the program
     *     of a check calls this, that check is refused too, or, for a caller that is no process, notes a limit
     */
    public Report run() {
        // Another runner is refused at once: while it waited, the check would take its thread for one of the program. A
        // process of a program goes on to hold(), which refuses it too and records that for the running check.
        boolean process = Thread.currentThread() instanceof MpThread;
        if (!process && !RUNNING.compareAndSet(false, true)) {
            // As OneCheck does for a check: the caller can be a thread of the program that runs. A note made between
            // two obligations is lost, since the next check deletes it; no program runs then.
            CheckLimits.note("the thread \"" + Thread.currentThread().getName() + "\" tried to run obligations during"
                    + " this check; if the program of this check has started that thread, what the thread does in the"
                    + " program is not covered");
            throw new IllegalStateException(ALREADY);
        }
        try (OneCheck.Hold hold = OneCheck.hold()) {
            if (JmcRefusal.inACheck()) {
                throw new IllegalStateException(ALREADY);
            }
            return runAll(hold);
        } catch (JmcCheckerException e) {
            throw new IllegalStateException(ALREADY + ": " + e.getMessage(), e);
        } finally {
            if (!process) {
                RUNNING.set(false);
            }
        }
    }

    private Report runAll(OneCheck.Hold hold) {
        List<Obligation> all = obligations();
        Shapes shapes = new Shapes();
        Transitions transitions = new Transitions(tableLimit);
        String outside = refusal(shapes);
        CodeScan scan = outside != null ? null : new CodeScan(
                program.processes().stream().map(StateMachineProgram.Process::machine).toList(),
                templates.stream().flatMap(Exploration.Start::names).collect(Collectors.toSet()), scanCode);
        String refused = scan == null ? outside : scanCode ? scan.refusal() : null;
        if (refused != null) {
            return report(all, new Report.Initial(Answer.UNSUPPORTED, null, refused),
                    all.stream().map(o -> notRun(o, Answer.UNSUPPORTED, refused)).toList());
        }
        Report.Initial initial = initial();
        List<Result> results = new ArrayList<>();
        PathSolver solver;
        try {
            solver = newSolver.get();
        } catch (RuntimeException | Error e) {
            String why = "the path solver did not start: " + e;
            return report(all, initial, all.stream().map(o -> notRun(o, Answer.UNKNOWN, why)).toList());
        }
        try (solver) {
            for (int i = 0; i < templates.size(); i++) {
                Exploration.Start start = new Exploration.Start(templates.get(i));
                Result without = solvable(start, solver);
                for (Obligation o : all) {
                    if (o.template() == i) {
                        results.add(without != null ? notRun(o, without.answer(), without.reason())
                                : decide(o, start, shapes, transitions, solver, scan, hold));
                    }
                }
            }
        }
        return report(all, initial, results);
    }

    /** Runs one obligation, if this JVM can still run the classes of the program. */
    private Result decide(Obligation o, Exploration.Start start, Shapes shapes, Transitions transitions,
                          PathSolver solver, CodeScan scan, OneCheck.Hold hold) {
        String unusable = ClassState.unusable(scan.initialisers());
        if (unusable != null) {
            return notRun(o, Answer.UNSUPPORTED, unusable);
        }
        Exploration run = new Exploration(program, steps, templates, start, o.budget(), shapes, transitions, solver,
                skipListenerCall);
        Result r = run.run(iterationLimit, timeLimit, reportPath, onStrategy, hold);
        if (run.mayHaveFailed() != null) {
            ClassState.failedIn(scan.initialisers(), run.mayHaveFailed());
        }
        String off = r.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS && scanCode ? scan.assertionsOff() : null;
        return off == null ? r : new Result(r.template(), r.budget(), Answer.UNSUPPORTED, off, null, true, r.lengths());
    }

    /** All pairs of a template and a budget, once each. */
    private List<Obligation> obligations() {
        List<List<Integer>> budgets = new ArrayList<>();
        budgets(steps, program.processes().size(), new ArrayList<>(), budgets);
        List<Obligation> all = new ArrayList<>();
        for (int i = 0; i < templates.size(); i++) {
            for (List<Integer> b : budgets) {
                all.add(new Obligation(i, b));
            }
        }
        return Collections.unmodifiableList(all);
    }

    /** The distributions of {@code left} steps to {@code processes} processes, the largest first. */
    static void budgets(int left, int processes, List<Integer> before, List<List<Integer>> out) {
        if (processes == 1) {
            List<Integer> b = new ArrayList<>(before);
            b.add(left);
            out.add(List.copyOf(b));
            return;
        }
        for (int n = left; n >= 0; n--) {
            before.add(n);
            budgets(left - n, processes - 1, before, out);
            before.remove(before.size() - 1);
        }
    }

    /** Why the program or a template is outside the fragment, or {@code null}. */
    private String refusal(Shapes shapes) {
        Set<String> names = new HashSet<>();
        for (StateMachineProgram.Process p : program.processes()) {
            names.add(p.name());
            if (!p.initial().data().stream().allMatch(a -> a.isConstant())) {
                return "the initial state " + p.initial() + " of process " + p.name() + " has a variable";
            }
            shapes.state(p.name(), p.initial());
        }
        for (Template t : templates) {
            String why = refusal(t, names, shapes);
            if (why != null) {
                return "template " + t.name() + " is refused: " + why;
            }
        }
        return null;
    }

    private static String refusal(Template t, Set<String> names, Shapes shapes) {
        if (!t.states().keySet().equals(names)) {
            return "it has states of " + t.states().keySet() + ", the processes are " + names;
        }
        for (Map.Entry<String, State> e : t.states().entrySet()) {
            String why = e.getValue().isError() ? "process " + e.getKey() + " is in the state err"
                    : shapes.state(e.getKey(), e.getValue());
            if (why != null) {
                return why;
            }
        }
        for (InFlight m : t.pending()) {
            String why = names.contains(m.to()) ? shapes.value(m.value())
                    : "the message " + m + " is for no process";
            if (why != null) {
                return why;
            }
        }
        Set<String> loose = new TreeSet<>(t.parameters());
        loose.removeAll(t.anchored());
        return loose.isEmpty() ? null : "the parameters " + loose + " are no whole component of a state or message";
    }

    /** (O1): the start, without messages in flight, is an instance of a template. */
    private Report.Initial initial() {
        Map<String, State> states = new LinkedHashMap<>();
        program.processes().forEach(p -> states.put(p.name(), p.initial()));
        for (Template t : templates) {
            for (SymBool c : Matcher.conditions(states, List.of(), t)) {
                if (!c.isConstant()) {
                    return new Report.Initial(Answer.INTERNAL_ERROR, null, "the condition " + c + " is not constant");
                }
                if (c.constantValue()) {
                    return new Report.Initial(Answer.PROVED_UNDER_THE_ASSUMPTIONS, t.name(), null);
                }
            }
        }
        return new Report.Initial(Answer.FAILED, null, "the start " + states + " with nothing in flight is in no"
                + " template");
    }

    /** {@code null} if the constraint of a template has a solution, else the answer for all its obligations. */
    private static Result solvable(Exploration.Start start, PathSolver solver) {
        PathSolver.Answer base;
        String why;
        try {
            solver.reset(start.constraint(), List.of());
            base = solver.sat();
            why = solver.unknownReason();
        } catch (RuntimeException | Error e) {
            base = PathSolver.Answer.UNKNOWN;
            why = String.valueOf(e);
        }
        return switch (base) {
            case SAT -> null;
            case UNSAT -> notRun(start.name(), List.of(), Answer.EMPTY_TEMPLATE, "the constraint "
                    + start.original().constraint() + " has no solution, nothing was checked");
            case UNKNOWN -> notRun(start.name(), List.of(), Answer.UNKNOWN, "the solver did not decide the constraint "
                    + start.original().constraint() + ": " + why);
        };
    }

    private Result notRun(Obligation o, Answer answer, String why) {
        return notRun(templates.get(o.template()).name(), o.budget(), answer, why);
    }

    private static Result notRun(String template, List<Integer> budget, Answer answer, String why) {
        return new Result(template, budget, answer, why, null, false, new TreeMap<>());
    }

    /** The report, with the total by DESIGN-P1 10.5. */
    private Report report(List<Obligation> all, Report.Initial initial, List<Result> results) {
        List<Answer> answers = new ArrayList<>(results.stream().map(Result::answer).toList());
        answers.add(initial.answer());
        if (!complete(all, results)) {
            answers.add(Answer.INTERNAL_ERROR);
        }
        Answer total = Answer.PROVED_UNDER_THE_ASSUMPTIONS;
        for (Answer a : List.of(Answer.UNKNOWN, Answer.UNSUPPORTED, Answer.FAILED, Answer.INTERNAL_ERROR)) {
            if (answers.contains(a)) {
                total = a;
            }
        }
        List<String> empty = results.stream().filter(r -> r.answer() == Answer.EMPTY_TEMPLATE).map(Result::template)
                .distinct().toList();
        return new Report(total, initial, List.copyOf(results), empty, candidate());
    }

    private List<String> candidate() {
        List<String> lines = new ArrayList<>();
        program.processes().forEach(p -> lines.add("process " + p.name() + " starts in " + p.initial()));
        lines.add("steps K = " + steps);
        templates.forEach(t -> lines.add("template " + t));
        return List.copyOf(lines);
    }

    /** Whether there is exactly one result for each obligation, and the list of obligations has all of them. */
    private boolean complete(List<Obligation> all, List<Result> results) {
        int processes = program.processes().size();
        BigInteger budgets = BigInteger.ONE;
        for (int i = 1; i < processes; i++) {
            budgets = budgets.multiply(BigInteger.valueOf(steps + i)).divide(BigInteger.valueOf(i));
        }
        boolean listed = budgets.multiply(BigInteger.valueOf(templates.size())).equals(BigInteger.valueOf(all.size()))
                && new HashSet<>(all).size() == all.size();
        return listed && results.stream().map(r -> r.template() + r.budget()).toList()
                .equals(all.stream().map(o -> templates.get(o.template()).name() + o.budget()).toList());
    }
}
