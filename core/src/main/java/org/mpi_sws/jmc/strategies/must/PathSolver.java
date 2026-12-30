package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.sosy_lab.java_smt.api.BooleanFormula;
import org.sosy_lab.java_smt.api.Model;
import org.sosy_lab.java_smt.api.NumeralFormula.IntegerFormula;
import org.sosy_lab.java_smt.api.ProverEnvironment;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * The path constraint of an execution, and questions about it. The integers are mathematical ones.
 *
 * <p>The object holds a list of conditions, the <em>kept</em> ones: set by {@link #reset}, extended by {@link
 * #assertBranch}, shortened by {@link #pop}. Every answer is right for the kept conditions and the question. Which
 * solution {@link #model} gives, and whether an answer is "unknown", can also depend on earlier questions. Kept
 * conditions may contradict each other; that is a state like any other, in which nothing is satisfiable and everything
 * is entailed.
 *
 * <p><b>Threads.</b> All work is done by one daemon thread ({@link SolverService}), which owns a solver context of its
 * own; it shares nothing with {@code org.mpi_sws.jmc.solver}. Any thread may call; the calls are served one at a time.
 * An interrupt does not end a call, and is still pending afterwards.
 *
 * <p><b>Failures.</b> A question that the solver cannot decide, that fails with an exception, or that exceeds the time
 * limit is answered "unknown", with the cause in {@link #unknownReason}; the kept conditions stay and the solver
 * remains usable. {@link Failure} is thrown after {@link #close}, if the solver cannot be started, after an {@link
 * Error} in the solver thread, and as long as the thread is stuck in a query to Z3 whose time limit has ended. A lost
 * lock ends in a {@link Failure} too. So a call waits for a limited time, unless other callers keep asking: one that
 * waits loses its place each second. That does not matter where one task runs at a time.
 *
 * <p><b>Outdated calls.</b> {@link #reset} returns a number, and the operations that take one are refused with {@link
 * Stale} if there was another {@code reset} since. The number is tested when the call is served, so a thread that
 * waited while the conditions were replaced neither changes the new ones nor gets an answer about them. The forms
 * without a number are for the thread that made the last {@code reset}, which cannot be outdated; they are refused in
 * any other. As long as there was no {@code reset} every thread may use them.
 */
public final class PathSolver implements AutoCloseable {

    /** The time limit of a question if none is given, in milliseconds. */
    public static final long DEFAULT_LIMIT_MILLIS = 60_000;

    /** How long the solver may take to react to the end of a time limit or to a close, in milliseconds. */
    private static final long GRACE_MILLIS = 5_000;

    /** Whether conditions have a common solution. */
    public enum Answer {
        /** They have one. */
        SAT,
        /** They have none. */
        UNSAT,
        /** Not decided. */
        UNKNOWN
    }

    /** Whether the kept conditions imply a condition. */
    public enum Validity {
        /** It holds in every solution of the kept conditions, also if there is none. */
        VALID,
        /** It is false in some solution. */
        INVALID,
        /** Not decided. */
        UNKNOWN
    }

    /**
     * The two outcomes of a condition.
     *
     * @param whenTrue whether the condition can be true
     * @param whenFalse whether it can be false
     */
    public record Branches(Answer whenTrue, Answer whenFalse) {
    }

    /**
     * A solution.
     *
     * @param answer whether there is one
     * @param values for {@link Answer#SAT}, a value for each variable that occurs in the conditions, sorted by name and
     *     not modifiable; otherwise empty
     */
    public record Solution(Answer answer, SortedMap<String, BigInteger> values) {
    }

    /** The solver cannot serve a request; see {@link PathSolver}. */
    public static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Failure(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** A call was refused, without any effect, because the conditions it was meant for have been replaced. */
    public static final class Stale extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Stale(String message) {
            super(message);
        }
    }

    /**
     * The conditions and levels. Never changed, but replaced as a whole: so an error on the way, such as a lack of
     * memory, leaves the former ones.
     *
     * @param number the number of the last {@link #reset}, 0 if there was none
     * @param resetter the thread that made it, or null
     * @param kept the kept conditions
     * @param marks the number of kept conditions at each {@link #push}
     */
    private record State(long number, Thread resetter, List<SymBool> kept, List<Integer> marks) {
        State with(List<SymBool> newKept, List<Integer> newMarks) {
            return new State(number, resetter, newKept, newMarks);
        }
    }

    /** The numbers of all contexts are different, so that one of another context is refused too. */
    private static final AtomicLong NUMBERS = new AtomicLong();

    private final SolverService service;
    /** Whether {@link #close} ends the service, and not only this context. */
    private final boolean owner;
    private volatile boolean closed;
    private volatile String unknownReason;

    /** Used by the callers, while they are served. */
    private State state = new State(0, null, List.of(), List.of());

    // The prover: used by the solver thread only. It is a cache of the kept conditions, brought up to date by each
    // question, and thrown away after any failure.
    private ProverEnvironment prover;
    /** The conditions the prover holds, each on a level of its own. */
    private final List<SymBool> asserted = new ArrayList<>();
    /** The number of the {@link #reset} for which the prover was made. */
    private long proverNumber;
    /** The solver context of the prover ({@link SolverService#generation}). */
    private int generation;

    /**
     * Starts a solver with the time limit {@link #DEFAULT_LIMIT_MILLIS} and no conditions. A check of JMC that ends
     * while the solver lives is refused; see {@link #PathSolver(Consumer)}.
     *
     * @throws Failure if the solver cannot be started, for example because its native library is missing
     */
    public PathSolver() {
        this(DEFAULT_LIMIT_MILLIS);
    }

    /**
     * Starts a solver with no conditions. The native library is loaded before the constructor returns. A check of JMC
     * that ends while the solver lives is refused; see {@link #PathSolver(Consumer)}.
     *
     * @param limitMillis the time limit of each question
     * @throws IllegalArgumentException if the limit is not positive
     * @throws Failure if the solver cannot be started
     */
    public PathSolver(long limitMillis) {
        this(limitMillis, GRACE_MILLIS);
    }

    /**
     * As {@link #PathSolver()}, for a solver that lives during a check of JMC. The check looks for threads that it does
     * not control and refuses because of the solver's, unless {@code beforeStart} names that thread to JMC.
     *
     * @param beforeStart gets the thread of the solver before its start and may only mark it: it must not start, change
     *     or keep it
     * @throws Failure if the solver cannot be started
     */
    public PathSolver(Consumer<Thread> beforeStart) {
        this(DEFAULT_LIMIT_MILLIS, GRACE_MILLIS, beforeStart);
    }

    PathSolver(long limitMillis, long graceMillis) {
        this(new SolverService(limitMillis, graceMillis), true);
    }

    PathSolver(long limitMillis, long graceMillis, Consumer<Thread> beforeStart) {
        this(new SolverService(limitMillis, graceMillis, beforeStart), true);
    }

    private PathSolver(SolverService service, boolean owner) {
        this.service = service;
        this.owner = owner;
    }

    /**
     * A further context in the same solver thread, with its own conditions; this one is not changed. To be closed after
     * use. {@link #close} of the solver itself closes it too. For the calls without a number, the calling thread counts
     * as the one that made the last {@code reset} of the new context.
     *
     * @param base the first condition
     * @param constraints further conditions, each with its outcome
     * @return the context
     */
    public PathSolver newContext(SymBool base, List<MpLabel.Constraint> constraints) {
        checkOpen();
        PathSolver context = new PathSolver(service, false);
        context.reset(base, constraints);
        return context;
    }

    /**
     * Replaces all kept conditions and levels. Whether the new ones have a solution is not tested; see {@link #sat()}.
     *
     * @param base the first condition; {@code SymBool.of(true)} if there is none
     * @param constraints further conditions, each with its outcome
     * @return the number of this reset, greater than 0, for the calls that belong to it
     */
    public long reset(SymBool base, List<MpLabel.Constraint> constraints) {
        List<SymBool> conditions = new ArrayList<>(constraints.size() + 1);
        conditions.add(Objects.requireNonNull(base, "base"));
        for (MpLabel.Constraint c : constraints) {
            conditions.add(outcome(c.formula(), c.taken()));
        }
        State next = new State(NUMBERS.incrementAndGet(), Thread.currentThread(), conditions, List.of());
        service.together(() -> {
            checkOpen();
            service.checkUsable();
            state = next;
            return null;
        });
        return next.number;
    }

    /**
     * Adds a condition with its outcome to the kept ones.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @param formula the condition
     * @param taken its outcome; for {@code false} the negation is kept
     * @throws Stale if there was another reset since
     */
    public void assertBranch(long number, SymBool formula, boolean taken) {
        add(number, formula, taken);
    }

    /**
     * As {@link #assertBranch(long, SymBool, boolean)}, for the thread of the last reset.
     *
     * @param formula the condition
     * @param taken its outcome; for {@code false} the negation is kept
     */
    public void assertBranch(SymBool formula, boolean taken) {
        add(null, formula, taken);
    }

    private void add(Long number, SymBool formula, boolean taken) {
        SymBool condition = outcome(formula, taken);
        change(number, s -> s.with(extended(s.kept, condition), s.marks));
    }

    /**
     * Opens a level: the matching {@link #pop(long)} removes the conditions added after this call.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @throws Stale if there was another reset since
     */
    public void push(long number) {
        open(number);
    }

    /** As {@link #push(long)}, for the thread of the last reset. */
    public void push() {
        open(null);
    }

    private void open(Long number) {
        change(number, s -> s.with(s.kept, extended(s.marks, s.kept.size())));
    }

    /**
     * Removes the conditions added since the last open {@link #push(long)}, and closes that level.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @throws IllegalStateException if no level is open; nothing changes then
     * @throws Stale if there was another reset since
     */
    public void pop(long number) {
        remove(number);
    }

    /**
     * As {@link #pop(long)}, for the thread of the last reset.
     *
     * @throws IllegalStateException if no level is open; nothing changes then
     */
    public void pop() {
        remove(null);
    }

    private void remove(Long number) {
        change(number, s -> {
            int level = s.marks.size() - 1;
            if (level < 0) {
                throw new IllegalStateException("pop without push");
            }
            return s.with(new ArrayList<>(s.kept.subList(0, s.marks.get(level))),
                    new ArrayList<>(s.marks.subList(0, level)));
        });
    }

    /**
     * Whether the kept conditions have a solution.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @return the answer
     * @throws Stale if there was another reset since
     */
    public Answer sat(long number) {
        return sat(number, SymBool.of(true));
    }

    /**
     * As {@link #sat(long)}, for the thread of the last reset.
     *
     * @return the answer
     */
    public Answer sat() {
        return sat(SymBool.of(true));
    }

    /**
     * Whether the kept conditions and {@code formula} have a common solution. {@code formula} is not kept.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @param formula the condition
     * @return the answer
     * @throws Stale if there was another reset since
     */
    public Answer sat(long number, SymBool formula) {
        return ask(number, formula, false).answer();
    }

    /**
     * As {@link #sat(long, SymBool)}, for the thread of the last reset.
     *
     * @param formula the condition
     * @return the answer
     */
    public Answer sat(SymBool formula) {
        return ask(null, formula, false).answer();
    }

    /**
     * Which outcomes of a condition are possible under the kept conditions: two questions, each with its own time
     * limit. No other call is served between them. If the solver thread gets stuck in the first, the second and so the
     * whole call throws {@link Failure}.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @param formula the condition
     * @return both answers
     * @throws Stale if there was another reset since
     */
    public Branches branches(long number, SymBool formula) {
        return both(number, formula);
    }

    /**
     * As {@link #branches(long, SymBool)}, for the thread of the last reset.
     *
     * @param formula the condition
     * @return both answers
     */
    public Branches branches(SymBool formula) {
        return both(null, formula);
    }

    private Branches both(Long number, SymBool formula) {
        SymBool negation = formula.not();
        return service.together(
                () -> new Branches(ask(number, formula, false).answer(), ask(number, negation, false).answer()));
    }

    /**
     * Whether the kept conditions imply {@code formula}. If they have no solution, they imply everything: ask {@link
     * #sat(long)} first where that matters.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @param formula the condition
     * @return the answer
     * @throws Stale if there was another reset since
     */
    public Validity entails(long number, SymBool formula) {
        return validity(sat(number, formula.not()));
    }

    /**
     * As {@link #entails(long, SymBool)}, for the thread of the last reset.
     *
     * @param formula the condition
     * @return the answer
     */
    public Validity entails(SymBool formula) {
        return validity(sat(formula.not()));
    }

    private static Validity validity(Answer negation) {
        return switch (negation) {
            case UNSAT -> Validity.VALID;
            case SAT -> Validity.INVALID;
            case UNKNOWN -> Validity.UNKNOWN;
        };
    }

    /**
     * A solution of the kept conditions and {@code formula}. It has a value for each variable that occurs in one of
     * them, 0 if any value will do, and for no other.
     *
     * @param number the result of the {@link #reset} this belongs to
     * @param formula the condition; {@code SymBool.of(true)} for the kept ones only
     * @return the solution
     * @throws Stale if there was another reset since
     */
    public Solution model(long number, SymBool formula) {
        return ask(number, formula, true);
    }

    /**
     * As {@link #model(long, SymBool)}, for the thread of the last reset.
     *
     * @param formula the condition; {@code SymBool.of(true)} for the kept ones only
     * @return the solution
     */
    public Solution model(SymBool formula) {
        return ask(null, formula, true);
    }

    /**
     * Sets a time at which the time limit of every later question ends, if it does not end before; of all contexts of
     * this solver. A question asked after it is answered "unknown" at once. The conditions can still be changed.
     *
     * @param nanoTime the time, as a value of {@link System#nanoTime}
     */
    public void setDeadline(long nanoTime) {
        service.setDeadline(nanoTime);
    }

    /** Removes the time set by {@link #setDeadline}. */
    public void clearDeadline() {
        service.setDeadline(null);
    }

    /**
     * The cause of the last answer "unknown" of this context.
     *
     * @return the text, or {@code null} if there was no such answer
     */
    public String unknownReason() {
        return unknownReason;
    }

    /**
     * Ends the solver, or only this context if it comes from {@link #newContext}. Calls that are being served or wait
     * fail; the close of a single context does not shorten a question of it that is being served. Never throws because
     * of an earlier fault; a second call does nothing; waits for a limited time only.
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        if (owner) {
            // First, so that the call can be repeated if it ends with an error.
            service.close();
            closed = true;
            return;
        }
        closed = true;
        service.post(this::discardProver);
    }

    /** For tests: {@link #before} for {@link SolverService.Place#QUERY}. */
    void beforeQuery(SolverService.Hook hook) {
        before(SolverService.Place.QUERY, hook);
    }

    /**
     * For tests: {@code hook} runs in the solver thread each time it comes to {@code place}, in every context of this
     * solver. If it throws, that is treated as if the work at this place had thrown it. {@code null} removes it.
     */
    void before(SolverService.Place place, SolverService.Hook hook) {
        service.before(place, hook);
    }

    /** For tests: after {@code skip} further queries, one is answered "unknown". Replaces {@link #beforeQuery}. */
    void injectUnknown(int skip) {
        service.injectUnknown(skip);
    }

    /** For tests: whether the solver thread has ended. */
    boolean terminated() {
        return service.terminated();
    }

    private static SymBool outcome(SymBool formula, boolean taken) {
        Objects.requireNonNull(formula, "formula");
        return taken ? formula : formula.not();
    }

    private static <T> List<T> extended(List<T> list, T last) {
        List<T> all = new ArrayList<>(list.size() + 1);
        all.addAll(list);
        all.add(last);
        return all;
    }

    private void checkOpen() {
        if (closed) {
            throw new Failure("the path solver is closed", null);
        }
    }

    /** The conditions, for a call with this number or, for null, without one; only while the caller is served. */
    private State current(Long number) {
        checkOpen();
        if (number == null ? state.resetter != null && state.resetter != Thread.currentThread()
                : state.number != number) {
            throw new Stale(number == null ? "the last reset was made by another thread, so the call needs a number"
                    : "reset " + number + " is outdated, the last one is " + state.number);
        }
        return state;
    }

    /** Changes the conditions; this does not need the solver thread. */
    private void change(Long number, UnaryOperator<State> body) {
        service.together(() -> {
            State s = current(number);
            service.checkUsable();
            state = body.apply(s);
            return null;
        });
    }

    private Solution ask(Long number, SymBool formula, boolean values) {
        Objects.requireNonNull(formula, "formula");
        return service.together(() -> {
            State s = current(number);
            Reply reply = service.call(() -> answer(s, formula, values), PathSolver::unknown);
            checkOpen();
            if (reply.solution.answer() == Answer.UNKNOWN) {
                unknownReason = reply.reason;
            }
            return reply.solution;
        });
    }

    /** A solution, and the reason if it is unknown. */
    private record Reply(Solution solution, String reason) {
    }

    private static Reply unknown(String reason) {
        return new Reply(new Solution(Answer.UNKNOWN, Collections.emptySortedMap()), reason);
    }

    /** In the solver thread. */
    private Reply answer(State s, SymBool formula, boolean values) {
        if (closed) {
            // The caller finds this out itself. No prover is made: nobody would close it.
            return unknown("closed");
        }
        try {
            if (proverNumber != s.number) {
                discardProver();
                proverNumber = s.number;
            }
            List<SymBool> all = extended(s.kept, formula);
            service.renewIfStale(all);
            SolverService.Translation translation = service.newTranslation();
            update(s.kept, translation);
            assertOnLevel(formula, translation);
            boolean unsat = service.unsatisfiable(prover);
            SortedMap<String, BigInteger> solution =
                    unsat || !values ? Collections.emptySortedMap() : values(all);
            prover.pop();
            return new Reply(new Solution(unsat ? Answer.UNSAT : Answer.SAT, solution), null);
        } catch (Exception e) {
            // No answer, and nothing known about the state of the solver: the next question starts with a new one.
            discardProver();
            service.setStale();
            return unknown(e.toString());
        }
    }

    /** Makes the prover hold exactly {@code conditions}. */
    private void update(List<SymBool> conditions, SolverService.Translation translation) throws Exception {
        if (prover == null || generation != service.generation()) {
            discardProver();
            prover = service.newProver(asserted);
            generation = service.generation();
        }
        int same = 0;
        while (same < asserted.size() && same < conditions.size() && asserted.get(same) == conditions.get(same)) {
            same++;
        }
        while (asserted.size() > same) {
            prover.pop();
            asserted.remove(asserted.size() - 1);
        }
        for (SymBool condition : conditions.subList(same, conditions.size())) {
            assertOnLevel(condition, translation);
            asserted.add(condition);
        }
    }

    /** Asserts a condition on a new level. */
    private void assertOnLevel(SymBool condition, SolverService.Translation translation) throws Exception {
        BooleanFormula formula = translation.of(condition);
        prover.push();
        service.runHook(SolverService.Place.ASSERTION);
        prover.addConstraint(formula);
    }

    private SortedMap<String, BigInteger> values(List<SymBool> conditions) throws Exception {
        SortedMap<String, BigInteger> values = new TreeMap<>();
        service.runHook(SolverService.Place.MODEL);
        try (Model model = prover.getModel()) {
            for (Map.Entry<String, IntegerFormula> v : service.variablesOf(conditions).entrySet()) {
                BigInteger value = model.evaluate(v.getValue());
                values.put(v.getKey(), value == null ? BigInteger.ZERO : value);
            }
        }
        // An interrupt while the values were read could have changed them.
        service.checkStopped();
        return Collections.unmodifiableSortedMap(values);
    }

    private void discardProver() {
        service.discard(prover);
        prover = null;
        asserted.clear();
    }
}
