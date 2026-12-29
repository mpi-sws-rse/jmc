package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.obligation.S5AddedTest.Row;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Attacks on the repair of the review's findings, written after reading it: S5-TESTS.md 23. */
@SuppressWarnings({"unused", "finally", "NumberEquality", "StringEquality"})
class S5RepairTest {
    private static int one() {
        return 1;
    }

    private static Object self(Object o, Object second) {
        return o;
    }

    private interface Shown { }

    private static final class Plain implements Shown { }

    private enum Side implements Shown { LEFT, RIGHT }

    private static final class Bare { }

    private enum Op {
        ADD {
            @Override
            int apply(int n) {
                return n + 1;
            }
        },
        SUB {
            @Override
            int apply(int n) {
                return n - 1;
            }
        };

        abstract int apply(int n);
    }

    private static final class AssertsA {
        static int f() {
            assert one() == 1;
            return AssertsB.g();
        }

        static int g() {
            return 0;
        }
    }

    private static final class AssertsB {
        static int f() {
            assert one() == 1;
            return AssertsA.g();
        }

        static int g() {
            return 0;
        }
    }

    private static final class ByLambda {
        static final IntSupplier F = () -> Op.SUB.apply(1);
    }

    private enum Clocked {
        ONE;

        @Override
        public String toString() {
            return (System.nanoTime() >>> 4 & 1) == 0 ? "a" : "ab";
        }
    }

    private static final class Noted {
        static int n;
    }

    private enum ClockedInit {
        ONE;

        static {
            Noted.n = (int) (System.nanoTime() >>> 4) & 1;
        }
    }

    private static <E extends Enum<E>> Enum<?> first(Class<E> c) {
        return Enum.valueOf(c, "ONE");
    }

    private static final class Message implements MpMessage {
        private static final long serialVersionUID = 1L;
        final int n = 0;
    }

    @Test
    void ra2_finallyThatHidesNothing() {
        S5AddedTest.accepted(List.of(
                new Row("counter", R000::new),
                new Row("if and else", R001::new),
                new Row("loop with break and continue", R002::new),
                new Row("nested", R003::new),
                new Row("with catch", R004::new),
                new Row("return in the try", R005::new),
                new Row("two exits", R006::new),
                new Row("switch", R007::new),
                new Row("own exception passes", R008::new)));
    }

    @Test
    void ra2_recorded() {
        S5AddedTest.recorded(List.of(
                new Row("inner catch", R009::new)));
    }

    @Test
    void ra3_finallyThatHides() {
        S5AddedTest.refused(List.of(
                new Row("return", R010::new),
                new Row("conditional return", R011::new),
                new Row("break", R012::new),
                new Row("continue", R013::new),
                new Row("break of an outer loop", R014::new),
                new Row("throw", R015::new),
                new Row("return in an inner finally", R016::new)));
    }

    @Test
    void ra4_enumNearAnObject() {
        S5AddedTest.refused(List.of(
                new Row("conditional, first", R017::new),
                new Row("conditional, enum last", R018::new),
                new Row("conditional, enum constant last", R019::new),
                new Row("conditional, second", R020::new),
                new Row("switch expression", R021::new),
                new Row("enum in the argument", R022::new),
                new Row("enum as the receiver", R023::new),
                new Row("assignment", R024::new),
                new Row("array", R025::new),
                new Row("two arrays", R026::new),
                new Row("boxed in a list", R027::new),
                new Row("interface of an enum", R028::new)));
    }

    @Test
    void ra4_oneEnum() {
        S5AddedTest.recorded(List.of(
                new Row("object and constant", R029::new),
                new Row("constant and object", R030::new),
                new Row("list", R031::new),
                new Row("array element", R032::new),
                new Row("interface", R033::new),
                new Row("null and a call", R034::new)));
    }

    @Test
    void ra5_noCycle() {
        S5AddedTest.accepted(List.of(
                new Row("enum with bodies", R035::new),
                new Row("enum in a switch", R036::new),
                new Row("assert in both", R037::new),
                new Row("lambda in an initialiser", R038::new)));
    }

    @Test
    void ra6_enumByItsClass() {
        S5AddedTest.refused(List.of(
                new Row("toString", R039::new),
                new Row("initialiser", R040::new),
                new Row("generic method", R041::new)));
    }

    @Test
    void ra10_ownMessage() {
        S5AddedTest.refused(List.of(
                new Row("implements MpMessage", R042::new)));
    }

    // ---------------------------------------------------------------- RA1: the depth of the stack behind a finally

    private abstract static class Deep extends S5Loop {
        int deepest;

        Deep() {
            super("rare");
        }

        abstract void depth(int n);

        @Override
        protected int number() {
            deepest = 0;
            try {
                depth(0);
            } catch (IllegalStateException e) {
                return deepest;
            }
            return deepest;
        }

        final void end(int n) {
            deepest = Math.max(deepest, n);
            throw new IllegalStateException("s5");
        }
    }

    private static final class ByACall extends Deep {
        @Override
        void depth(int n) {
            boolean ended = false;
            try {
                depth(n + 1);
                ended = true;
            } finally {
                if (!ended) {
                    end(n);
                }
            }
        }
    }

    private static final class ByTheSlot extends Deep {
        @Override
        void depth(int n) {
            boolean ended = false;
            try {
                depth(n + 1);
                ended = true;
            } finally {
                try {
                    one();
                } finally {
                    one();
                }
                IllegalStateException e = new IllegalStateException("s5");
                if (!ended) {
                    deepest = Math.max(deepest, n);
                    throw e;
                }
            }
        }
    }

    /** @param refused whether the byte code shows it */
    private static void deep(String what, StateMachine m) {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 10; i++) {
            Report r = S5ScanTest.run(m, 1);
            n.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
        }
        System.out.println("S5 RATE RA1 " + what + ": " + n);
        assertTrue(n.equals(Map.of("UNSUPPORTED", 10)) || java.util.regex.Pattern
                .compile("not checked:.*the limits of stack, memory").matcher(Answer.ASSUMPTION).find(),
                n.toString());
        assertFalse(n.toString().contains("INTERNAL"), n.toString());
    }

    @Test
    void ra1_exceptionOfACall() {
        deep("exception of a call", new ByACall());
    }

    @Test
    void ra1_exceptionInAUsedSlot() {
        deep("exception in a slot that a handler used", new ByTheSlot());
    }

    // ---------------------------------------------------------------- RA5: cycles

    private enum E1 {
        ONE;

        final int n = E2.N + 1;
    }

    private static final class E2 {
        static final int N = Enum.valueOf(E1.class, "ONE").ordinal() + M1.M + 1;
    }

    private static final class M1 {
        static final int M = 0 * one();
    }

    private enum E3 {
        ONE;

        final int n = E4.N + 1;
    }

    private static final class E4 {
        static final Enum<?> E = Enum.valueOf(E3.class, "ONE");
        static final int N = E.ordinal() + 1;
    }

    private static final class H1 {
        static final int N = Held.S.get() + 1;
    }

    private static final class Held {
        static final Supplier<Integer> S = () -> H2.N;
    }

    private static final class H2 {
        static final int N = H1.N + 1;
    }

    private static final class ReadsE2 extends S5Loop {
        @Override
        protected int number() {
            return E2.N;
        }
    }

    private static final class ReadsE4 extends S5Loop {
        @Override
        protected int number() {
            return E4.N;
        }
    }

    private static final class ReadsE3 extends S5Loop {
        @Override
        protected int number() {
            return E3.ONE.n;
        }
    }

    private static final class ReadsH1 extends S5Loop {
        @Override
        protected int number() {
            return H1.N;
        }
    }

    private static void refused(String what, StateMachine m) {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 40; i++) {
            Report r = S5ScanTest.run(m, 1);
            n.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
            if (i == 0) {
                System.out.println("S5 TEXT " + what + ": " + r.toString().replace('\n', ' '));
            }
        }
        System.out.println("S5 RATE " + what + ": " + n);
        assertEquals(Map.of("UNSUPPORTED", 40), n, what);
    }

    @Test
    void ra5_cycleByTheClassOfAnEnum() {
        refused("RA5 Enum.valueOf, known type", new ReadsE2());
    }

    @Test
    void ra5_cycleByTheClassOfAnEnumOnly() {
        refused("RA5 Enum.valueOf, type Enum", new ReadsE4());
    }

    @Test
    void ra5_cycleByTheClassOfAnEnumOnly_theEnumFirst() {
        refused("RA5 Enum.valueOf, type Enum, the enum first", new ReadsE3());
    }

    @Test
    void ra5_cycleByASupplier() {
        refused("RA5 supplier of a third class", new ReadsH1());
    }

    private static final class WrongByTheClock extends S5Loop {
        WrongByTheClock() {
            super("wrong");
        }

        @Override
        protected int number() {
            Enum<?> e = Enum.valueOf(ClockedInit.class, "ONE");
            return Noted.n + e.ordinal();
        }
    }

    /** The clock is read once in a JVM: one JVM gives 40 equal answers, and half of the JVMs a wrong one. */
    @Test
    void ra6_wrongInHalfOfTheJvms() {
        refused("RA6 clock in the initialiser of an enum", new WrongByTheClock());
    }

    // ---------------------------------------------------------------- RA7: held terms

    /** An interface of its own: the scan looks at all lambdas of a class for one interface together. */
    private interface To {
        State get();
    }

    /** Goes to the state that a function gives; the template demands zero. */
    private static final class Goes implements StateMachine {
        private final Object held;
        private final To to;

        Goes(Object held, To to) {
            this.held = held;
            this.to = to;
        }

        @Override
        public Operation operation(State s) {
            return S5Support.COIN;
        }

        @Override
        public State next(State s, Value answer) {
            return to.get();
        }
    }

    private static Map<String, Integer> held(StateMachine m) {
        SymInt x = SymInt.variable("x");
        Template zero = Template.named("a").state("P", State.of("p", x)).where(x.eq(0)).build();
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < 10; i++) {
            Report r = new ObligationRunner(StateMachineProgram.builder().process("P", State.of("p", SymInt.of(0)), m)
                    .build(), 1, List.of(zero)).run();
            n.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
            if (i == 0) {
                System.out.println("S5 TEXT RA7: " + r.toString().replace('\n', ' '));
            }
        }
        return n;
    }

    @Test
    void ra7_heldTerms() {
        List<String> wrong = new ArrayList<>();
        for (String name : List.of("a.x", "a#" + java.util.UUID.nameUUIDFromBytes(new byte[] {'a'}) + ".x", "x", "z")) {
            SymInt v = SymInt.variable(name);
            State s = State.of("p", v);
            Value w = Value.of("m", v);
            State[] array = {s};
            SymBool f = v.eq(0);
            Map<String, StateMachine> all = new TreeMap<>(Map.of(
                    "state", new Goes(s, () -> s),
                    "value", new Goes(w, () -> State.of("p", w.get(0))),
                    "term", new Goes(v, () -> State.of("p", v.plus(1).minus(1))),
                    "list", new Goes(List.of(v), () -> State.of("p", v)),
                    "array", new Goes(array, () -> array[0]),
                    "condition", new Goes(f, () -> S5Support.eval(f) ? State.of("p", SymInt.of(0)) : State.ERR),
                    "captured only", new Goes(null, () -> s),
                    "send", new Goes(Operation.send("P", w), () -> State.of("p", SymInt.of(0))),
                    "choice", new Goes(Operation.choose(w, Value.of("n", SymInt.of(1))), () -> s)));
            all.forEach((what, m) -> {
                Map<String, Integer> n = held(m);
                System.out.println("S5 RATE RA7 " + what + " with " + name + ": " + n);
                boolean ok = n.equals(Map.of("UNSUPPORTED", 10))
                        || name.length() == 1 && n.equals(Map.of("UNSUPPORTED after runs", 10))
                        // This one does not use what it holds, and goes to zero.
                        || name.length() == 1 && what.equals("send")
                        && n.equals(Map.of(Answer.PROVED_UNDER_THE_ASSUMPTIONS.name() + " after runs", 10));
                if (!ok) {
                    wrong.add(what + " with " + name + " " + n);
                }
            });
        }
        assertEquals(List.of(), wrong);
    }

    // ---------------------------------------------------------------- RA8: random names

    private static final class Counts extends S5Loop {
        private int calls;

        Counts() {
            super("matched");
        }

        @Override
        protected int number() {
            return calls++;
        }
    }

    /** The reason names the state, and with it the parameter. */
    @Test
    void ra8_theNameInAReason() {
        Report r = S5ScanTest.run(new Counts(), 1);
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertTrue(r.toString().contains("p(a.x)"), r.toString());
        for (String text : List.of(r.toString(), "" + r.results())) {
            assertFalse(java.util.regex.Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-").matcher(text).find(), text);
        }
    }

    @Test
    void ra8_theSameReportEachTime() {
        int k = 2;
        for (long seed = 9000; seed < 9040; seed++) {
            String first = null;
            for (int i = 0; i < 3; i++) {
                Report r = S5Support.run(S5OracleTest.candidate(seed, k, 0), k);
                StringBuilder all = new StringBuilder(r.toString());
                r.results().forEach(x -> all.append('\n').append(x).append(x.reason()).append(x.counterexample()));
                String text = all.toString();
                assertFalse(java.util.regex.Pattern.compile("\bt[0-9]+#").matcher(text).find(), text);
                assertFalse(java.util.regex.Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-").matcher(text).find(), text);
                if (first == null) {
                    first = text;
                }
                assertEquals(first, text, "seed " + seed);
            }
        }
    }

    private static final class R000 extends S5AddedTest.Biased {
        R000(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = new int[1];
            try {
                n[0] += one();
            } finally {
                n[0]--;
            }
            return n[0];
        }
    }

    private static final class R001 extends S5AddedTest.Biased {
        R001(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int n = 0;
            try {
                n = one();
            } finally {
                if (n == 1) {
                    n = 0;
                } else {
                    n = 1;
                }
            }
            return n;
        }
    }

    private static final class R002 extends S5AddedTest.Biased {
        R002(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int n = 5;
            try {
                n = one() + 9;
            } finally {
                while (true) {
                    n--;
                    if (n > 3) {
                        continue;
                    }
                    break;
                }
            }
            return n - 3;
        }
    }

    private static final class R003 extends S5AddedTest.Biased {
        R003(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int n = 0;
            try {
                try {
                    n = one();
                } finally {
                    n++;
                }
            } finally {
                try {
                    n--;
                } finally {
                    n--;
                }
            }
            return n;
        }
    }

    private static final class R004 extends S5AddedTest.Biased {
        R004(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int n = 0;
            try {
                n = one();
                throw new IllegalStateException("s5");
            } catch (IllegalStateException e) {
                n--;
            } finally {
                n += 2;
            }
            return n - 2;
        }
    }

    private static final class R005 extends S5AddedTest.Biased {
        R005(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] n = {1};
            try {
                return n[0] - 1;
            } finally {
                n[0] = 7;
            }
        }
    }

    private static final class R006 extends S5AddedTest.Biased {
        R006(int bias) {
            super(bias);
        }

        @Override
        int value() {
            for (int i = 0; i < 3; i++) {
                int n = 0;
                try {
                    if (i == one()) {
                        return n;
                    }
                    continue;
                } finally {
                    n = i;
                }
            }
            return 1;
        }
    }

    private static final class R007 extends S5AddedTest.Biased {
        R007(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int n = 0;
            try {
                n = one();
            } finally {
                switch (n) {
                    case 1:
                        n = 0;
                        break;
                    case 2:
                    case 700:
                        n = 3;
                        break;
                    default:
                        n = 1;
                }
                switch ("" + n) {
                    case "0" -> n = 0;
                    default -> n = 1;
                }
            }
            return n;
        }
    }

    private static final class R008 extends S5AddedTest.Biased {
        R008(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                try {
                    throw new IllegalStateException("s5");
                } finally {
                    one();
                }
            } catch (IllegalStateException e) {
                return 0;
            }
        }
    }

    private static final class R009 extends S5AddedTest.Biased {
        R009(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int n = 0;
            try {
                n = one();
            } finally {
                try {
                    throw new IllegalStateException("s5");
                } catch (IllegalStateException e) {
                    n--;
                }
            }
            return n;
        }
    }

    private static final class R010 extends S5AddedTest.Biased {
        R010(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                one();
            } finally {
                return 0;
            }
        }
    }

    private static final class R011 extends S5AddedTest.Biased {
        R011(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                one();
            } finally {
                if (one() == 2) {
                    return 1;
                }
            }
            return 0;
        }
    }

    private static final class R012 extends S5AddedTest.Biased {
        R012(int bias) {
            super(bias);
        }

        @Override
        int value() {
            while (true) {
                try {
                    one();
                } finally {
                    break;
                }
            }
            return 0;
        }
    }

    private static final class R013 extends S5AddedTest.Biased {
        R013(int bias) {
            super(bias);
        }

        @Override
        int value() {
            for (int i = 0; i < 2; i++) {
                try {
                    one();
                } finally {
                    continue;
                }
            }
            return 0;
        }
    }

    private static final class R014 extends S5AddedTest.Biased {
        R014(int bias) {
            super(bias);
        }

        @Override
        int value() {
            outer:
            while (true) {
                for (int i = 0; i < 2; i++) {
                    try {
                        one();
                    } finally {
                        break outer;
                    }
                }
            }
            return 0;
        }
    }

    private static final class R015 extends S5AddedTest.Biased {
        R015(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                one();
            } finally {
                if (one() == 2) {
                    throw new IllegalStateException("s5");
                }
            }
            return 0;
        }
    }

    private static final class R016 extends S5AddedTest.Biased {
        R016(int bias) {
            super(bias);
        }

        @Override
        int value() {
            try {
                one();
            } finally {
                try {
                    one();
                } finally {
                    return 0;
                }
            }
        }
    }

    private static final class R017 extends S5AddedTest.Biased {
        R017(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            return (one() == 1 ? o : e) == p ? 1 : 0;
        }
    }

    private static final class R018 extends S5AddedTest.Biased {
        R018(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            return (one() == 2 ? e : o) == p ? 1 : 0;
        }
    }

    private static final class R019 extends S5AddedTest.Biased {
        R019(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            return (one() == 1 ? o : Side.LEFT) == p ? 1 : 0;
        }
    }

    private static final class R020 extends S5AddedTest.Biased {
        R020(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            return p == (one() == 1 ? o : Side.LEFT) ? 1 : 0;
        }
    }

    private static final class R021 extends S5AddedTest.Biased {
        R021(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            return (switch (one()) {
                case 1 -> o;
                default -> Side.LEFT;
            }) == p ? 1 : 0;
        }
    }

    private static final class R022 extends S5AddedTest.Biased {
        R022(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            return self(o, Side.LEFT) == p ? 1 : 0;
        }
    }

    private static final class R023 extends S5AddedTest.Biased {
        R023(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Side.LEFT.name() == new String("LEFT") ? 1 : 0;
        }
    }

    private static final class R024 extends S5AddedTest.Biased {
        R024(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            Object q;
            return (q = o) == p ? 1 : 0;
        }
    }

    private static final class R025 extends S5AddedTest.Biased {
        R025(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            Object[] a = {o, Side.LEFT};
            return a[0] == p ? 1 : 0;
        }
    }

    private static final class R026 extends S5AddedTest.Biased {
        R026(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side[] a = {Side.LEFT};
            Side[] b = {Side.LEFT};
            return a == b ? 1 : 0;
        }
    }

    private static final class R027 extends S5AddedTest.Biased {
        R027(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Integer> l = List.of(1000);
            return l.get(0) == Integer.valueOf(1000) ? 1 : 0;
        }
    }

    private static final class R028 extends S5AddedTest.Biased {
        R028(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            Shown s = new Plain();
            return s == new Plain() ? 1 : 0;
        }
    }

    private static final class R029 extends S5AddedTest.Biased {
        R029(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            o = Side.LEFT;
            return o == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R030 extends S5AddedTest.Biased {
        R030(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side e = Side.LEFT;
            Object o = new Bare();
            Object p = new Bare();
            o = Side.LEFT;
            return Side.LEFT == o ? 0 : 1;
        }
    }

    private static final class R031 extends S5AddedTest.Biased {
        R031(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Side> l = List.of(Side.LEFT);
            return l.get(0) == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R032 extends S5AddedTest.Biased {
        R032(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side[] l = {Side.LEFT};
            return Side.LEFT == l[0] ? 0 : 1;
        }
    }

    private static final class R033 extends S5AddedTest.Biased {
        R033(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Shown s = Side.LEFT;
            return s == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R034 extends S5AddedTest.Biased {
        R034(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return null == State.of("a").control() ? 1 : 0;
        }
    }

    private static final class R035 extends S5AddedTest.Biased {
        R035(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Op.ADD.apply(1) - 2;
        }
    }

    private static final class R036 extends S5AddedTest.Biased {
        R036(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return switch (Op.valueOf("ADD")) {
                case ADD -> 0;
                case SUB -> 1;
            };
        }
    }

    private static final class R037 extends S5AddedTest.Biased {
        R037(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return AssertsA.f() + AssertsB.f();
        }
    }

    private static final class R038 extends S5AddedTest.Biased {
        R038(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return ByLambda.F.getAsInt();
        }
    }

    private static final class R039 extends S5AddedTest.Biased {
        R039(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Enum<?> e = Enum.valueOf(Clocked.class, "ONE");
            return e.toString().length() * 0;
        }
    }

    private static final class R040 extends S5AddedTest.Biased {
        R040(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Enum<?> e = Enum.valueOf(ClockedInit.class, "ONE");
            return Noted.n + e.ordinal();
        }
    }

    private static final class R041 extends S5AddedTest.Biased {
        R041(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return first(Clocked.class).toString().length() * 0;
        }
    }

    private static final class R042 extends S5AddedTest.Biased {
        R042(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Message().n;
        }
    }
}
