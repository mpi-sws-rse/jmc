package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.OneCheck;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.must.IterationListener;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.must.PathSolver;
import org.mpi_sws.jmc.strategies.must.ThreadCensus;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * One obligation: explores the program that begins in a template, with a budget for each process, and checks the end of
 * each execution (DESIGN-P1, 10.4 and 10.5).
 */
final class Exploration implements IterationListener {

    /** For tests only: runs when the check has ended and its report is made, just before the look for threads. */
    static volatile Runnable beforeTheLook = () -> { };

    /** More matchings than this for one end are not tried: 7!. */
    static final int MATCHINGS = 5040;

    private static final String ENVIRONMENT_ROLE = "environment";
    private static final String PROCESS_ROLE = "process ";

    /**
     * The template in which the runs begin. In a run its parameters have names that no program has by chance, so that a
     * variable of the program is not taken for one of them. The names are the same in each run and JVM: the values that
     * the solver finds, and so the report, can depend on them.
     */
    static final class Start {
        private final Template original;
        private final Template renamed;
        private final Terms.Substitution back;
        private final String prefix;

        Start(Template t) {
            original = t;
            prefix = prefix(t);
            Map<String, SymInt> to = new HashMap<>();
            Map<String, SymInt> from = new HashMap<>();
            for (String x : t.parameters()) {
                to.put(x, SymInt.variable(runName(x)));
                from.put(runName(x), SymInt.variable(x));
            }
            renamed = t.with(new Terms.Substitution(to));
            back = new Terms.Substitution(from);
        }

        private static String prefix(Template t) {
            return t.name() + "#" + UUID.nameUUIDFromBytes(t.name().getBytes(StandardCharsets.UTF_8)) + ".";
        }

        /** The names of the parameters, in the template and in a run. */
        static Stream<String> names(Template t) {
            return t.parameters().stream().flatMap(x -> Stream.of(t.name() + "." + x, prefix(t) + x));
        }

        private String runName(String parameter) {
            return prefix + parameter;
        }

        String name() {
            return original.name();
        }

        Template original() {
            return original;
        }

        /** A text with the names of the template. */
        String readable(String text) {
            return text == null ? null : text.replace(prefix, original.name() + ".");
        }

        /**
         * The template with new terms, states with data and messages with data; states without data stay the same
         * objects. Code that uses the identity of terms can then give different results; {@link CodeScan} refuses
         * comparisons by identity.
         */
        Template fresh() {
            Map<String, SymInt> to = new HashMap<>();
            original.parameters().forEach(x -> to.put(x, SymInt.variable(runName(x))));
            return original.with(new Terms.Substitution(to));
        }

        SymBool constraint() {
            return renamed.constraint();
        }
    }

    /** The events of the operations, conditions and failed checks of the processes, and of the life of the tasks. */
    private static final Set<JmcRuntimeEvent.Type> ACCEPTED = Collections.unmodifiableSet(EnumSet.of(
            JmcRuntimeEvent.Type.MP_SEND_EVENT, JmcRuntimeEvent.Type.MP_RECV_REQUEST_EVENT,
            JmcRuntimeEvent.Type.ND_EVENT, JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT,
            JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT, JmcRuntimeEvent.Type.START_EVENT,
            JmcRuntimeEvent.Type.FINISH_EVENT));
    /** Accepted from main only, which creates and awaits the processes. */
    private static final Set<JmcRuntimeEvent.Type> OF_MAIN = Collections.unmodifiableSet(EnumSet.of(
            JmcRuntimeEvent.Type.TASK_CREATED_EVENT, JmcRuntimeEvent.Type.JOIN_REQUEST_EVENT,
            JmcRuntimeEvent.Type.JOIN_COMPLETE_EVENT));

    /**
     * Accepted from main before {@link #main}, in each execution: JMC runs the static initialisers of the rewritten
     * classes that this JVM has loaded. No process exists yet, so none of its events is among them. The new values are
     * hidden from no one: a process that reads such a field raises an event, which is refused.
     */
    private static final Set<JmcRuntimeEvent.Type> OF_INITIALISERS = Collections.unmodifiableSet(EnumSet.of(
            JmcRuntimeEvent.Type.READ_EVENT, JmcRuntimeEvent.Type.WRITE_EVENT,
            JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT, JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT));

    private final StateMachineProgram program;
    private final int steps;
    private final List<Template> templates;
    private final Start start;
    private final List<Integer> budget;
    private final Shapes shapes;
    private final Transitions transitions;
    private final PathSolver solver;
    private final int skippedCall;
    private final List<String> names;
    private final List<String> roles = new ArrayList<>();
    private final Set<String> parameters;

    /** The slots of the current iteration, in the order of the processes; a new list in each. */
    private volatile List<Slot> slots = List.of();
    private final SortedMap<Integer, Integer> lengths = new TreeMap<>();
    /** Whether main is in the code of this layer. Before, JMC runs the static initialisers again on it. */
    private volatile boolean inMain;
    /** The first event that the runner and its processes do not raise themselves, as text; never reset. */
    private final AtomicReference<String> foreignEvent = new AtomicReference<>();
    /** The events whose examination has begun, less those for which it has ended normally. */
    private final AtomicInteger notExamined = new AtomicInteger();
    /**
     * The first call of the program that JMC refused by name ({@link JmcRefusal}), as text. It is no event and no fault
     * of the strategy, and the program can catch the exception; the record is there only while the check runs.
     */
    private volatile String refusal;
    /** Made by main in the first iteration. */
    private volatile ThreadCensus census;
    /** The first thread found that the code of a process has started, by its name. */
    private volatile String plainThread;
    private int calls;
    private int checked;
    /** Why the run was ended by the check of an execution; {@code null} if it was not. */
    private Stopped stopped;

    Exploration(StateMachineProgram program, int steps, List<Template> templates, Start start, List<Integer> budget,
                Shapes shapes, Transitions transitions, PathSolver solver, int skippedCall) {
        this.program = program;
        this.steps = steps;
        this.templates = templates;
        this.start = start;
        this.budget = budget;
        this.shapes = shapes;
        this.transitions = transitions;
        this.solver = solver;
        this.skippedCall = skippedCall;
        this.names = program.processes().stream().map(StateMachineProgram.Process::name).toList();
        this.parameters = Collections.unmodifiableSet(start.renamed.parameters());
        roles.add(ENVIRONMENT_ROLE);
        names.forEach(n -> roles.add(PROCESS_ROLE + n));
    }

    // ---------------------------------------------------------------- the program

    /** Main: creates the environment first and then the processes, so that their ids are in this order. */
    private void main() {
        inMain = true;
        try {
            createProcesses();
        } finally {
            inMain = false;
        }
    }

    private void createProcesses() {
        if (census == null) {
            census = new ThreadCensus();
        }
        List<Slot> made = new ArrayList<>();
        Template instance = start.fresh();
        names.forEach(n -> made.add(new Slot(instance.states().get(n))));
        slots = List.copyOf(made);
        MpProcess.Pending environment = MpProcess.create(roles.get(0));
        Map<String, Tid> tids = new HashMap<>();
        List<MpProcess.Pending> processes = new ArrayList<>();
        for (int t = 0; t < names.size(); t++) {
            processes.add(MpProcess.create(roles.get(t + 1)));
            tids.put(names.get(t), processes.get(t).tid());
        }
        Map<String, Tid> fixed = Map.copyOf(tids);
        List<MpProcess.Handle> started = new ArrayList<>();
        started.add(environment.start(() -> {
            for (InFlight m : instance.pending()) {
                Channel.send(CommunicationModel.ASYN, fixed.get(m.to()), m.value());
            }
        }));
        for (int t = 0; t < names.size(); t++) {
            // Also with a budget of 0: a process that is created must be started. It then does nothing.
            started.add(processes.get(t).start(new Driver(program.processes().get(t), budget.get(t), made.get(t), fixed,
                    shapes, parameters)));
        }
        started.forEach(MpProcess.Handle::await);
    }

    // ---------------------------------------------------------------- the check of an execution

    /** Only recorded here, so that code that catches exceptions cannot hide it. */
    @Override
    public void eventRaised(JmcRuntimeEvent event) {
        // First, since what follows can throw, and the code of the program can hide that.
        notExamined.incrementAndGet();
        examine(event);
        notExamined.decrementAndGet();
    }

    private void examine(JmcRuntimeEvent event) {
        JmcRuntimeEvent.Type type = event.getType();
        boolean ofMain = Long.valueOf(1L).equals(event.getTaskId());
        Slot raising = Slot.CURRENT.get();
        if (Constants.isRead(event) || ofMain && !inMain && raising == null && OF_INITIALISERS.contains(type)) {
            return;
        }
        if (raising != null) {
            raising.event();
        }
        if (type == JmcRuntimeEvent.Type.START_EVENT && !ofMain && census != null) {
            census.process();
        }
        if (type == JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT && raising != null) {
            raising.condition(event.getParam("formula"));
        }
        if (!ACCEPTED.contains(type) && !(ofMain && OF_MAIN.contains(type))) {
            foreignEvent.compareAndSet(null, "the event " + type + " was raised by task " + event.getTaskId()
                    + Constants.place(event) + "; the code of a process may use no random value, shared memory, lock or"
                    + " thread, only its state, the answers, and constants. A static field of a class that the agent"
                    + " rewrites is no constant: give its value to the state machine, or mark its class with"
                    + " @JmcIgnoreInstrumentation");
        }
    }

    @Override
    public void checkEnded() {
        readRefusal();
    }

    private void readRefusal() {
        if (refusal == null) {
            refusal = JmcRefusal.refused();
        }
    }

    /**
     * Why the run is no evidence for or against the template, whatever else happened in it; {@code null} if it is
     * evidence. The first is a call that JMC refused, which can be the cause of all else.
     */
    private String noEvidence() {
        String notInstrumented = JmcRefusal.notInstrumented();
        return refusal != null && notInstrumented != null ? "the agent could not instrument the class "
                        + notInstrumented + ". From then on JMC refuses every check in this JVM, whatever the program;"
                        + " the class need not have to do with the code of a process"
                // Without a census main has not begun, and the check itself can be what was refused.
                : refusal != null ? (census == null ? "JMC refused the check before the program began: "
                        : "JMC refused a call of the program: ") + refusal
                : foreignEvent.get() != null ? foreignEvent.get()
                : notExamined.get() != 0 ? "an event was raised that could not be examined; the code of a process may"
                        + " raise only those of its operations and conditions"
                : plainThread != null ? "the thread \"" + plainThread + "\" began during the run and is no process; the"
                        + " code of a process may start no thread"
                : null;
    }

    @Override
    public boolean iterationEnded(Finished f) {
        readRefusal();
        if (plainThread == null) {
            plainThread = census.findQuickly();
        }
        if (calls++ == skippedCall) {
            return true;
        }
        checked++;
        try {
            check(f);
        } catch (Stopped s) {
            stopped = s;
        } catch (PathSolver.Failure e) {
            stopped = new Stopped(Answer.UNKNOWN, "the path solver failed: " + e);
        } catch (RuntimeException | Error e) {
            stopped = new Stopped(Answer.INTERNAL_ERROR, "the check of an execution failed: " + e);
        }
        return stopped == null;
    }

    private void check(Finished f) throws Stopped {
        if (noEvidence() != null) {
            throw new Stopped(Answer.UNSUPPORTED, noEvidence());
        }
        Set<String> used = new TreeSet<>();
        f.path().forEach(c -> Terms.variables(c.formula(), used));
        used.removeAll(parameters);
        if (!used.isEmpty()) {
            throw new Stopped(Answer.UNSUPPORTED, Driver.foreign("a condition", used));
        }
        List<Slot> now = slots;
        for (Slot s : now) {
            if (s.unsupported() != null) {
                throw new Stopped(Answer.UNSUPPORTED, s.unsupported());
            }
        }
        Fragment fragment = Fragment.of(f, names, roles, now, start.renamed.pending());
        for (int t = 0; t < names.size(); t++) {
            transitions.add(names.get(t), now.get(t).calls(), fragment.conditions().get(names.get(t)));
        }
        lengths.merge(fragment.length(), 1, Integer::sum);
        if (fragment.length() > steps) {
            throw new Stopped(Answer.INTERNAL_ERROR, "an execution has " + fragment.length() + " events, more than "
                    + steps);
        }
        Map<String, State> end = new LinkedHashMap<>();
        for (int t = 0; t < names.size(); t++) {
            end.put(names.get(t), now.get(t).state());
        }
        if (end.values().stream().anyMatch(State::isError)) {
            String message = now.stream().map(Slot::assertion).filter(m -> m != null).findFirst().orElse(null);
            throw failure(Counterexample.Kind.ERROR_STATE, SymBool.of(true), f, fragment, end, message);
        }
        if (fragment.length() < steps) {
            return;
        }
        long matchings = 0;
        for (Template t : templates) {
            long n = Matcher.count(end, fragment.unread(), t);
            matchings = n > MATCHINGS ? n : matchings + n;
            if (matchings > MATCHINGS) {
                throw new Stopped(Answer.UNKNOWN, "an end has more than " + MATCHINGS + " matchings with the templates:"
                        + " too many messages of the same destination and kind");
            }
        }
        List<SymBool> matches = new ArrayList<>();
        templates.forEach(t -> matches.addAll(Matcher.conditions(end, fragment.unread(), t)));
        if (matches.isEmpty()) {
            throw failure(Counterexample.Kind.NO_SHAPE_MATCH, SymBool.of(true), f, fragment, end, null);
        }
        Stopped outside = failure(Counterexample.Kind.NOT_ENTAILED, Matcher.anyOf(matches).not(), f, fragment, end,
                null);
        if (outside != null) {
            throw outside;
        }
    }

    /**
     * Asks for values of the parameters for which the execution exists and {@code condition} holds.
     *
     * @return the failure with these values; {@code null} if there are none, only for {@code NOT_ENTAILED}
     * @throws Stopped if the solver does not decide it, or the execution exists for no values
     */
    private Stopped failure(Counterexample.Kind kind, SymBool condition, Finished f, Fragment fragment,
                            Map<String, State> end, String message) throws Stopped {
        solver.reset(start.constraint(), f.path());
        PathSolver.Solution found = solver.model(condition);
        if (found.answer() == PathSolver.Answer.UNKNOWN) {
            throw new Stopped(Answer.UNKNOWN, "the solver did not decide whether an end is in a template, or gave no"
                    + " values: " + solver.unknownReason());
        }
        if (found.answer() == PathSolver.Answer.UNSAT) {
            // From conditions without a common solution everything would follow.
            PathSolver.Answer path = kind == Counterexample.Kind.NOT_ENTAILED ? solver.sat() : found.answer();
            if (path == PathSolver.Answer.UNKNOWN) {
                throw new Stopped(Answer.UNKNOWN, "the solver did not decide the conditions of an execution: "
                        + solver.unknownReason());
            }
            if (path == PathSolver.Answer.UNSAT) {
                throw new Stopped(Answer.INTERNAL_ERROR, "an execution was explored whose conditions " + f.path()
                        + " have no common solution");
            }
            return null;
        }
        SortedMap<String, BigInteger> values = new TreeMap<>();
        for (String x : start.original.parameters()) {
            // A parameter that the solver does not name can have any value.
            values.put(x, found.values().getOrDefault(start.runName(x), BigInteger.ZERO));
        }
        Map<String, State> states = new LinkedHashMap<>();
        end.forEach((t, s) -> states.put(t, start.back.in(s)));
        List<String> path = new ArrayList<>();
        for (MpLabel.Constraint c : f.path()) {
            path.add(start.back.in(c.formula()) + " is " + c.taken());
        }
        Counterexample c = new Counterexample(kind, fragment.length(), Collections.unmodifiableSortedMap(values),
                start.original.states(), start.original.pending(),
                fragment.steps().stream().map(s -> s.with(start.back)).toList(), List.copyOf(path),
                Collections.unmodifiableMap(states), fragment.unread().stream().map(start.back::in).toList(), message);
        return new Stopped(Answer.FAILED, c.toString(), c);
    }

    // ---------------------------------------------------------------- the run and its answer

    /**
     * What happened in the run that can have made a class of the program unusable for this JVM; {@code null} if nothing
     * is known.
     */
    String mayHaveFailed() {
        return noEvidence() != null ? noEvidence()
                : slots.stream().anyMatch(Slot::hadLinkageError) ? "a class could not be used" : null;
    }

    /** Runs the check under {@code hold}. {@code onStrategy} gets the strategy before. */
    Result run(int iterationLimit, Duration timeLimit, String reportPath, Consumer<MustStrategy> onStrategy,
               OneCheck.Hold hold) {
        MustStrategy must = MustStrategy.create(0L, reportPath, "z3");
        must.setBaseConstraint(start.constraint());
        must.setIterationListener(this);
        onStrategy.accept(must);
        JmcModelCheckerReport report = null;
        Throwable thrown = null;
        try {
            report = new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> must)
                    .numIterations(iterationLimit).timeout(timeLimit).reportPath(reportPath).wipeReportPath(false)
                    .build()).check(new JmcFunctionalTestTarget(start.name() + " " + budget, this::main), hold);
        } catch (Exception | Error e) {
            thrown = e;
        }
        for (Throwable e = thrown; e != null && refusal == null; e = e.getCause()) {
            // The checker asks for the record too, after each iteration.
            refusal = e instanceof JmcUnsupportedFeatureException ? String.valueOf(e.getMessage()) : null;
        }
        if (JmcRefusal.inACheck()) {
            // Its record must not be replaced.
            return new Result(start.name(), budget, Answer.UNSUPPORTED, "another check runs in this JVM at the same"
                    + " time; JMC runs one at a time", null, true, Collections.unmodifiableSortedMap(lengths));
        }
        beforeTheLook.run();
        // A thread that lives on can still call JMC. The checker records no refusal any more, so it is done here.
        JmcRefusal.begin();
        try {
            if (plainThread == null && census != null) {
                plainThread = census.find();
            }
            readRefusal();
        } finally {
            JmcRefusal.end();
        }
        // What is noted after the report too, as by the look or for a thread that wants to begin another check now. The
        // hold keeps that check out, which would delete the notes.
        List<String> limits = report == null || report.getLimits().isEmpty() ? CheckLimits.noted() : report.getLimits();
        Stopped end = noEvidence() != null ? new Stopped(Answer.UNSUPPORTED, noEvidence())
                : stopped != null ? stopped : withoutProof(must, report, thrown, iterationLimit, limits);
        return new Result(start.name(), budget, end == null ? Answer.PROVED_UNDER_THE_ASSUMPTIONS : end.answer(),
                end == null ? null : start.readable(end.getMessage()), end == null ? null : end.counterexample(), true,
                Collections.unmodifiableSortedMap(lengths));
    }

    /**
     * What is missing for a proof although no check of an execution failed; {@code null} if nothing is. That the
     * checker reported no error is not enough.
     */
    private Stopped withoutProof(MustStrategy must, JmcModelCheckerReport report, Throwable thrown, int limit,
                                 List<String> limits) {
        if (must.unknown() != null) {
            return new Stopped(Answer.UNKNOWN, must.unknown());
        }
        for (Slot s : slots) {
            if (s.unsupported() != null) {
                return new Stopped(Answer.UNSUPPORTED, s.unsupported());
            }
        }
        if (must.emptyTemplate()) {
            return new Stopped(Answer.INTERNAL_ERROR, "the constraint of the template has a solution for one solver and"
                    + " none for another");
        }
        if (thrown != null) {
            String text = String.valueOf(thrown.getMessage());
            Answer a = JmcRuntime.boundMessage() != null ? Answer.UNKNOWN
                    : text.contains("must: internal error") ? Answer.INTERNAL_ERROR : Answer.UNSUPPORTED;
            return new Stopped(a, "the check ended with: " + (thrown.getMessage() == null ? thrown : text));
        }
        if (report.getErrorMessage() != null) {
            return new Stopped(Answer.UNKNOWN, "the check ended early: " + report.getErrorMessage());
        }
        if (must.iterations() >= limit) {
            return new Stopped(Answer.UNKNOWN, "the limit of " + limit + " executions was reached");
        }
        if (!must.exhausted() || must.failureKind() != null || must.skippedIterations() != 0 || must.iterations() == 0
                || must.iterations() != checked || report.getTotalIterations() != checked) {
            return new Stopped(Answer.INTERNAL_ERROR, "the exploration was not complete: exhausted=" + must.exhausted()
                    + ", fault=" + must.failureKind() + ", iterations=" + must.iterations() + " ("
                    + report.getTotalIterations() + " by the checker), without outcome=" + must.skippedIterations()
                    + ", checked=" + checked);
        }
        if (!limits.isEmpty()) {
            // For example a thread that the user vouches for and that can still run at the end.
            return new Stopped(Answer.UNSUPPORTED, "a proof would hold only under a limit: "
                    + limits.get(0));
        }
        if (report.getIncomplete() != null) {
            return new Stopped(Answer.UNSUPPORTED, "a proof would hold only for an incomplete check: "
                    + report.getIncomplete());
        }
        if (report.getAssumption() != null) {
            return new Stopped(Answer.UNSUPPORTED, "a proof would hold only under an assumption: "
                    + report.getAssumption());
        }
        return null;
    }
}
