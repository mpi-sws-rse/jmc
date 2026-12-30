package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.PROVED;
import static org.mpi_sws.jmc.mp.obligation.Operation.choose;
import static org.mpi_sws.jmc.mp.obligation.Operation.receive;
import static org.mpi_sws.jmc.mp.obligation.Operation.send;
import static org.mpi_sws.jmc.mp.obligation.Operation.stop;
import static org.mpi_sws.jmc.mp.obligation.Operation.tryReceive;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.L;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.Names.X;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.machine;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.n;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.phases;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.phasesModulo;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.requestReply;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.requestReplyTemplates;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t0;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t1;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t2;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.t3;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.token;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.tokenTemplates;
import static org.mpi_sws.jmc.mp.obligation.TsExamples.twoClients;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;
import org.mpi_sws.jmc.strategies.must.C5SolverSeam;
import org.mpi_sws.jmc.strategies.must.IterationListener;
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.must.PathSolver;

import java.math.BigInteger;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import java.util.function.Function;

/** The obligation layer: first what must not be proved, then the examples of TS.md, section 4. */
@Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C5SmokeTest {

    private static final String REPORT = "build/test-results/c5-smoke";

    static ObligationRunner runner(StateMachineProgram p, int k, Template... templates) {
        return new ObligationRunner(p, k, List.of(templates)).reportPath(REPORT);
    }

    static ObligationRunner runner(StateMachineProgram p, int k, List<Template> templates) {
        return new ObligationRunner(p, k, templates).reportPath(REPORT);
    }

    /**
     * Without the refusals of the scan: for programs of {@link #one}, whose lambdas count together with all others of
     * this class for the same interface, and for calls of JMC that are not on its list.
     */
    static ObligationRunner unscanned(StateMachineProgram p, int k, Template... templates) {
        ObligationRunner r = runner(p, k, templates);
        r.scanCode = false;
        return r;
    }

    static StateMachineProgram one(State start, Function<State, Operation> op,
                                           BiFunction<State, Value, State> next) {
        return StateMachineProgram.builder().process("P", start, machine(op, next)).build();
    }

    static Template at(String name, State s) {
        return Template.named(name).state("P", s).build();
    }

    static Report answered(Answer expected, Report r, String... texts) {
        assertEquals(expected, r.answer(), r.toString());
        for (String t : texts) {
            assertTrue(r.toString().contains(t), t + " is not in " + r);
        }
        return r;
    }

    private static void counts(Report r, int programs, int executions, int length, int ofLength) {
        assertEquals(List.of(programs, executions, ofLength),
                List.of(r.programs(), r.executions(), r.executionsOfLength(length)), r.toString());
    }

    // ------------------------------------------------------------------ never "proved"

    /** DESIGN-P1 10.2: {@code s0} chooses, {@code s1} sends and fails. */
    private static StateMachineProgram chooseThenFail(int options) {
        Value[] all = new Value[options];
        for (int i = 0; i < options; i++) {
            all[i] = Value.of("v", n(i));
        }
        return one(State.of("s0"), s -> s.control().equals("s0") ? choose(all) : send("P", Value.of("m")),
                (s, v) -> s.control().equals("s0") ? State.of("s1") : State.ERR);
    }

    @Test
    void oneElementChoice_isUnsupported() {
        answered(Answer.UNSUPPORTED, unscanned(chooseThenFail(1), 1, at("B", State.of("s0"))).run(),
                "merge it into the preceding next()");
        Report two = answered(Answer.FAILED, unscanned(chooseThenFail(2), 1, at("B", State.of("s0"))).run());
        assertEquals(Counterexample.Kind.NO_SHAPE_MATCH, two.results().get(0).counterexample().kind());
        StateMachineProgram twice = one(State.of("s0"), s -> choose(Value.of("v"), Value.of("v")), (s, v) -> s);
        answered(Answer.UNSUPPORTED, unscanned(twice, 1, at("B", State.of("s0"))).run());
    }

    /** The guard behind the refusal: an operation of the driver without an event of the graph, and the reverse. */
    @Test
    void eventsAndOperationsDiffer_isAnInternalError() {
        StateMachineProgram extra = one(State.of("s"), s -> send("P", Value.of("m")), (s, v) -> {
            Channel.tryRecv(CommunicationModel.ASYN);
            return s;
        });
        answered(Answer.INTERNAL_ERROR, unscanned(extra, 1, at("B", State.of("s"))).run(), "completed 1 operations");
    }

    @Test
    void skippedListenerCall_isAnInternalError() {
        ObligationRunner r = runner(requestReply(), 1, requestReplyTemplates());
        r.skipListenerCall = 0;
        Report report = answered(Answer.INTERNAL_ERROR, r.run());
        assertTrue(report.results().stream().allMatch(x -> x.answer() == Answer.INTERNAL_ERROR), report.toString());
    }

    @Test
    void limits_areUnknown() {
        answered(Answer.UNKNOWN, runner(requestReply(), 1, requestReplyTemplates()).iterationLimit(1).run(), "limit");
        answered(PROVED, runner(requestReply(), 1, requestReplyTemplates()).iterationLimit(2).run());
        StateMachineProgram loop = one(State.of("s"), s -> choose(Value.of("a"), Value.of("b")), (s, v) -> s);
        Report r = answered(Answer.UNKNOWN, unscanned(loop, 14, at("B", State.of("s")))
                .timeLimit(Duration.ofMillis(1)).run(), "timeout");
        assertTrue(r.executions() < 1 << 14, r.toString());
    }

    @Test
    void solverUnknown_isUnknown() {
        ObligationRunner layer = runner(requestReply(), 1, requestReplyTemplates());
        layer.newSolver = () -> {
            PathSolver s = new PathSolver(JmcRefusal::ownThread);
            s.setDeadline(System.nanoTime() - 1);
            return s;
        };
        answered(Answer.UNKNOWN, layer.run());
        for (int skip = 0; skip < 3; skip++) {
            int k = skip;
            ObligationRunner engine = runner(requestReply(), 1, requestReplyTemplates());
            engine.onStrategy = s -> C5SolverSeam.injectUnknown(s, k);
            Report r = answered(Answer.UNKNOWN, engine.run());
            assertEquals(Answer.UNKNOWN, r.result("T1", 0, 1).answer(), r.toString());
        }
        ObligationRunner none = runner(requestReply(), 1, requestReplyTemplates());
        none.newSolver = () -> {
            throw new UnsatisfiedLinkError("none");
        };
        answered(Answer.UNKNOWN, none.run());
    }

    /** An entailment question that is undecided although all others are decided. */
    @Test
    void unknownInTheEntailment_isUnknown() {
        ObligationRunner r = runner(requestReply(), 4, t0(L.lt(X)));
        PathSolver[] made = new PathSolver[1];
        r.newSolver = () -> made[0] = new PathSolver(JmcRefusal::ownThread);
        r.onStrategy = s -> made[0].setDeadline(System.nanoTime() - 1);
        Report report = answered(Answer.UNKNOWN, r.run());
        assertEquals(Answer.UNKNOWN, report.result("T0", 2, 2).answer(), report.toString());
        assertEquals(PROVED, report.result("T0", 4, 0).answer(), report.toString());
    }

    /** TS.md 4.4. The failed assertion of the first case comes after the last budgeted event. */
    @Test
    void failingCandidates() {
        SymBool any = SymBool.of(true);
        Report r = answered(Answer.FAILED, runner(requestReply(), 1, t0(any), t1(any), t2(), t3()).run(),
                "may be unreachable", "m > l");
        Counterexample c = r.result("T1", 0, 1).counterexample();
        assertEquals(Counterexample.Kind.ERROR_STATE, c.kind());
        assertEquals(1, c.length());
        assertEquals(Set.of("x", "l"), c.values().keySet());
        assertTrue(c.values().get("x").compareTo(c.values().get("l")) <= 0, c.toString());
        assertEquals(7, r.results().stream().filter(x -> x.answer() == PROVED).count(), r.toString());

        r = answered(Answer.FAILED, runner(requestReply(), 4, t0(any)).run());
        assertEquals(List.of(PROVED, Answer.FAILED, Answer.FAILED, Answer.FAILED, PROVED),
                r.results().stream().map(Result::answer).toList(), r.toString());
        assertEquals(2, r.result("T0", 3, 1).counterexample().length());

        r = answered(Answer.FAILED, runner(requestReply(), 1, t0(any), t1(L.lt(X)), t2(), t3()).run());
        c = r.result("T0", 1, 0).counterexample();
        assertEquals(Counterexample.Kind.NOT_ENTAILED, c.kind());
        assertTrue(c.values().get("l").compareTo(c.values().get("x")) >= 0, c.toString());
        assertEquals(1, r.results().stream().filter(x -> x.answer() == Answer.FAILED).count(), r.toString());
    }

    @Test
    void boundOf32Bits_fails() {
        SymBool bounded = L.lt(X).and(X.le(Integer.MAX_VALUE));
        Report r = answered(Answer.FAILED, runner(requestReply(), 1, t0(bounded), t1(bounded),
                Template.named("T2").state("Cl", State.of("R", X)).state("Sv", State.of("A", X))
                        .where(X.le(Integer.MAX_VALUE)).build(),
                Template.named("T3").state("Cl", State.of("R", X)).state("Sv", State.of("R", X))
                        .pending("Cl", Value.of("ack", X)).where(X.le(Integer.MAX_VALUE)).build()).run());
        assertEquals(BigInteger.valueOf(Integer.MAX_VALUE), r.result("T3", 1, 0).counterexample().values().get("x"));
    }

    @Test
    void emptyTemplate_isListedAndNotRun() {
        Template empty = Template.named("T9").state("Cl", State.of("S", X)).state("Sv", State.of("A", L))
                .where(X.lt(L).and(L.lt(X))).build();
        List<Template> all = new ArrayList<>(requestReplyTemplates());
        all.add(empty);
        Report r = answered(PROVED, runner(requestReply(), 1, all).run(), "EMPTY TEMPLATE T9");
        assertEquals(List.of("T9"), r.emptyTemplates());
        assertEquals(Answer.EMPTY_TEMPLATE, r.result("T9", 1, 0).answer());
        counts(r, 8, 8, 1, 4);
        r = answered(Answer.FAILED, runner(requestReply(), 1, empty).run());
        assertEquals(Answer.FAILED, r.initial().answer());
        counts(r, 0, 0, 1, 0);
    }

    @Test
    void looseParameter_isRefused() {
        SymInt y = SymInt.variable("y");
        for (Template t : List.of(t0(L.lt(X).and(L.lt(y))),
                Template.named("T0").state("Cl", State.of("S", y.times(2))).state("Sv", State.of("R", L)).build())) {
            Report r = answered(Answer.UNSUPPORTED, runner(requestReply(), 1, t).run(), "[y]", "T0");
            counts(r, 0, 0, 1, 0);
        }
        answered(Answer.UNSUPPORTED, runner(requestReply(), 1, at("P", State.of("S"))).run());
        answered(Answer.UNSUPPORTED, unscanned(one(State.of("s", X), s -> stop(), (s, v) -> s), 1,
                at("B", State.of("s", X))).run());
        answered(Answer.UNSUPPORTED, unscanned(chooseThenFail(2), 1, at("B", State.ERR)).run());
        assertThrows(IllegalArgumentException.class, () -> runner(requestReply(), 0, t2()));
    }

    @Test
    void codeOutsideTheFragment_isUnsupported() {
        State s0 = State.of("s", n(0));
        Template b = at("B", State.of("s", X));
        Operation a = choose(Value.of("a"), Value.of("b"));
        List<StateMachineProgram> programs = List.of(
                one(s0, s -> a, (s, v) -> {
                    throw new IllegalStateException("mine");
                }),
                one(s0, s -> a, (s, v) -> null),
                one(s0, s -> null, (s, v) -> s),
                one(s0, s -> {
                    throw new AssertionError("in operation");
                }, (s, v) -> s),
                one(s0, s -> a, (s, v) -> {
                    Symbolic.assume(s.get(0).gt(0));
                    return s;
                }),
                one(s0, s -> send("Q", Value.of("m")), (s, v) -> s),
                one(s0, s -> a, (s, v) -> State.of("s", X)),
                one(s0, s -> a, (s, v) -> {
                    Symbolic.eval(X.gt(0));
                    return s;
                }),
                one(s0, s -> a, (s, v) -> State.of("s")),
                one(s0, s -> Symbolic.eval(s.get(0).gt(0)) ? a : receive("m"), (s, v) -> s));
        for (int i = 0; i < programs.size(); i++) {
            int number = i;
            Report r = unscanned(programs.get(i), 1, b).run();
            assertEquals(Answer.UNSUPPORTED, r.answer(), () -> number + ": " + r);
        }
    }

    /** Code that catches or imitates what JMC throws; the assumption against it is not needed for "never proved". */
    @Test
    void haltsCaughtOrThrownByTheCode_areNeverProved() {
        State s0 = State.of("s", n(0));
        Template b = at("B", State.of("s", X));
        Operation a = choose(Value.of("a"), Value.of("b"));
        for (RuntimeException halt : List.of(HaltCheckerException.ok(), HaltCheckerException.timeout(),
                HaltTaskException.blocked(3L), HaltExecutionException.ok(),
                HaltExecutionException.reexecutionNeeded())) {
            Report r = unscanned(one(s0, s -> a, (s, v) -> {
                throw halt;
            }), 1, b).run();
            assertNotEquals(PROVED, r.answer(), halt + ": " + r);
        }
        ObligationRunner caught = unscanned(one(s0, s -> a, (s, v) -> {
            try {
                Symbolic.eval(s.get(0).gt(0));
            } catch (RuntimeException e) {
                return s;
            }
            return s;
        }), 1, b);
        answered(PROVED, caught.run());
        caught.onStrategy = s -> C5SolverSeam.injectUnknown(s, 1);
        answered(Answer.UNKNOWN, caught.run());
    }

    /** No text says PROVED without the assumption. */
    static void neverPlain(Report r) {
        String text = r + "\n" + r.answer() + "\n" + r.initial() + "\n" + r.results();
        assertFalse(java.util.regex.Pattern.compile("PROVED(?!, assuming that the code of every process)")
                .matcher(text).find(), text);
        assertEquals(r.answer() == PROVED ? Answer.ASSUMPTION : null, r.assumption());
        for (Result x : r.results()) {
            assertEquals(x.answer() == PROVED ? Answer.ASSUMPTION : null, x.assumption());
        }
    }

    /** The event is refused wherever it is raised, also if what follows it is caught. */
    @Test
    void foreignEvent_isUnsupported() {
        State s0 = State.of("s", n(0));
        Operation a = choose(Value.of("a"), Value.of("b"));
        Runnable random = () -> new JmcRandom().nextInt(2);
        Runnable caught = () -> {
            try {
                random.run();
            } catch (RuntimeException e) {
                // As if nothing had happened.
            }
        };
        Runnable lock = () -> new JmcReentrantLock().lock();
        Runnable spawn = () -> MpProcess.spawn("another", () -> { });
        List<StateMachineProgram> programs = List.of(
                one(s0, s -> a, (s, v) -> after(random, s)),
                one(s0, s -> a, (s, v) -> after(caught, s)),
                one(s0, s -> after(random, a), (s, v) -> s),
                one(s0, s -> a, (s, v) -> {
                    Symbolic.eval(s.get(0).gt(0));
                    return after(random, s);
                }),
                one(s0, s -> a, (s, v) -> after(lock, s)),
                one(s0, s -> a, (s, v) -> after(spawn, s)),
                // Not FAILED.
                one(s0, s -> a, (s, v) -> after(caught, State.ERR)));
        for (int i = 0; i < programs.size(); i++) {
            Report r = answered(Answer.UNSUPPORTED, unscanned(programs.get(i), 1, at("B", State.of("s", X))).run(),
                    // JMC refuses the random number itself, with another text; the others are named by the strategy.
                    i == 4 ? "the event WRITE_EVENT" : i == 5 ? "the event TASK_CREATED_EVENT"
                            : "REACTIVE_EVENT_RANDOM_VALUE");
            neverPlain(r);
        }
    }

    /** The scan takes all lambdas of this class for one interface together, so this is none. */
    private static List<Integer> firstLengths(Report r) {
        List<Integer> all = new ArrayList<>();
        for (Result x : r.results()) {
            all.add(x.lengths().firstKey());
        }
        return all;
    }

    static <T> T after(Runnable first, T result) {
        first.run();
        return result;
    }

    /** A call refused by name, as the agent puts it before a call that JMC does not model; no event, no fault. */
    @Test
    void refusedCall_isUnsupported() {
        State s0 = State.of("s", n(0));
        Operation a = choose(Value.of("a"), Value.of("b"));
        Runnable refused = () -> JmcRefusal.refuse("java.util.Random()");
        Runnable caught = () -> {
            try {
                refused.run();
            } catch (RuntimeException e) {
                // As if nothing had happened.
            }
        };
        List<StateMachineProgram> programs = List.of(
                one(s0, s -> a, (s, v) -> after(refused, s)),
                one(s0, s -> after(refused, a), (s, v) -> s),
                one(s0, s -> a, (s, v) -> after(caught, s)),
                one(s0, s -> after(caught, a), (s, v) -> s),
                // Not FAILED: the refused call may be the cause.
                one(s0, s -> a, (s, v) -> after(caught, State.ERR)),
                one(s0, s -> a, (s, v) -> {
                    caught.run();
                    JmcAssert.check(false);
                    return s;
                }),
                // Only in the second of the two executions.
                one(s0, s -> a, (s, v) -> v.kind().equals("b") ? after(caught, s) : s));
        for (StateMachineProgram p : programs) {
            Report r = answered(Answer.UNSUPPORTED, unscanned(p, 1, at("B", State.of("s", X))).run(),
                    "JMC refused a call of the program: not supported: java.util.Random()");
            assertEquals(Answer.UNSUPPORTED, r.results().get(0).answer());
            neverPlain(r);
        }
        // The record is of one check.
        answered(PROVED, runner(requestReply(), 1, requestReplyTemplates()).run());
    }

    /** x > 3 is asked with one possible outcome after x > 5, and with two after its negation. No false refusal. */
    @Test
    void forcedCondition_isNoDifference() {
        StateMachineProgram p = one(State.of("s0", n(0)), s -> choose(Value.of("a"), Value.of("b")), (s, v) -> {
            if (s.control().equals("s0")) {
                Symbolic.eval(s.get(0).gt(5));
                return State.of("s1", s.get(0));
            }
            return Symbolic.eval(s.get(0).gt(3)) ? s : State.of("s0", s.get(0));
        });
        Report r = answered(PROVED, unscanned(p, 2, at("B0", State.of("s0", X)), at("B1", State.of("s1", X)))
                .run());
        // From s0, for each of four pairs of answers: x > 5, 3 < x <= 5, x <= 3.
        assertEquals(12, r.result("B0", 2).executions(), r.toString());
    }

    @Test
    void fullTable_isUnknown() {
        ObligationRunner r = runner(requestReply(), 1, requestReplyTemplates());
        r.tableLimit = 3;
        neverPlain(answered(Answer.UNKNOWN, r.run(), "the table of the results of operation and next is full"));
        r.tableLimit = Transitions.LIMIT;
        answered(PROVED, r.run());
    }

    @Test
    void eventLimit_isUnknown() {
        String before = System.setProperty(JmcCheckerConfiguration.MAX_EVENTS_PROPERTY, "10");
        try {
            answered(Answer.UNKNOWN, runner(requestReply(), 1, requestReplyTemplates()).run());
        } finally {
            if (before == null) {
                System.clearProperty(JmcCheckerConfiguration.MAX_EVENTS_PROPERTY);
            } else {
                System.setProperty(JmcCheckerConfiguration.MAX_EVENTS_PROPERTY, before);
            }
        }
    }

    /** Unsupported up to C3. The executions do not depend on the order of the processes: as {@link #twoClients_4}. */
    @Test
    void serverIdFirst() {
        counts(answered(PROVED, runner(twoClients(true), 4, phasesModulo(4)).run()), 45, 54, 4, 12);
    }

    /** Each question in turn is not decided, also those of a revisit over conditions: never a proof. */
    @Test
    void serverIdFirst_undecidedQuestion_isUnknown() {
        int atARevisit = 0;
        for (int k = 0; ; k++) {
            int skip = k;
            ObligationRunner r = runner(twoClients(true), 4, phasesModulo(4));
            boolean[] injected = {false};
            r.onStrategy = s -> C5SolverSeam.injectUnknown(s, skip, () -> injected[0] = true);
            Report report = r.run();
            if (!injected[0]) {
                counts(answered(PROVED, report), 45, 54, 4, 12);
                break;
            }
            neverPlain(answered(Answer.UNKNOWN, report));
            atARevisit += report.toString().contains("for a backward revisit") ? 1 : 0;
        }
        assertTrue(atARevisit > 0, "no question of a revisit was reached");
    }

    @Test
    void idleAlone_fails() {
        Report r = answered(Answer.FAILED, runner(twoClients(false), 4, phases("II")).run());
        assertTrue(r.results().stream().anyMatch(x -> x.counterexample() != null
                && x.counterexample().kind() == Counterexample.Kind.NO_SHAPE_MATCH), r.toString());
    }

    // ------------------------------------------------------------------ must itself

    private static MustStrategy must(SymBool base, IterationListener l, Runnable program) throws JmcCheckerException {
        MustStrategy s = MustStrategy.create(1L, REPORT, "z3");
        s.setBaseConstraint(base);
        s.setIterationListener(l);
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> s).reportPath(REPORT)
                    .numIterations(100).build()).check(new JmcFunctionalTestTarget("c5", program::run));
        } catch (JmcCheckerException e) {
            throw new JmcCheckerException(e.getMessage() + " unknown=" + s.unknown() + " empty=" + s.emptyTemplate()
                    + " exhausted=" + s.exhausted() + " iterations=" + s.iterations() + " kind=" + s.failureKind());
        }
        return s;
    }

    @Test
    void unsatisfiableBase_isAnError() {
        int[] started = {0};
        String text = assertThrows(JmcCheckerException.class,
                () -> must(X.gt(0).and(X.lt(0)), null, () -> started[0]++)).getMessage();
        assertTrue(text.contains("must: nothing was checked: the base constraint"), text);
        assertTrue(text.endsWith("unknown=null empty=true exhausted=false iterations=0 kind=" + MpFailureKind.RULE),
                text);
        assertEquals(0, started[0]);
    }

    @Test
    void listener_isToldOnce_canStop_andMayNotThrow() throws Exception {
        Runnable program = () -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {
            Symbolic.assume(X.gt(0));
            Symbolic.eval(X.gt(1));
        }).await());
        List<Boolean> ends = new ArrayList<>();
        must(null, new IterationListener() {
            @Override
            public boolean iterationEnded(Finished f) {
                return JmcRefusal.inACheck();
            }

            @Override
            public void checkEnded() {
                ends.add(JmcRefusal.inACheck());
            }
        }, program);
        assertEquals(List.of(true), ends);
        List<IterationListener.Finished> told = new ArrayList<>();
        assertTrue(must(null, told::add, program).exhausted());
        assertEquals(List.of(0, 1, 2), told.stream().map(IterationListener.Finished::iteration).toList());
        assertEquals(List.of(false, false, true), told.stream().map(IterationListener.Finished::blocked).toList());
        assertEquals(List.of(2, 2, 1), told.stream().map(f -> f.path().size()).toList());
        assertTrue(told.stream().allMatch(f -> f.roles().containsValue("p")));

        MustStrategy stopped = must(null, f -> false, program);
        assertEquals(1, stopped.iterations());
        assertFalse(stopped.exhausted());
        String text = assertThrows(JmcCheckerException.class, () -> must(null, f -> {
            throw new StackOverflowError("mine");
        }, program)).getMessage();
        assertTrue(text.contains("the listener of the iterations failed"), text);
    }

    // ------------------------------------------------------------------ the examples of TS.md

    @Test
    void requestAndReply() {
        Report r = answered(PROVED, runner(requestReply(), 1, requestReplyTemplates()).run());
        counts(r, 8, 8, 1, 4);
        assertEquals("T0", r.initial().template());
        r = answered(PROVED, runner(requestReply(), 4, t0(L.lt(X))).run());
        counts(r, 5, 5, 4, 1);
        assertEquals(List.of(1, 2, 4, 3, 0), firstLengths(r));
        for (int k = 1; k <= 3; k++) {
            answered(Answer.FAILED, runner(requestReply(), k, t0(L.lt(X))).run());
        }
    }

    @Test
    void twoClients_1() {
        counts(answered(PROVED, runner(twoClients(false), 1, phasesModulo(1)).run()), 45, 46, 1, 28);
    }

    @Test
    void twoClients_2() {
        counts(answered(PROVED, runner(twoClients(false), 2, phasesModulo(2)).run()), 42, 45, 2, 18);
    }

    @Test
    void twoClients_4() {
        counts(answered(PROVED, runner(twoClients(false), 4, phasesModulo(4)).run()), 45, 54, 4, 12);
    }

    @Test
    void tokenBetweenTwo() {
        counts(answered(PROVED, runner(token(), 1, tokenTemplates()).run()), 8, 8, 1, 4);
        Report r = answered(PROVED, runner(token(), 4, tokenTemplates().get(0)).run());
        counts(r, 5, 5, 4, 1);
        assertEquals(List.of(1, 2, 4, 3, 0), firstLengths(r));
    }

    // ------------------------------------------------------------------ matching and other operations

    /** Two messages of equal shape; after one step they are the ones of the template in exchanged order. */
    @Test
    void exchangedMessages_areMatched() {
        SymInt y = SymInt.variable("y");
        // Reads one of two numbers and sends it back: the pending messages are the same set again.
        StateMachineProgram p = one(State.of("e"), s -> s.control().equals("e") ? receive("m") : send("P",
                Value.of("m", s.get(0))), (s, v) -> s.control().equals("e") ? State.of("h", v.get(0)) : State.of("e"));
        Template two = Template.named("two").state("P", State.of("e")).pending("P", Value.of("m", X))
                .pending("P", Value.of("m", y)).where(X.lt(y)).build();
        Report r = unscanned(p, 2, two, at("start", State.of("e"))).run();
        assertEquals(PROVED, r.result("two", 2).answer(), r.toString());
        assertEquals(2, r.result("two", 2).executionsOfLength(2), r.toString());
        assertEquals("start", r.initial().template());
        answered(PROVED, r);
        assertEquals(2, Matcher.conditions(two.states(), List.of(new InFlight("P", Value.of("m", n(2))),
                new InFlight("P", Value.of("m", n(1)))), two).size());
        assertEquals(SymBool.of(true), Matcher.anyOf(Matcher.conditions(two.states(), List.of(
                new InFlight("P", Value.of("m", n(2))), new InFlight("P", Value.of("m", n(1)))), two)));
        assertEquals(SymBool.of(false), Matcher.anyOf(Matcher.conditions(two.states(), List.of(
                new InFlight("P", Value.of("m", n(2))), new InFlight("P", Value.of("m", n(2)))), two)));
    }

    /** A term that is no variable, and a parameter that occurs twice, give equations. */
    @Test
    void compoundComponents_areEquations() {
        Template t = at("t", State.of("s", X, X.plus(1), X));
        assertEquals(SymBool.of(true), Matcher.anyOf(Matcher.conditions(at("e", State.of("s", n(1), n(2), n(1)))
                .states(), List.of(), t)));
        for (State wrong : List.of(State.of("s", n(1), n(1), n(1)), State.of("s", n(1), n(2), n(2)))) {
            assertEquals(SymBool.of(false),
                    Matcher.anyOf(Matcher.conditions(at("e", wrong).states(), List.of(), t)));
        }
    }

    /** A non-blocking receive reads nothing or each message; a process with a stop state ends early. */
    @Test
    void nonBlockingReceive_andStop() {
        StateMachineProgram p = one(State.of("s", n(0)), s -> s.control().equals("s") ? tryReceive("m") : stop(),
                (s, v) -> v.isBottom() ? s : State.of("end"));
        Template b = Template.named("B").state("P", State.of("s", X)).pending("P", Value.of("m", L)).build();
        Template free = at("S", State.of("s", X));
        Report r = answered(PROVED, unscanned(p, 2, b, free, at("E", State.of("end"))).run());
        // From B: nothing twice; nothing, then the message; the message, then the end.
        assertEquals(3, r.result("B", 2).executions(), r.toString());
        assertEquals(1, r.result("B", 2).executionsOfLength(1), r.toString());
        assertNull(r.result("B", 2).reason());
        Report wrong = answered(Answer.FAILED, unscanned(p, 2, b, free).run());
        List<Step> steps = wrong.result("B", 2).counterexample().fragment();
        assertNotNull(steps);
        assertEquals(List.of("env", "P", "P"), steps.stream().map(Step::process).toList(), wrong.toString());
    }
}
