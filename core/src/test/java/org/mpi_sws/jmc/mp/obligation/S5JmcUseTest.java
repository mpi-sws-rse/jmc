package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.JmcObject;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.concurrent.JmcAtomicInteger;
import org.mpi_sws.jmc.api.util.concurrent.JmcCompletableFuture;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.obligation.S5AddedTest.Row;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRefusal;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.solver.ProverState;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;

/** What a state machine may use of JMC, and that all else is refused before any run: S5-TESTS.md 22. */
@SuppressWarnings("unused")
class S5JmcUseTest {

    @Test
    void jm2_whoRuns() {
        S5AddedTest.refused(List.of(
                new Row("inACheck", J000::new),
                new Row("currentTask", J001::new),
                new Row("isTaskHalted", J002::new),
                new Row("strategy", J003::new),
                new Row("self", J004::new),
                new Row("inACheck, reference", J005::new),
                new Row("refused", J006::new)));
    }

    @Test
    void jm3_eventsAndChoices() {
        S5AddedTest.refused(List.of(
                new Row("chooseBoolean", J007::new),
                new Row("chooseIndex", J008::new),
                new Row("choose", J009::new),
                new Row("spawn", J010::new),
                new Row("spawnDaemon", J011::new),
                new Row("create", J012::new),
                new Row("MpProcess.assume", J013::new),
                new Row("checkpoint", J014::new),
                new Row("Channel.send", J015::new),
                new Row("Channel.tryRecv", J016::new),
                new Row("yield", J017::new),
                new Row("JmcAssume", J018::new),
                new Row("Symbolic.assume", J019::new)));
    }

    @Test
    void jm4_classesForPrograms() {
        S5AddedTest.refused(List.of(
                new Row("JmcRandom", J020::new),
                new Row("JmcAtomicInteger", J021::new),
                new Row("JmcReentrantLock", J022::new),
                new Row("JmcThread", J023::new),
                new Row("JmcCompletableFuture", J024::new)));
    }

    @Test
    void jm5_theChecker() {
        S5AddedTest.refused(List.of(
                new Row("configuration", J025::new),
                new Row("isValidStrategy", J026::new),
                new Row("Template", J027::new),
                new Row("StateMachineProgram", J028::new),
                new Row("ProverState", J029::new),
                new Row("kinds of a receive", J030::new),
                new Row("variable", J031::new)));
    }

    @Test
    void jm6_ownSubclass() {
        S5AddedTest.refused(List.of(
                new Row("extends JmcThread", J032::new),
                new Row("extends JmcObject", J033::new),
                new Row("catch of an exception of JMC", J034::new)));
    }

    // ---------------------------------------------------------------- the structure of a term

    /** The program begins in p(0) and is bad at once; the check begins in p(x). */
    private abstract static class Structure implements StateMachine {
        abstract boolean bad(State s);

        @Override
        public Operation operation(State s) {
            return Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));
        }

        @Override
        public State next(State s, Value answer) {
            return bad(s) ? State.ERR : s;
        }
    }

    /** @param rows a text and a machine, in turn */
    private static void structure(boolean visible, Object... rows) {
        List<String> wrong = new ArrayList<>();
        for (int i = 0; i < rows.length; i += 2) {
            Map<String, Integer> n = new TreeMap<>();
            for (int j = 0; j < 10; j++) {
                Report r = S5ScanTest.run((StateMachine) rows[i + 1], 1);
                n.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
            }
            System.out.println("S5 RATE structure, " + rows[i] + " runs=10: " + n);
            if (visible ? !n.equals(Map.of("UNSUPPORTED", 10))
                    : !n.equals(Map.of("UNSUPPORTED", 10)) && !java.util.regex.Pattern.compile("(?is)not checked:.*structure of a term[^,]*collection").matcher(Answer.ASSUMPTION).find()) {
                wrong.add(rows[i] + " " + n);
            }
        }
        assertEquals(List.of(), wrong);
    }

    @Test
    void jm1_visible() {
        structure(true,
                "State.equals", new T00(),
                "SymInt.equals", new T01(),
                "isConstant", new T02(),
                "kind", new T03(),
                "kind, by Objects.equals", new T04(),
                "text", new T05(),
                "toString", new T06(),
                "text of a state", new T07(),
                "hashCode", new T08(),
                "SymBool.isConstant", new T09(),
                "SymBool.equals", new T10());
    }

    @Test
    void jm1_throughACollectionOrAnObject() {
        structure(false,
                "contains", new T11(),
                "data().equals", new T12(),
                "Objects.equals", new T13(),
                "Object.equals", new T14());
    }

    private static final class T00 extends Structure {
        @Override
        boolean bad(State s) {
            return s.equals(State.of("p", SymInt.of(0)));
        }
    }

    private static final class T01 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).equals(SymInt.of(0));
        }
    }

    private static final class T02 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).isConstant();
        }
    }

    private static final class T03 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).kind() == SymInt.Kind.CONSTANT;
        }
    }

    private static final class T04 extends Structure {
        @Override
        boolean bad(State s) {
            return java.util.Objects.equals(s.get(0).kind(), SymInt.of(0).kind());
        }
    }

    private static final class T05 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).text().equals("0");
        }
    }

    private static final class T06 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).toString().equals("0");
        }
    }

    private static final class T07 extends Structure {
        @Override
        boolean bad(State s) {
            return ("" + s).equals("p(0)");
        }
    }

    private static final class T08 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).hashCode() == SymInt.of(0).hashCode();
        }
    }

    private static final class T09 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).eq(0).isConstant();
        }
    }

    private static final class T10 extends Structure {
        @Override
        boolean bad(State s) {
            return s.get(0).eq(0).equals(SymBool.of(true));
        }
    }

    private static final class T11 extends Structure {
        @Override
        boolean bad(State s) {
            return List.of(s).contains(State.of("p", SymInt.of(0)));
        }
    }

    private static final class T12 extends Structure {
        @Override
        boolean bad(State s) {
            return s.data().equals(List.of(SymInt.of(0)));
        }
    }

    private static final class T13 extends Structure {
        @Override
        boolean bad(State s) {
            return java.util.Objects.equals(s, State.of("p", SymInt.of(0)));
        }
    }

    private static final class T14 extends Structure {
        @Override
        boolean bad(State s) {
            return ((Object) s).equals(State.of("p", SymInt.of(0)));
        }
    }

    // ---------------------------------------------------------------- held objects

    private static final class RunsWhatItHolds extends S5Loop {
        private final Runnable held;

        RunsWhatItHolds(Runnable held) {
            this.held = held;
        }

        @Override
        protected int number() {
            held.run();
            return 0;
        }
    }

    private static final class AsksWhatItHolds extends S5Loop {
        private final java.util.function.BooleanSupplier held;

        AsksWhatItHolds(java.util.function.BooleanSupplier held) {
            super("wrong");
            this.held = held;
        }

        @Override
        protected int number() {
            return held.getAsBoolean() ? 0 : 1;
        }
    }

    @Test
    void jm6_held() {
        for (StateMachine m : List.of(new RunsWhatItHolds(JmcRuntime::yield), new AsksWhatItHolds(JmcRefusal::inACheck),
                new HoldsOnly(Template.named("b")), new HoldsOnly(new JmcCheckerConfiguration.Builder()),
                new HoldsOnly(List.of(CommunicationModel.P2P)))) {
            Report r = S5ScanTest.run(m, 1);
            System.out.println("S5 TEXT held object of JMC: " + r.toString().replace('\n', ' '));
            assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
            assertEquals(0, r.programs(), r.toString());
        }
    }

    private static final class JmcRuntimeLess {
        static int zero() {
            return 0;
        }
    }

    private static final class HoldsOnly extends S5Loop {
        private final Object held;

        HoldsOnly(Object held) {
            this.held = held;
        }
    }

    private static final class Mine extends JmcThread {
        int number() {
            return 0;
        }
    }

    private static final class Yours extends JmcObject {
        int number() {
            return 0;
        }
    }

    // ---------------------------------------------------------------- what is needed

    /** Uses all that a state machine needs; right for every x. */
    private static final class Needs implements StateMachine {
        private final int wrong;

        Needs(int wrong) {
            this.wrong = wrong;
        }

        @Override
        public Operation operation(State s) {
            return switch (s.control()) {
                case "p" -> Operation.choose(Value.of("i", SymInt.of(0)), Value.of("j", SymInt.of(java.math.BigInteger.ONE)));
                case "send" -> Operation.send("P", Value.of("m"));
                case "get" -> Operation.receive("m");
                case "try" -> Operation.tryReceive("m", "n");
                default -> Operation.stop();
            };
        }

        @Override
        public State next(State s, Value a) {
            if (s.isError() || a.isBottom() && !a.kind().equals(Value.BOTTOM.kind())) {
                return State.ERR;
            }
            SymInt x = s.data().get(0);
            SymInt y = x.plus(a.get(0)).minus(a.data().get(0)).plus(1).minus(1).negate().times(-1);
            SymBool f = y.eq(x).and(y.ne(x).not()).and(x.lt(y.plus(1)).or(SymBool.of(false)));
            Symbolic.check(f.and(x.le(y)).and(y.ge(x)).and(y.plus(1).gt(x)), "s5");
            JmcAssert.check(Symbolic.eval(f), "s5");
            return State.of("p", y.plus(wrong));
        }
    }

    @Test
    void jm0_whatIsNeeded() {
        SymInt x = SymInt.variable("x");
        for (int wrong = 0; wrong < 2; wrong++) {
            Report r = new ObligationRunner(StateMachineProgram.builder().process("P", State.of("p", SymInt.of(0)),
                    new Needs(wrong)).build(), 1, List.of(Template.named("a").state("P", State.of("p", x))
                    .where(x.eq(0)).build())).run();
            System.out.println("S5 TEXT needed " + wrong + ": " + r.toString().replace('\n', ' '));
            assertEquals(wrong == 0 ? Answer.PROVED_UNDER_THE_ASSUMPTIONS : Answer.FAILED, r.answer(), r.toString());
        }
        assertTrue(x.kind() == SymInt.Kind.VARIABLE);
    }

    private static final class J000 extends S5AddedTest.Biased {
        J000(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return JmcRefusal.inACheck() ? 0 : 1;
        }
    }

    private static final class J001 extends S5AddedTest.Biased {
        J001(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return JmcRuntime.currentTask() == null ? 1 : 0;
        }
    }

    private static final class J002 extends S5AddedTest.Biased {
        J002(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return JmcRuntime.isTaskHalted() ? 1 : 0;
        }
    }

    private static final class J003 extends S5AddedTest.Biased {
        J003(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return JmcRuntime.strategy() == null ? 1 : 0;
        }
    }

    private static final class J004 extends S5AddedTest.Biased {
        J004(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return MpProcess.self() == null ? 1 : 0;
        }
    }

    private static final class J005 extends S5AddedTest.Biased {
        J005(int bias) {
            super(bias);
        }

        @Override
        int value() {
            java.util.function.BooleanSupplier b = JmcRefusal::inACheck;
            return b.getAsBoolean() ? 0 : 1;
        }
    }

    private static final class J006 extends S5AddedTest.Biased {
        J006(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return JmcRefusal.refused() == null ? 0 : 1;
        }
    }

    private static final class J007 extends S5AddedTest.Biased {
        J007(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Nondet.chooseBoolean() ? 1 : 0;
        }
    }

    private static final class J008 extends S5AddedTest.Biased {
        J008(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Nondet.chooseIndex(2);
        }
    }

    private static final class J009 extends S5AddedTest.Biased {
        J009(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Nondet.choose(List.of(0, 1));
        }
    }

    private static final class J010 extends S5AddedTest.Biased {
        J010(int bias) {
            super(bias);
        }

        @Override
        int value() {
            MpProcess.spawn(() -> { });
            return 0;
        }
    }

    private static final class J011 extends S5AddedTest.Biased {
        J011(int bias) {
            super(bias);
        }

        @Override
        int value() {
            MpProcess.spawnDaemon(() -> { });
            return 0;
        }
    }

    private static final class J012 extends S5AddedTest.Biased {
        J012(int bias) {
            super(bias);
        }

        @Override
        int value() {
            MpProcess.create("s5");
            return 0;
        }
    }

    private static final class J013 extends S5AddedTest.Biased {
        J013(int bias) {
            super(bias);
        }

        @Override
        int value() {
            MpProcess.assume(one() == 1);
            return 0;
        }
    }

    private static final class J014 extends S5AddedTest.Biased {
        J014(int bias) {
            super(bias);
        }

        @Override
        int value() {
            MpProcess.checkpoint("s5");
            return 0;
        }
    }

    private static final class J015 extends S5AddedTest.Biased {
        J015(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Channel.send(CommunicationModel.P2P, null, null);
            return 0;
        }
    }

    private static final class J016 extends S5AddedTest.Biased {
        J016(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Channel.tryRecv(CommunicationModel.P2P).isPresent() ? 1 : 0;
        }
    }

    private static final class J017 extends S5AddedTest.Biased {
        J017(int bias) {
            super(bias);
        }

        @Override
        int value() {
            JmcRuntime.yield();
            return 0;
        }
    }

    private static final class J018 extends S5AddedTest.Biased {
        J018(int bias) {
            super(bias);
        }

        @Override
        int value() {
            JmcAssume.assume(one() == 1);
            return 0;
        }
    }

    private static final class J019 extends S5AddedTest.Biased {
        J019(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Symbolic.assume(SymBool.of(true));
            return 0;
        }
    }

    private static final class J020 extends S5AddedTest.Biased {
        J020(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new JmcRandom(1L).nextInt() & 1;
        }
    }

    private static final class J021 extends S5AddedTest.Biased {
        J021(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new JmcAtomicInteger(0).get();
        }
    }

    private static final class J022 extends S5AddedTest.Biased {
        J022(int bias) {
            super(bias);
        }

        @Override
        int value() {
            new JmcReentrantLock().lock();
            return 0;
        }
    }

    private static final class J023 extends S5AddedTest.Biased {
        J023(int bias) {
            super(bias);
        }

        @Override
        int value() {
            new JmcThread();
            return 0;
        }
    }

    private static final class J024 extends S5AddedTest.Biased {
        J024(int bias) {
            super(bias);
        }

        @Override
        int value() {
            new JmcCompletableFuture<Integer>();
            return 0;
        }
    }

    private static final class J025 extends S5AddedTest.Biased {
        J025(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return JmcCheckerConfiguration.DEFAULT_MAX_EVENTS + one() > 0 && new JmcCheckerConfiguration.Builder() != null ? 0 : 1;
        }
    }

    private static final class J026 extends S5AddedTest.Biased {
        J026(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return SchedulingStrategyFactory.isValidStrategy("must") ? 0 : 1;
        }
    }

    private static final class J027 extends S5AddedTest.Biased {
        J027(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Template.named("a") == null ? 1 : 0;
        }
    }

    private static final class J028 extends S5AddedTest.Biased {
        J028(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return StateMachineProgram.builder() == null ? 1 : 0;
        }
    }

    private static final class J029 extends S5AddedTest.Biased {
        J029(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new ProverState(null).prover == null ? 0 : 1;
        }
    }

    private static final class J030 extends S5AddedTest.Biased {
        J030(int bias) {
            super(bias);
        }

        @Override
        int value() {
            for (String k : new Operation.Receive(new java.util.LinkedHashSet<>(List.of("a", "b", "c")), true).kinds()) {
                return k.equals("a") ? 1 : 0;
            }
            return 7;
        }
    }

    private static final class J031 extends S5AddedTest.Biased {
        J031(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return SymInt.variable("z") == null ? 1 : 0;
        }
    }

    private static final class J032 extends S5AddedTest.Biased {
        J032(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Mine().number();
        }
    }

    private static final class J033 extends S5AddedTest.Biased {
        J033(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Yours().number();
        }
    }

    private static final class J034 extends S5AddedTest.Biased {
        J034(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                return JmcRuntimeLess.zero();
            } catch (org.mpi_sws.jmc.runtime.JmcUnsupportedEventException e) {
                return 1;
            }
        }
    }
}
