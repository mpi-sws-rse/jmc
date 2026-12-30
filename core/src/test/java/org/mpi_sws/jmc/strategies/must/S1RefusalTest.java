package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.google.gson.JsonArray;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcRuntimeUtils;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;
import org.mpi_sws.jmc.strategies.mp.GraphReplayStrategy;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpRecordingStrategy;
import org.mpi_sws.jmc.strategies.trust.Event;
import org.mpi_sws.jmc.strategies.trust.EventFactory;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;
import java.util.function.LongFunction;

/**
 * Which symbolic events are refused, by whom, and that a refusal comes before any change of the graph (DESIGN-P1,
 * sections 7 and 8). The new event type is looked up by its name, so that the tests of the four older types also
 * compile, and fail, on a version without the refusals.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1RefusalTest {

    private static final String REPORT = "build/test-results/s1-refusal";
    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final String CONSTRAINT = "MP_CONSTRAINT_EVENT";
    private static final List<String> LEGACY =
            List.of("SYMBOLIC_EVENT", "SYMB_ASSERT_EVENT", "SYMB_ASSUME_EVENT", "SYMB_ARTH_EVENT");

    /** A message. */
    record Num(int n) implements MpMessage {}

    // ------------------------------------------------------------------ running

    /** One run: the exception of the checker, and the state of the strategy around the raised event. */
    static final class Run {
        MustStrategy strategy;
        Throwable thrown;
        /** The strategy's state just before the event and just after its delivery, one pair for each time. */
        final List<String> before = new ArrayList<>();
        final List<String> after = new ArrayList<>();
        Object answer;
        Throwable atCaller;

        String text() {
            return "thrown=" + chain(thrown) + " kind=" + strategy.failureKind() + " iterations="
                    + strategy.iterations() + " exhausted=" + strategy.exhausted() + " caller=" + chain(atCaller)
                    + " answer=" + answer;
        }
    }

    static String chain(Throwable t) {
        StringBuilder sb = new StringBuilder();
        int depth = 0;
        for (Throwable x = t; x != null && depth++ < 10; x = x.getCause()) {
            sb.append(x.getClass().getSimpleName()).append(": ").append(x.getMessage()).append(" | ");
        }
        return t == null ? "none" : sb.toString();
    }

    /** The type; if it does not exist, an error whose text does not hold the name, which the tests look for. */
    static JmcRuntimeEvent.Type type(String name) {
        for (JmcRuntimeEvent.Type t : JmcRuntimeEvent.Type.values()) {
            if (t.name().equals(name)) {
                return t;
            }
        }
        throw new AssertionError("the event type of this test does not exist");
    }

    static Object field(MustStrategy s, String name) {
        try {
            Field f = MustStrategy.class.getDeclaredField(name);
            f.setAccessible(true);
            return f.get(s);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    /** The graph with its stamps, the positions, the stack, the answers and the held and parked events. */
    static String state(MustStrategy s) {
        Graph g = (Graph) field(s, "graph");
        return g.nodesByStamp() + " pos=" + field(s, "pos") + " stack=" + ((Collection<?>) field(s, "stack")).size()
                + " answers=" + ((Map<?, ?>) field(s, "answers")).size() + " held="
                + ((Map<?, ?>) field(s, "deferred")).size() + " parked=" + ((Map<?, ?>) field(s, "parked")).size();
    }

    /** Raises the event as an API method does: deliver, then yield. */
    static void raise(Run r, JmcRuntimeEvent event) {
        r.before.add(state(r.strategy));
        try {
            r.answer = JmcRuntime.updateEventAndYield(event);
            r.after.add(state(r.strategy));
        } catch (Throwable t) {
            r.atCaller = t;
            r.after.add(state(r.strategy));
            throw t;
        }
    }

    static JmcRuntimeEvent event(String type, boolean withFormula) {
        return event(type, JmcRuntime.currentTask(), withFormula);
    }

    static JmcRuntimeEvent event(String type, long task, boolean withFormula) {
        JmcRuntimeEvent.Builder b = new JmcRuntimeEvent.Builder().type(type(type)).taskId(task);
        if (withFormula) {
            b.param("booleanFormula", new JmcBooleanFormula()).param("formula", "not a formula");
        }
        return b.build();
    }

    static Throwable check(SchedulingStrategy s, String name, String strategy, JmcFunctionalTestTarget.Target t) {
        try {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy)
                    .strategyConstructor(c -> s).numIterations(50).timeout(Duration.ofSeconds(40)).seed(1L)
                    .reportPath(REPORT).build()).check(new JmcFunctionalTestTarget(name, t));
            return null;
        } catch (Throwable x) {
            return x;
        }
    }

    interface Body {
        void run(Run r);
    }

    static Run must(MustStrategy s, String name, Body body) {
        Run r = new Run();
        r.strategy = s;
        r.thrown = check(s, name, "must", () -> body.run(r));
        System.out.println("S1 " + name + " " + r.text());
        return r;
    }

    static Run must(String name, Body body) {
        return must(new MustStrategy(1L, REPORT), name, body);
    }

    /** The run ended with an error that names the type, and nothing had changed when it was raised. */
    static void refused(String type, Run r) {
        assertNotNull(r.thrown, type + ": the run reported no error; " + r.text());
        assertTrue(chain(r.thrown).contains(type), type + " is not named: " + r.text());
        assertFalse(chain(r.thrown).contains("NullPointerException"), r.text());
        // Not asserted: exhausted(). It says that no work was left, also after an error (see mbox_thePrecedent).
        assertFalse(r.before.isEmpty(), "the event was never raised: " + r.text());
        assertEquals(r.before, r.after, type + " changed the state of the strategy");
        assertEquals(MpFailureKind.RULE, r.strategy.failureKind(), "a refusal is not a failure of the program: "
                + r.text());
    }

    /** One process raises the event, and nothing else happens. */
    private static Body inProcess(String type, boolean withFormula) {
        return r -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> raise(r, event(type, withFormula))).await());
    }

    private static Body inMain(String type, boolean withFormula) {
        return r -> MpProcess.runMain(() -> raise(r, event(type, withFormula)));
    }

    // ------------------------------------------------------------------ D1, D2, D3: the four older types

    @Test
    void symbolicEvent_inAProcess() {
        refused("SYMBOLIC_EVENT", must("symbolic-process", inProcess("SYMBOLIC_EVENT", true)));
    }

    @Test
    void symbAssertEvent_inAProcess() {
        refused("SYMB_ASSERT_EVENT", must("assert-process", inProcess("SYMB_ASSERT_EVENT", true)));
    }

    @Test
    void symbAssumeEvent_inAProcess() {
        refused("SYMB_ASSUME_EVENT", must("assume-process", inProcess("SYMB_ASSUME_EVENT", true)));
    }

    @Test
    void symbArthEvent_inAProcess() {
        refused("SYMB_ARTH_EVENT", must("arth-process", inProcess("SYMB_ARTH_EVENT", true)));
    }

    @Test
    void legacyEvents_inMain_withoutParameters() {
        for (String t : LEGACY) {
            refused(t, must("main-" + t, inMain(t, false)));
        }
    }

    /** The API that raises {@code SYMBOLIC_EVENT}. */
    @Test
    void symEvent_theApi() {
        Run r = must("SymEvent", x -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {
            x.before.add(state(x.strategy));
            try {
                JmcRuntimeUtils.SymEvent(new JmcBooleanFormula());
            } finally {
                x.after.add(state(x.strategy));
            }
        }).await()));
        refused("SYMBOLIC_EVENT", r);
    }

    /** The API that raises {@code SYMB_ASSERT_EVENT}, which unboxes the answer. */
    @Test
    void jmcAssertOnAFormula_theApi() {
        for (boolean message : new boolean[] {false, true}) {
            Run r = must("JmcAssert-" + message, x -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {
                x.before.add(state(x.strategy));
                try {
                    if (message) {
                        JmcAssert.check(new JmcBooleanFormula(), "m");
                    } else {
                        JmcAssert.check(new JmcBooleanFormula());
                    }
                } finally {
                    x.after.add(state(x.strategy));
                }
            }).await()));
            refused("SYMB_ASSERT_EVENT", r);
        }
    }

    /**
     * After a send and before another: the graph has the first send only. The second program raises the event only in
     * the second iteration, behind a replayed choice.
     */
    private static void betweenSends(String type) {
        Run r = must("between-" + type, x -> MpProcess.runMain(() -> {
            MpProcess.Handle q = MpProcess.spawn("q", () -> { });
            MpProcess.spawn("p", () -> {
                Channel.send(ASYN, q.tid(), new Num(1));
                raise(x, event(type, true));
                Channel.send(ASYN, q.tid(), new Num(2));
            }).await();
            q.await();
        }));
        refused(type, r);
        assertTrue(r.after.get(0).contains("Num[n=1]") && !r.after.get(0).contains("Num[n=2]"), r.after.toString());

        Run late = must("late-" + type, x -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {
            if (Nondet.chooseIndex(2) == 1) {
                raise(x, event(type, true));
            }
        }).await()));
        refused(type, late);
        assertEquals(1, late.before.size(), "raised in the second iteration only");
        assertEquals(1, late.strategy.distinctCompleteGraphs(), "the first iteration is counted, the refused one not");
    }

    @Test
    void legacyEvents_betweenSends_andBehindAReplay() {
        LEGACY.forEach(S1RefusalTest::betweenSends);
    }

    /** The program catches the refusal and goes on: the run must still end with it. */
    private static void swallowed(String type) {
        Run r = must("swallowed-" + type, x -> MpProcess.runMain(() -> {
            MpProcess.Handle q = MpProcess.spawn("q", () -> { });
            MpProcess.spawn("p", () -> {
                try {
                    raise(x, event(type, true));
                } catch (Throwable t) {
                    // the program goes on
                }
                Channel.send(ASYN, q.tid(), new Num(2));
            }).await();
            q.await();
        }));
        assertNotNull(r.thrown, "a swallowed refusal of " + type + " was forgotten: " + r.text());
        assertTrue(chain(r.thrown).contains(type), r.text());
        assertEquals(0, r.strategy.distinctCompleteGraphs(), "the refused iteration is not counted: " + r.text());
    }

    @Test
    void legacyEvents_swallowedByTheProgram() {
        LEGACY.forEach(S1RefusalTest::swallowed);
    }

    // ------------------------------------------------------------------ D4: trust is unchanged

    @Test
    void trust_translatesTheOlderTypesAsBefore() {
        JmcBooleanFormula f = new JmcBooleanFormula();
        for (String t : LEGACY) {
            List<Event> events = EventFactory.fromRuntimeEvent(new JmcRuntimeEvent.Builder().type(type(t))
                    .taskId(3L).param("booleanFormula", f).build());
            if (t.equals("SYMBOLIC_EVENT")) {
                assertEquals(1, events.size());
                assertEquals(Event.Type.SYMBOLIC, events.get(0).getType());
                Object carried = events.get(0).getAttribute("booleanFormula");
                assertTrue(carried == f, "the formula itself is carried");
            } else {
                assertEquals(List.of(), events, t);
            }
        }
    }

    // ------------------------------------------------------------------ D5: the new type under must

    @Test
    void constraintEvent_inAProcess() {
        refused(CONSTRAINT, must("constraint-process", inProcess(CONSTRAINT, true)));
    }

    @Test
    void constraintEvent_withoutParameters_andInMain() {
        refused(CONSTRAINT, must("constraint-bare", inProcess(CONSTRAINT, false)));
        refused(CONSTRAINT, must("constraint-main", inMain(CONSTRAINT, true)));
        refused(CONSTRAINT, must("constraint-main-bare", inMain(CONSTRAINT, false)));
    }

    @Test
    void constraintEvent_betweenSends_andBehindAReplay() {
        betweenSends(CONSTRAINT);
    }

    @Test
    void constraintEvent_swallowedByTheProgram() {
        swallowed(CONSTRAINT);
    }

    // ------------------------------------------------------------------ D6, D7: the other strategies

    /** Runs a program of main alone, which raises the event, under a strategy; the exception, or {@code null}. */
    private static Throwable underStrategy(String strategy, SchedulingStrategy own, String type) {
        JmcCheckerConfiguration.Builder b = new JmcCheckerConfiguration.Builder().strategyType(strategy)
                .numIterations(1).seed(7L).reportPath(REPORT);
        if (own != null) {
            b.strategyConstructor(c -> own);
        }
        Throwable thrown = null;
        try {
            new JmcModelChecker(b.build()).check(new JmcFunctionalTestTarget(strategy + "-" + type, () -> {
                if (type != null) {
                    JmcRuntime.updateEventAndYield(new JmcRuntimeEvent.Builder().type(type(type))
                            .taskId(JmcRuntime.currentTask()).build());
                }
            }));
        } catch (Throwable t) {
            thrown = t;
        }
        System.out.println("S1 strategy=" + strategy + (own == null ? "" : "/" + own.getClass().getSimpleName())
                + " type=" + type + " thrown=" + chain(thrown));
        return thrown;
    }

    /** All names of the factory but {@code must} and the three of {@code jmt}, which do not run without the agent. */
    private static final List<String> OTHERS = List.of("random", "mp-random", "mp-state", "pct", "fair-pct", "trust",
            "pestor", "abs-dag-estimation", "fj-pestor", "trust-estimation", "wg-trust-estimation", "testor");

    @Test
    void constraintEvent_underEveryNamedStrategy() {
        List<String> accepted = new ArrayList<>();
        for (String s : OTHERS) {
            Throwable t = underStrategy(s, null, CONSTRAINT);
            if (t == null || !chain(t).contains(CONSTRAINT)) {
                accepted.add(s + " -> " + chain(t));
            }
        }
        assertEquals(List.of(), accepted, "strategies that did not refuse the type by name");
    }

    /** {@code jmt} needs the agent to run, so the event is given to the strategy itself. */
    @Test
    void constraintEvent_givenToJmt() {
        for (boolean wellBehaved : new boolean[] {false, true}) {
            Throwable t = null;
            try {
                new JmtStrategy(wellBehaved).updateEvent(event(CONSTRAINT, 1L, false));
            } catch (Throwable x) {
                t = x;
            }
            assertTrue(t instanceof JmcUnsupportedEventException && chain(t).contains(CONSTRAINT), chain(t));
        }
    }

    /** The control of the test above: without the event the same strategies report nothing about it. */
    @Test
    void noEvent_underEveryNamedStrategy() {
        for (String s : OTHERS) {
            assertFalse(chain(underStrategy(s, null, null)).contains("_EVENT"), s);
        }
    }

    private static final String EMPTY_GRAPH = "[{\"name\":\"main\",\"events\":[{\"e\":\"BEGIN\"},{\"e\":\"END\"}]}]";

    private static SchedulingStrategy recording() {
        return new MpRecordingStrategy(1L, REPORT, List.of("a"), List.of("a"));
    }

    private static SchedulingStrategy replay() {
        JsonArray graph = JsonParser.parseString(EMPTY_GRAPH).getAsJsonArray();
        return new GraphReplayStrategy(graph, 1L, REPORT);
    }

    @Test
    void constraintEvent_underRecordingReplayAndCoverage() throws Exception {
        for (SchedulingStrategy s : List.of(recording(), replay())) {
            Throwable t = underStrategy("mp-random", s, CONSTRAINT);
            assertTrue(t != null && chain(t).contains(CONSTRAINT), s.getClass().getSimpleName() + ": " + chain(t));
        }
        SchedulingStrategy coverage = new MeasureGraphCoverageStrategy(new MpRandomSchedulingStrategy(1L, REPORT),
                MeasureGraphCoverageStrategyConfig.builder().recordPath(REPORT).recordPerIteration().build());
        Throwable t = underStrategy("random", coverage, CONSTRAINT);
        assertTrue(t != null && chain(t).contains(CONSTRAINT), "coverage: " + chain(t));
    }

    /** The last row but one of the table in section 7. */
    @Test
    void legacyEvents_underRecording() {
        for (String type : LEGACY) {
            Throwable t = underStrategy("mp-random", recording(), type);
            assertTrue(t != null && chain(t).contains(type), type + ": " + chain(t));
        }
    }

    /** All four, under the three strategies of messages other than {@code must}; also if the program catches it. */
    @Test
    void legacyEvents_underMpRandomRecordingAndReplay() {
        List<String> accepted = new ArrayList<>();
        for (String type : LEGACY) {
            for (SchedulingStrategy s : List.of(new MpRandomSchedulingStrategy(1L, REPORT), recording(), replay())) {
                String name = s.getClass().getSimpleName();
                String want = type + " is not supported by " + name;
                Throwable t = underStrategy("mp-random", s, type);
                if (!chain(t).contains(want)) {
                    accepted.add(name + " " + type + " -> " + chain(t));
                }
            }
            for (SchedulingStrategy s : List.of(new MpRandomSchedulingStrategy(1L, REPORT), recording(), replay())) {
                Throwable t = check(s, "swallowed-" + type, "mp-random", () -> {
                    try {
                        JmcRuntime.updateEventAndYield(event(type, false));
                    } catch (Throwable x) {
                        // the program goes on
                    }
                });
                if (!chain(t).contains(type)) {
                    accepted.add("swallowed: " + s.getClass().getSimpleName() + " " + type + " -> " + chain(t));
                }
            }
        }
        assertEquals(List.of(), accepted);
    }

    /** The same in a receive guard: the error names the type, whichever of the two processes comes first. */
    @Test
    void legacyEvents_inAGuard_underMpRandomAndRecording() {
        List<String> wrong = new ArrayList<>();
        for (String type : LEGACY) {
            for (boolean record : new boolean[] {false, true}) {
                for (long seed = 1; seed <= 6; seed++) {
                    boolean[] evaluated = new boolean[1];
                    SchedulingStrategy s = record
                            ? new MpRecordingStrategy(seed, REPORT, List.of("receiver", "sender"), List.of("receiver"))
                            : new MpRandomSchedulingStrategy(seed, REPORT);
                    Throwable t = check(s, "guard-" + type, "mp-random", () -> MpProcess.runMain(() -> {
                        MpProcess.Handle receiver = MpProcess.spawn("receiver", () -> Channel.recv(ASYN, m -> {
                            evaluated[0] = true;
                            JmcRuntime.updateEventAndYield(event(type, 2L, false));
                            return true;
                        }));
                        MpProcess.spawn("sender", () -> Channel.send(ASYN, receiver.tid(), new Num(1))).await();
                        receiver.await();
                    }));
                    if (!evaluated[0] || !chain(t).contains(type)) {
                        wrong.add(type + " record=" + record + " seed=" + seed + ": " + chain(t));
                    }
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** The last row of the table in section 7, read as "the event" of the row before it. */
    @Test
    void symbolicEvent_underReplayAndMpRandom() {
        List<String> accepted = new ArrayList<>();
        for (SchedulingStrategy s : List.of(replay(), new MpRandomSchedulingStrategy(1L, REPORT))) {
            Throwable t = underStrategy("mp-random", s, "SYMBOLIC_EVENT");
            if (t == null || !chain(t).contains("SYMBOLIC_EVENT")) {
                accepted.add(s.getClass().getSimpleName() + " -> " + chain(t));
            }
        }
        assertEquals(List.of(), accepted, "strategies that did not refuse the type by name");
    }

    // ------------------------------------------------------------------ D8: inside a guard

    /** A receive whose guard raises the event, once with a message there, once with the message coming later. */
    private static void inGuard(String type) {
        for (boolean receiverFirst : new boolean[] {false, true}) {
            Run r = must("guard-" + type + "-" + receiverFirst, x -> MpProcess.runMain(() -> {
                MpProcess.Pending receiver = MpProcess.create("receiver");
                Runnable receive = () -> Channel.recv(ASYN, m -> {
                    x.before.add("raised");
                    // The receiver is task 2. The scheduler's thread, which may run the guard, has no current task.
                    JmcRuntime.updateEventAndYield(event(type, 2L, true));
                    return true;
                });
                MpProcess.Handle r1 = receiverFirst ? receiver.start(receive) : null;
                MpProcess.Handle sender = MpProcess.spawn("sender",
                        () -> Channel.send(ASYN, receiver.tid(), new Num(1)));
                sender.await();
                MpProcess.Handle r2 = r1 != null ? r1 : receiver.start(receive);
                r2.await();
            }));
            assertFalse(r.before.isEmpty(), "the guard was not evaluated: " + r.text());
            assertNotNull(r.thrown, type + " in a guard was accepted: " + r.text());
            assertTrue(chain(r.thrown).contains(type), type + " in a guard is not named: " + r.text());
        }
    }

    @Test
    void symbolicEvent_inAGuard() {
        inGuard("SYMBOLIC_EVENT");
    }

    @Test
    void constraintEvent_inAGuard() {
        inGuard(CONSTRAINT);
    }

    /**
     * The older API in a guard: the run ends with an error that names the type. On the scheduler's thread, which
     * evaluates the guard if the receiver waits already, that API finds no current task and raises no event: then the
     * error says so.
     */
    @Test
    void symEvent_inAGuard_isNeverAccepted() {
        for (boolean receiverFirst : new boolean[] {false, true}) {
            Run r = must("guard-SymEvent-" + receiverFirst, x -> MpProcess.runMain(() -> {
                MpProcess.Pending receiver = MpProcess.create("receiver");
                Runnable receive = () -> Channel.recv(ASYN, m -> {
                    x.before.add("raised");
                    return JmcRuntimeUtils.SymEvent(new JmcBooleanFormula()) || true;
                });
                MpProcess.Handle early = receiverFirst ? receiver.start(receive) : null;
                MpProcess.spawn("sender", () -> Channel.send(ASYN, receiver.tid(), new Num(1))).await();
                (early != null ? early : receiver.start(receive)).await();
            }));
            assertFalse(r.before.isEmpty(), "the guard was not evaluated: " + r.text());
            assertNotNull(r.thrown, "accepted: " + r.text());
            String named = receiverFirst ? "No current task" : "the legacy symbolic event SYMBOLIC_EVENT";
            assertTrue(chain(r.thrown).contains(named), "not named: " + r.text());
        }
    }

    // ------------------------------------------------------------------ D9: the other modes of must

    /** A split control that never splits. */
    private static final class NoSplit implements MustStrategy.SplitControl {
        int outcomes;

        @Override
        public int splitThreshold() {
            return 1_000_000;
        }

        @Override
        public void outcome(boolean blocked, GraphCanon canon, LongFunction<String> names) {
            outcomes++;
        }

        @Override
        public boolean atBoundary(MustStrategy.SplitView view) {
            return false;
        }

        @Override
        public void segmentDone(MustStrategy.Segment segment) {}

        @Override
        public OptionalInt nextItem() {
            return OptionalInt.empty();
        }
    }

    private static MustStrategy withProperty(String property) {
        String old = System.getProperty(property);
        System.setProperty(property, "true");
        try {
            return new MustStrategy(1L, REPORT);
        } finally {
            if (old == null) {
                System.clearProperty(property);
            } else {
                System.setProperty(property, old);
            }
        }
    }

    private static void inOtherModes(String type) {
        Body one = inProcess(type, true);
        MustStrategy memory = withProperty("jmc.must.memory");
        assertEquals(true, field(memory, "memory"), "the mode is on");
        refused(type, must(memory, "memory-" + type, one));
        MustStrategy ownership = withProperty("jmc.must.ownership");
        assertEquals(true, field(ownership, "ownership"), "the mode is on");
        refused(type, must(ownership, "ownership-" + type, one));

        MustStrategy asErr = new MustStrategy(1L, REPORT);
        asErr.setAssertionsAsErr(true);
        refused(type, must(asErr, "assertionsAsErr-" + type, one));

        MustStrategy export = new MustStrategy(1L, REPORT, List.of("p"), List.of("p"));
        refused(type, must(export, "export-" + type, one));

        MustStrategy split = new MustStrategy(1L, REPORT);
        NoSplit control = new NoSplit();
        split.setSplitControl(control);
        refused(type, must(split, "split-" + type, one));
        assertEquals(0, control.outcomes, "a refused iteration has no outcome");

        MustStrategy declarations = new MustStrategy(1L, REPORT);
        declarations.recordDeclarations();
        refused(type, must(declarations, "declarations-" + type, one));
    }

    @Test
    void legacyEvents_inTheOtherModes() {
        LEGACY.forEach(S1RefusalTest::inOtherModes);
    }

    @Test
    void constraintEvent_inTheOtherModes() {
        inOtherModes(CONSTRAINT);
    }

    // ------------------------------------------------------------------ D10: a cutoff run

    /** A cutoff run of one process that raises the event; a JVM has one such run. */
    static final class CutoffMain {
        private CutoffMain() {}

        /**
         * Runs it and prints the verdict.
         *
         * @param args the event type
         */
        public static void main(String[] args) {
            String out;
            try {
                CutoffRun.Result r = CutoffRun.run(() -> MpProcess.create("p").start(() ->
                        JmcRuntime.updateEventAndYield(event(args[0], true))),
                        CutoffRun.Options.defaults().withReportPath(REPORT + "/cutoff-" + args[0]));
                out = r.verdict().kind() + " " + r.verdict().reason() + " " + r.verdict().detail();
            } catch (Throwable t) {
                out = "threw " + chain(t);
            }
            System.out.println("S1-CUTOFF " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    @Test
    void cutoffRun_refusesAllFive() throws Exception {
        List<String> all = new ArrayList<>(LEGACY);
        all.add(CONSTRAINT);
        for (String t : all) {
            assertEquals("UNKNOWN FOREIGN_EVENT " + t, cutoff(CutoffMain.class, t));
        }
    }

    /** A bounded check of the declarations of the same program; it shares the one run of a JVM with the cutoff run. */
    static final class DeclarationMain {
        private DeclarationMain() {}

        /**
         * Runs it and prints the outcome.
         *
         * @param args the event type
         */
        public static void main(String[] args) {
            String out;
            try {
                DeclarationCheck r = CutoffRun.checkDeclarations(() -> MpProcess.create("p").start(() -> {
                    MpProcess.checkpoint(1);
                    JmcRuntime.updateEventAndYield(event(args[0], true));
                }), CutoffRun.Options.defaults().withReportPath(REPORT + "/declarations-" + args[0]), 3);
                out = r.outcome() + " " + r.stop().reason() + " " + r.stop().detail();
            } catch (Throwable t) {
                out = "threw " + chain(t);
            }
            System.out.println("S1-CUTOFF " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    /**
     * The check of the declarations gives no answer for a program with a symbolic condition. The reason is this one
     * without a Java agent, as here; with an agent the event is not refused, and by reading the check is still
     * incomplete, because of the agent.
     */
    @Test
    void declarationCheck_refusesAllFive() throws Exception {
        List<String> all = new ArrayList<>(LEGACY);
        all.add(CONSTRAINT);
        for (String t : all) {
            assertEquals("INCOMPLETE FOREIGN_EVENT " + t, cutoff(DeclarationMain.class, t));
        }
    }

    /** Runs a main class that prints one line {@code S1-CUTOFF <result>} in a JVM of its own; the result. */
    static String cutoff(Class<?> main, String argument) throws Exception {
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), main.getName(), argument)
                .redirectErrorStream(true).start();
        String out = output(p);
        String prefix = "S1-CUTOFF ";
        String result = out.lines().filter(l -> l.startsWith(prefix)).map(l -> l.substring(prefix.length()))
                .findFirst().orElse("no result\n" + out);
        System.out.println("S1 cutoff run " + argument + ": " + result);
        return result;
    }

    static String output(Process p) throws IOException, InterruptedException {
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (!p.waitFor(60, TimeUnit.SECONDS)) {
            p.destroyForcibly();
            fail("the child did not end");
        }
        return out;
    }

    /** The refusal that {@code must} had before: the symbolic ones have its shape. */
    @Test
    void mbox_thePrecedent() {
        Run r = must("mbox", x -> MpProcess.runMain(() -> {
            MpProcess.Handle q = MpProcess.spawn("q", () -> { });
            MpProcess.spawn("p", () -> Channel.send(CommunicationModel.MBOX, q.tid(), new Num(1))).await();
            q.await();
        }));
        assertTrue(chain(r.thrown).contains("MBOX"), r.text());
        assertEquals(MpFailureKind.RULE, r.strategy.failureKind(), r.text());
        assertEquals(0, r.strategy.distinctCompleteGraphs(), r.text());
        assertTrue(r.strategy.exhausted(), "nothing was left to explore: " + r.text());
    }

    /** The control of this class: the same harness reports no error for a program without a symbolic event. */
    @Test
    void control_withoutTheEvent_theRunIsComplete() {
        Run r = must("control", x -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {
            Nondet.chooseIndex(2);
        }).await()));
        assertNull(r.thrown, r.text());
        assertTrue(r.strategy.exhausted());
        assertEquals(2, r.strategy.distinctCompleteGraphs());
    }
}
