package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.summary.SetIndex;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.TimeUnit;

/** The calls that evaluate symbolic conditions: {@code must} refuses each with the reason (DESIGN-P1, 8). */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1SymbolicApiTest {

    private static final String REPORT = "build/test-results/s1-api";
    private static final String PREFIX = "a symbolic condition (MP_CONSTRAINT_EVENT) ";
    private static final CommunicationModel ASYN = CommunicationModel.ASYN;

    /** A message. */
    record Num(int n) implements MpMessage {}

    private static SymBool positive() {
        return SymInt.variable("x").gt(0);
    }

    private static S1RefusalTest.Body process(Runnable body) {
        return r -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> {
            r.before.add(S1RefusalTest.state(r.strategy));
            try {
                body.run();
            } finally {
                r.after.add(S1RefusalTest.state(r.strategy));
            }
        }).await());
    }

    private static void refusedWith(String reason, S1RefusalTest.Run r) {
        S1RefusalTest.refused("MP_CONSTRAINT_EVENT", r);
        assertTrue(S1RefusalTest.chain(r.thrown).contains(PREFIX + reason), "expected \"" + reason + "\": " + r.text());
    }

    @Test
    void everyCall_isRefused() {
        List<Runnable> calls = List.of(() -> Symbolic.eval(positive()), () -> Symbolic.check(positive()),
                () -> Symbolic.check(positive(), "m"), () -> Symbolic.assume(positive()),
                () -> Symbolic.eval(SymInt.variable("x").lt(SymInt.variable("x").plus(1))),
                () -> Symbolic.eval(positive().or(SymBool.of(true))));
        for (int i = 0; i < calls.size(); i++) {
            refusedWith("is not supported yet by must", S1RefusalTest.must("call-" + i, process(calls.get(i))));
        }
    }

    @Test
    void main_isNamed() {
        S1RefusalTest.Run r = S1RefusalTest.must("eval-main", x -> MpProcess.runMain(() -> {
            x.before.add(S1RefusalTest.state(x.strategy));
            try {
                Symbolic.eval(positive());
            } finally {
                x.after.add(S1RefusalTest.state(x.strategy));
            }
        }));
        refusedWith("evaluated by main", r);
    }

    /** The guard context must be known also without {@code assertionsAsErr} (section 8). */
    @Test
    void guard_isNamed() {
        for (boolean asErr : new boolean[] {false, true}) {
            for (boolean sendFirst : new boolean[] {false, true}) {
                MustStrategy s = new MustStrategy(1L, REPORT);
                s.setAssertionsAsErr(asErr);
                boolean[] evaluated = new boolean[1];
                S1RefusalTest.Run r = S1RefusalTest.must(s, "eval-guard-" + asErr + "-" + sendFirst,
                        x -> MpProcess.runMain(() -> {
                            MpProcess.Pending receiver = MpProcess.create("receiver");
                            Runnable receive = () -> Channel.recv(ASYN, m -> {
                                evaluated[0] = true;
                                return Symbolic.eval(positive());
                            });
                            MpProcess.Handle early = sendFirst ? null : receiver.start(receive);
                            MpProcess.spawn("sender", () -> Channel.send(ASYN, receiver.tid(), new Num(1))).await();
                            (early != null ? early : receiver.start(receive)).await();
                        }));
                assertTrue(evaluated[0], "the guard ran");
                assertNotNull(r.thrown, r.text());
                assertTrue(S1RefusalTest.chain(r.thrown).contains(PREFIX + "inside a receive guard"), r.text());
                assertEquals(0, s.distinctCompleteGraphs(), r.text());
            }
        }
    }

    private static <T> T unused(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, (p, m, a) -> {
            if (m.getReturnType() == int.class) {
                return 1_000_000;
            }
            return m.getReturnType() == boolean.class ? (Object) false
                    : m.getReturnType() == OptionalInt.class ? OptionalInt.empty() : null;
        }));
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

    /** Each mode that section 8 refuses is named. */
    @Test
    void modes_areNamed() {
        S1RefusalTest.Body one = process(() -> Symbolic.eval(positive()));
        MustStrategy split = new MustStrategy(1L, REPORT);
        split.setSplitControl(unused(MustStrategy.SplitControl.class));
        refusedWith("in a split run", S1RefusalTest.must(split, "mode-split", one));

        refusedWith("in an export", S1RefusalTest.must(new MustStrategy(1L, REPORT, List.of("p"), List.of("p")),
                "mode-export", one));
        refusedWith("with shared memory", S1RefusalTest.must(withProperty("jmc.must.memory"), "mode-memory", one));
        refusedWith("with the ownership check",
                S1RefusalTest.must(withProperty("jmc.must.ownership"), "mode-ownership", one));
        MustStrategy declared = new MustStrategy(1L, REPORT);
        declared.recordDeclarations();
        refusedWith("with recorded declared states", S1RefusalTest.must(declared, "mode-declared", one));
    }

    /** The three outputs of an exporting run; each needs the one before it to be set. */
    @Test
    void outputs_areNamed() {
        S1RefusalTest.Body one = process(() -> Symbolic.eval(positive()));
        MustStrategy online = new MustStrategy(1L, REPORT, List.of("p"), List.of("p"));
        online.checkAgainst(new SetIndex());
        refusedWith("in a run with the online check", S1RefusalTest.must(online, "mode-online", one));
        MustStrategy witnesses = new MustStrategy(1L, REPORT, List.of("p"), List.of("p"));
        witnesses.checkAgainst(new SetIndex());
        witnesses.writeWitnesses(unused(MustStrategy.WitnessSink.class));
        refusedWith("in a run that writes witnesses", S1RefusalTest.must(witnesses, "mode-witness", one));
        MustStrategy store = new MustStrategy(1L, REPORT, List.of("p"), List.of("p"));
        store.writeGraphs(unused(MustStrategy.GraphSink.class));
        refusedWith("in a run that writes the graph store", S1RefusalTest.must(store, "mode-store", one));
    }

    /** A guard that catches the refusal and answers itself: the run ends with the refusal all the same. */
    @Test
    void guard_thatSwallowsTheRefusal() {
        for (boolean random : new boolean[] {false, true}) {
            for (boolean sendFirst : new boolean[] {false, true}) {
                boolean[] evaluated = new boolean[1];
                Throwable t = S1RefusalTest.check(
                        random ? new MpRandomSchedulingStrategy(1L, REPORT) : new MustStrategy(1L, REPORT),
                        "swallowing-guard", random ? "mp-random" : "must", () -> MpProcess.runMain(() -> {
                            MpProcess.Pending receiver = MpProcess.create("receiver");
                            Runnable receive = () -> Channel.recv(ASYN, m -> {
                                evaluated[0] = true;
                                try {
                                    return Symbolic.eval(positive());
                                } catch (Throwable x) {
                                    return true;
                                }
                            });
                            MpProcess.Handle early = sendFirst ? null : receiver.start(receive);
                            MpProcess.spawn("sender", () -> Channel.send(ASYN, receiver.tid(), new Num(1))).await();
                            (early != null ? early : receiver.start(receive)).await();
                        }));
                assertTrue(evaluated[0], "the guard ran");
                assertTrue(S1RefusalTest.chain(t).contains("MP_CONSTRAINT_EVENT"),
                        random + " " + sendFirst + ": " + S1RefusalTest.chain(t));
            }
        }
    }

    /** Under {@code mp-random} a condition in a guard ends the run with an error that names the event. */
    @Test
    void guard_underMpRandom() {
        for (long seed = 1; seed <= 20; seed++) {
            boolean[] evaluated = new boolean[1];
            Throwable t = S1RefusalTest.check(new MpRandomSchedulingStrategy(seed, REPORT), "random-guard", "mp-random",
                    () -> MpProcess.runMain(() -> {
                        MpProcess.Handle receiver = MpProcess.spawn("receiver", () -> Channel.recv(ASYN, m -> {
                            evaluated[0] = true;
                            return Symbolic.eval(positive());
                        }));
                        MpProcess.spawn("sender", () -> Channel.send(ASYN, receiver.tid(), new Num(1))).await();
                        receiver.await();
                    }));
            assertTrue(evaluated[0], "the guard ran");
            assertTrue(S1RefusalTest.chain(t).contains("MP_CONSTRAINT_EVENT"), seed + ": " + S1RefusalTest.chain(t));
        }
    }

    // ------------------------------------------------------------------ cutoff runs

    /** A cutoff run of one program; a JVM has one such run. */
    static final class CutoffMain {
        private CutoffMain() {}

        private static Runnable program(String name) {
            return switch (name) {
                case "eval" -> () -> MpProcess.create("p").start(() -> Symbolic.eval(positive()));
                case "swallowed" -> () -> MpProcess.create("p").start(() -> {
                    try {
                        Symbolic.eval(positive());
                    } catch (Throwable t) {
                        // the program goes on
                    }
                });
                case "guard" -> () -> {
                    MpProcess.Pending receiver = MpProcess.create("receiver");
                    MpProcess.Pending sender = MpProcess.create("sender");
                    receiver.start(() -> Channel.recv(ASYN, m -> Symbolic.eval(positive())));
                    sender.start(() -> Channel.send(ASYN, receiver.tid(), new Num(1)));
                };
                case "constant" -> () -> MpProcess.create("p").start(() -> {
                    Symbolic.check(SymInt.of(1).lt(2));
                    if (Symbolic.eval(SymBool.of(false))) {
                        throw new IllegalStateException("wrong");
                    }
                });
                default -> throw new IllegalArgumentException(name);
            };
        }

        /**
         * Runs it and prints the verdict.
         *
         * @param args the program's name
         */
        public static void main(String[] args) {
            String out;
            try {
                CutoffRun.Result r = CutoffRun.run(program(args[0]),
                        CutoffRun.Options.defaults().withReportPath(REPORT + "/cutoff-" + args[0]));
                out = r.verdict().kind() + " " + r.verdict().reason() + " " + r.verdict().detail();
            } catch (Throwable t) {
                out = "threw " + S1RefusalTest.chain(t);
            }
            System.out.println("S1-CUTOFF " + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }

    /** A cutoff run with a symbolic condition is inconclusive; one with constants only is not affected. */
    @Test
    void cutoffRuns() throws Exception {
        String foreign = "UNKNOWN FOREIGN_EVENT MP_CONSTRAINT_EVENT";
        assertEquals(foreign, S1RefusalTest.cutoff(CutoffMain.class, "eval"));
        assertEquals(foreign, S1RefusalTest.cutoff(CutoffMain.class, "swallowed"));
        String guard = S1RefusalTest.cutoff(CutoffMain.class, "guard");
        assertTrue(guard.startsWith("UNKNOWN "), guard);
        String constant = S1RefusalTest.cutoff(CutoffMain.class, "constant");
        assertTrue(constant.startsWith("SAFE "), constant);
    }

    // ------------------------------------------------------------------ constants

    /** Section 4.1: a formula without symbols raises no event; it is decided under every strategy, also in main. */
    @Test
    void constants_raiseNoEvent() {
        SymInt two = SymInt.of(1).plus(1);
        List<Boolean> got = new ArrayList<>();
        S1RefusalTest.Run r = S1RefusalTest.must("constants", x -> MpProcess.runMain(() -> {
            got.add(Symbolic.eval(two.eq(2)));
            MpProcess.spawn("p", () -> {
                got.add(Symbolic.eval(two.lt(2)));
                Symbolic.check(two.eq(2));
                Symbolic.assume(SymBool.of(true));
            }).await();
        }));
        assertNull(r.thrown, r.text());
        assertEquals(List.of(true, false), got);
        assertTrue(r.strategy.exhausted(), r.text());
        assertEquals(1, r.strategy.distinctCompleteGraphs(), r.text());
        for (SchedulingStrategy s : List.of(new RandomSchedulingStrategy(1L, REPORT),
                new MpRandomSchedulingStrategy(1L, REPORT))) {
            got.clear();
            assertNull(S1RefusalTest.check(s, "constants", "random", () -> got.add(Symbolic.eval(two.eq(2)))));
            assertTrue(!got.isEmpty() && got.stream().allMatch(b -> b), got.toString());
        }
    }

    /** Section 8: a failed check is a failure of the program, a failed assumption a blocked execution. */
    @Test
    void constants_falseCheck_andFalseAssume() {
        S1RefusalTest.Run check = S1RefusalTest.must("false-check",
                process(() -> Symbolic.check(SymBool.of(false), "the message")));
        assertTrue(S1RefusalTest.chain(check.thrown).contains("the message"), check.text());
        assertEquals(MpFailureKind.PROCESS, check.strategy.failureKind(), check.text());
        S1RefusalTest.Run assume = S1RefusalTest.must("false-assume",
                x -> MpProcess.runMain(() -> MpProcess.spawn("p", () -> Symbolic.assume(SymBool.of(false))).await()));
        assertNull(assume.thrown, assume.text());
        assertEquals(1, assume.strategy.distinctBlockedGraphs(), assume.text());
        assertEquals(0, assume.strategy.distinctCompleteGraphs(), assume.text());
    }

    @Test
    void nullFormula_isRefused_withoutAnEvent() {
        for (Runnable call : List.<Runnable>of(() -> Symbolic.eval(null), () -> Symbolic.check(null),
                () -> Symbolic.assume(null))) {
            S1RefusalTest.Run r = S1RefusalTest.must("null", process(call));
            assertTrue(S1RefusalTest.chain(r.thrown).contains("NullPointerException"), r.text());
            assertFalse(S1RefusalTest.chain(r.thrown).contains("MP_CONSTRAINT_EVENT"), r.text());
        }
    }

    // ------------------------------------------------------------------ strategies that answer wrongly

    /** Lets the event pass, and answers with the given object. */
    private static SchedulingStrategy answering(Object answer) {
        return new RandomSchedulingStrategy(1L, REPORT) {
            private boolean open;

            @Override
            public void updateEvent(JmcRuntimeEvent event) {
                if (event.getType().name().equals("MP_CONSTRAINT_EVENT")) {
                    open = true;
                    return;
                }
                super.updateEvent(event);
            }

            @Override
            public SchedulingChoice<?> nextTask() {
                SchedulingChoice<?> c = super.nextTask();
                if (open && answer != null && c != null && c.getTaskId() != null) {
                    open = false;
                    return SchedulingChoice.task(c.getTaskId(), new PrimitiveValue(answer));
                }
                return c;
            }
        };
    }

    /** A missing answer, or one that is no boolean, is never taken for an outcome. */
    @Test
    void wrongAnswers_areNotOutcomes() {
        List<Object> got = new ArrayList<>();
        Throwable none = S1RefusalTest.check(answering(null), "no-answer", "random",
                () -> got.add(Symbolic.eval(positive())));
        System.out.println("S1 no answer: " + S1RefusalTest.chain(none));
        assertTrue(S1RefusalTest.chain(none).contains("MP_CONSTRAINT_EVENT is not supported"),
                S1RefusalTest.chain(none));
        Throwable number = S1RefusalTest.check(answering(1), "number", "random",
                () -> got.add(Symbolic.eval(positive())));
        System.out.println("S1 a number as answer: " + S1RefusalTest.chain(number));
        assertNotNull(number, "the number 1 was taken for an outcome");
        assertEquals(List.of(), got);
        assertNull(S1RefusalTest.check(answering(true), "boolean", "random",
                () -> got.add(Symbolic.eval(positive()))), "the control");
        assertFalse(got.isEmpty());
        assertEquals(true, got.get(0));
    }
}
