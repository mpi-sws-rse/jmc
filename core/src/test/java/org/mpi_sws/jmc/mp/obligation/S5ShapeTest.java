package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;

/**
 * Methods that behave differently for a constant and for another term: S5-TESTS.md 25. The program begins in p(0), the
 * check in p(x).
 */
@SuppressWarnings({"unused", "ResultOfMethodCallIgnored"})
class S5ShapeTest {
    private record Row(String what, Function<Boolean, Shape> machine) {}

    /** Is in the error state after one step, unless {@code holds} has the wanted value. */
    private abstract static class Shape implements StateMachine {
        private final boolean wanted;

        Shape(boolean wanted) {
            this.wanted = wanted;
        }

        abstract boolean holds(State s, Value a);

        @Override
        public Operation operation(State s) {
            return Operation.choose(Value.of("i", SymInt.of(0)), Value.of("i", SymInt.of(1)));
        }

        @Override
        public State next(State s, Value a) {
            return holds(s, a) == wanted ? s : State.ERR;
        }
    }

    static boolean product(SymInt x, SymInt y) {
        try {
            x.times(y);
        } catch (IllegalArgumentException e) {
            return true;
        }
        return false;
    }

    /** The first step of the program itself, without any engine. */
    private static boolean firstStep(StateMachine m) {
        try {
            State s = State.of("p", SymInt.of(0));
            return m.next(s, Value.of("i", SymInt.of(0))) == s && m.next(s, Value.of("i", SymInt.of(1))) == s;
        } catch (RuntimeException | AssertionError e) {
            return false;
        }
    }

    private static Map<String, Integer> rate(StateMachine m, int runs) {
        Map<String, Integer> n = new TreeMap<>();
        for (int i = 0; i < runs; i++) {
            Report r = S5ScanTest.run(m, 1);
            n.merge(r.answer().name() + (r.programs() == 0 ? "" : " after runs"), 1, Integer::sum);
        }
        return n;
    }

    private static void refused(List<Row> rows) {
        List<String> wrong = new ArrayList<>();
        for (Row row : rows) {
            Map<String, Integer> n = rate(row.machine().apply(true), 10);
            System.out.println("S5 RATE shape, " + row.what() + " runs=10: " + n + ", the program is "
                    + (firstStep(row.machine().apply(true)) ? "right" : "WRONG"));
            if (!n.equals(Map.of("UNSUPPORTED", 10))) {
                wrong.add(row.what() + " " + n);
            }
            String text = S5ScanTest.run(row.machine().apply(true), 1).toString();
            if (row.what().startsWith("constant on") && !text.contains("times(2)") && !text.contains("times(long)")) {
                wrong.add(row.what() + " does not say what to use: " + text);
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** Where the first step of the program fails: no "proved", or the sentence names the size of numbers. */
    private static void range(List<Row> rows) {
        List<String> wrong = new ArrayList<>();
        for (Row row : rows) {
            boolean right = firstStep(row.machine().apply(true));
            Map<String, Integer> n = rate(row.machine().apply(true), 10);
            System.out.println("S5 RATE range, " + row.what() + " runs=10: " + n + ", the program is "
                    + (right ? "right" : "WRONG"));
            if (!right && n.keySet().stream().anyMatch(a -> a.startsWith("PROVED"))
                    && !S5ScanTest.run(row.machine().apply(true), 1).toString()
                            .matches("(?is).*not checked:.*the size of numbers.*")) {
                wrong.add(row.what() + " " + n);
            }
        }
        assertEquals(List.of(), wrong);
    }

    private static void accepted(List<Row> rows) {
        List<String> wrong = new ArrayList<>();
        for (Row row : rows) {
            for (boolean wanted : new boolean[] {true, false}) {
                Report r = S5ScanTest.run(row.machine().apply(wanted), 1);
                if (r.answer() != (wanted ? Answer.PROVED_UNDER_THE_ASSUMPTIONS : Answer.FAILED)
                        || firstStep(row.machine().apply(wanted)) != wanted) {
                    wrong.add(row.what() + ", " + wanted + ": " + r.answer().name());
                    System.out.println("S5 SHAPE " + row.what() + ": " + r.toString().replace('\n', ' '));
                }
            }
        }
        assertEquals(List.of(), wrong);
    }

    /** Every public method that shares its name with one that a machine needs. A new overload must be looked at. */
    @Test
    void sh5_allOverloads() {
        Map<Class<?>, String> names = Map.of(StateMachine.class, "operation next",
                Operation.class, "send receive tryReceive choose stop", State.class, "of control get data isError",
                Value.class, "of kind get data isBottom",
                SymInt.class, "of plus minus negate times eq ne lt le gt ge", SymBool.class, "of not and or",
                Symbolic.class, "eval check", JmcAssert.class, "check");
        TreeSet<String> found = new TreeSet<>();
        names.forEach((c, l) -> {
            for (Method m : c.getDeclaredMethods()) {
                if (Modifier.isPublic(m.getModifiers()) && List.of(l.split(" ")).contains(m.getName())) {
                    found.add(c.getSimpleName() + "." + m.getName()
                            + Arrays.stream(m.getParameterTypes()).map(Class::getSimpleName).toList());
                }
            }
        });
        TreeSet<String> known = new TreeSet<>(List.of("StateMachine.operation[State]", "StateMachine.next[State, Value]",
                "Operation.send[String, Value]", "Operation.receive[String[]]", "Operation.tryReceive[String[]]",
                "Operation.choose[Value[]]", "Operation.stop[]", "State.of[String, SymInt[]]", "State.of[String, List]",
                "State.control[]", "State.get[int]", "State.data[]", "State.isError[]", "Value.of[String, SymInt[]]",
                "Value.of[String, List]", "Value.kind[]", "Value.get[int]", "Value.data[]", "Value.isBottom[]",
                "SymInt.of[long]", "SymInt.of[BigInteger]", "SymInt.negate[]", "SymInt.times[long]",
                "SymInt.times[BigInteger]", "SymInt.times[SymInt]", "SymBool.of[boolean]", "SymBool.not[]",
                "SymBool.and[SymBool]", "SymBool.or[SymBool]", "Symbolic.eval[SymBool]", "Symbolic.check[SymBool]",
                "Symbolic.check[SymBool, String]", "JmcAssert.check[boolean]", "JmcAssert.check[boolean, String]",
                "JmcAssert.check[JmcBooleanFormula]", "JmcAssert.check[JmcBooleanFormula, String]"));
        for (String n : List.of("plus", "minus", "eq", "ne", "lt", "le", "gt", "ge")) {
            known.add("SymInt." + n + "[SymInt]");
            known.add("SymInt." + n + "[long]");
        }
        assertEquals(known, found);
    }

    /** The bits of a NaN are the choice of the JVM; the method exists since JDK 20. */
    @Test
    void sh6_floatToFloat16() {
        String text = JdkFunctions.text();
        assertTrue(text.substring(text.indexOf("except")).contains("java.lang.Float.floatToFloat16"), text);
    }

    @Test
    void sh1_productOfTwoTerms() {
        refused(List.of(
                new Row("catch, the reviewer's", P000::new),
                new Row("catch, false", P001::new),
                new Row("catch of RuntimeException", P002::new),
                new Row("product with the answer", P003::new),
                new Row("in a static method", P004::new),
                new Row("BinaryOperator", P005::new),
                new Row("BiFunction", P006::new),
                new Row("bound reference", P007::new),
                new Row("lambda", P008::new),
                new Row("reduce in a list", P009::new),
                new Row("no catch", P010::new),
                new Row("constant on the right", P011::new),
                new Row("constant on the left", P012::new),
                new Row("not reached", P013::new)));
    }

    @Test
    void sh2_otherOverloads() {
        refused(List.of(
                new Row("JmcAssert.check of a formula of SMT", P014::new),
                new Row("the same with a text", P015::new)));
    }

    @Test
    void sh3_rangeOfNumbers() {
        range(List.of(
                new Row("product, catch", P016::new),
                new Row("product, no catch", P017::new),
                new Row("product, the exception is wanted", P018::new)));
    }

    @Test
    void sh4_sameForEveryTerm() {
        accepted(List.of(
                new Row("times(long)", P019::new),
                new Row("times(BigInteger)", P020::new),
                new Row("times(long), reference", P021::new),
                new Row("times(BigInteger), reference", P022::new),
                new Row("State.get after the end", P023::new),
                new Row("State.get(-1)", P024::new),
                new Row("State.get in range", P025::new),
                new Row("data().get", P026::new),
                new Row("Value.get after the end", P027::new),
                new Row("Value.get in range", P028::new),
                new Row("BOTTOM.get", P029::new),
                new Row("ERR.get", P030::new),
                new Row("data() cannot be changed", P031::new),
                new Row("data() cannot be set", P032::new),
                new Row("State without control", P033::new),
                new Row("error state with data", P034::new),
                new Row("State with null", P035::new),
                new Row("Value without kind", P036::new),
                new Row("Value with the kind of BOTTOM", P037::new),
                new Row("Value.kind", P038::new),
                new Row("of(null)", P039::new),
                new Row("plus(null)", P040::new),
                new Row("minus(null)", P041::new),
                new Row("times(null)", P042::new),
                new Row("eq(null)", P043::new),
                new Row("gt(null)", P044::new),
                new Row("and(null)", P045::new),
                new Row("or(null)", P046::new),
                new Row("send(null)", P047::new),
                new Row("choose(null)", P048::new),
                new Row("extremes", P049::new),
                new Row("eval of a constant", P050::new),
                new Row("eval(null)", P051::new),
                new Row("eval, catch of all exceptions", P052::new),
                new Row("check(null)", P053::new)));
    }

    private static final class P000 extends Shape {
        P000(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).times(s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            throw new AssertionError();
        }
    }

    private static final class P001 extends Shape {
        P001(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).times(s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P002 extends Shape {
        P002(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).times(s.get(0));
            } catch (RuntimeException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P003 extends Shape {
        P003(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).times(a.get(0).plus(s.get(0)));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P004 extends Shape {
        P004(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return S5ShapeTest.product(s.get(0), s.get(0));
        }
    }

    private static final class P005 extends Shape {
        P005(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            java.util.function.BinaryOperator<SymInt> f = SymInt::times;
            try {
                f.apply(s.get(0), s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P006 extends Shape {
        P006(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            java.util.function.BiFunction<SymInt, SymInt, SymInt> f = SymInt::times;
            try {
                f.apply(s.get(0), s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P007 extends Shape {
        P007(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            java.util.function.UnaryOperator<SymInt> f = s.get(0)::times;
            try {
                f.apply(s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P008 extends Shape {
        P008(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            java.util.function.UnaryOperator<SymInt> f = x -> x.times(x);
            try {
                f.apply(s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P009 extends Shape {
        P009(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            List<SymInt> l = new ArrayList<>(s.data());
            try {
                l.replaceAll(x -> x.times(x));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P010 extends Shape {
        P010(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            s.get(0).times(s.get(0));
            return true;
        }
    }

    private static final class P011 extends Shape {
        P011(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return Symbolic.eval(s.get(0).times(SymInt.of(2)).eq(s.get(0).plus(s.get(0))));
        }
    }

    private static final class P012 extends Shape {
        P012(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return Symbolic.eval(SymInt.of(2).times(s.get(0)).eq(s.get(0).plus(s.get(0))));
        }
    }

    private static final class P013 extends Shape {
        P013(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            if (s.isError()) {
                s.get(0).times(s.get(0));
            }
            return true;
        }
    }

    private static final class P014 extends Shape {
        P014(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                JmcAssert.check((JmcBooleanFormula) null);
            } catch (RuntimeException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P015 extends Shape {
        P015(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                JmcAssert.check((JmcBooleanFormula) null, "s5");
            } catch (RuntimeException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P016 extends Shape {
        P016(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            BigInteger f = BigInteger.ONE.shiftLeft(1 << 30);
            try {
                s.get(0).plus(1).times(f).times(f);
            } catch (ArithmeticException e) {
                return false;
            }
            return true;
        }
    }

    private static final class P017 extends Shape {
        P017(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            BigInteger f = BigInteger.ONE.shiftLeft(1 << 30);
            s.get(0).plus(1).times(f).times(f);
            return true;
        }
    }

    private static final class P018 extends Shape {
        P018(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            BigInteger f = BigInteger.ONE.shiftLeft(1 << 30);
            try {
                s.get(0).plus(1).times(f).times(f);
            } catch (ArithmeticException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P019 extends Shape {
        P019(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return Symbolic.eval(s.get(0).times(2).eq(s.get(0).plus(s.get(0))));
        }
    }

    private static final class P020 extends Shape {
        P020(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return Symbolic.eval(s.get(0).times(BigInteger.TWO).eq(s.get(0).plus(s.get(0))));
        }
    }

    private static final class P021 extends Shape {
        P021(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            java.util.function.LongFunction<SymInt> f = s.get(0)::times;
            return Symbolic.eval(f.apply(-3).eq(s.get(0).times(-3)));
        }
    }

    private static final class P022 extends Shape {
        P022(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            java.util.function.Function<BigInteger, SymInt> f = s.get(0)::times;
            return Symbolic.eval(f.apply(BigInteger.TWO).eq(s.get(0).times(2)));
        }
    }

    private static final class P023 extends Shape {
        P023(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(1);
            } catch (IndexOutOfBoundsException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P024 extends Shape {
        P024(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(-1);
            } catch (IndexOutOfBoundsException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P025 extends Shape {
        P025(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0);
            } catch (IndexOutOfBoundsException e) {
                return false;
            }
            return true;
        }
    }

    private static final class P026 extends Shape {
        P026(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.data().get(1);
            } catch (IndexOutOfBoundsException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P027 extends Shape {
        P027(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                a.get(1);
            } catch (IndexOutOfBoundsException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P028 extends Shape {
        P028(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                a.get(0);
            } catch (IndexOutOfBoundsException e) {
                return false;
            }
            return true;
        }
    }

    private static final class P029 extends Shape {
        P029(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Value.BOTTOM.get(0);
            } catch (IndexOutOfBoundsException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P030 extends Shape {
        P030(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                State.ERR.get(0);
            } catch (IndexOutOfBoundsException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P031 extends Shape {
        P031(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.data().add(s.get(0));
            } catch (UnsupportedOperationException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P032 extends Shape {
        P032(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.data().set(0, s.get(0));
            } catch (UnsupportedOperationException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P033 extends Shape {
        P033(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                State.of("", s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P034 extends Shape {
        P034(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                State.of("err", s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P035 extends Shape {
        P035(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                State.of("p", s.get(0), null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P036 extends Shape {
        P036(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Value.of("", s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P037 extends Shape {
        P037(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Value.of(Value.BOTTOM.kind(), s.get(0));
            } catch (IllegalArgumentException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P038 extends Shape {
        P038(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return a.kind().equals("i") && a.data().size() == 1 && s.data().size() == 1;
        }
    }

    private static final class P039 extends Shape {
        P039(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                SymInt.of((BigInteger) null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P040 extends Shape {
        P040(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).plus((SymInt) null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P041 extends Shape {
        P041(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).minus((SymInt) null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P042 extends Shape {
        P042(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).times((BigInteger) null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P043 extends Shape {
        P043(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).eq((SymInt) null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P044 extends Shape {
        P044(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).gt((SymInt) null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P045 extends Shape {
        P045(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).eq(1).and(null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P046 extends Shape {
        P046(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                s.get(0).eq(0).or(null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P047 extends Shape {
        P047(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Operation.send("P", null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P048 extends Shape {
        P048(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Operation.choose((Value) null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P049 extends Shape {
        P049(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return Symbolic.eval(SymInt.of(Long.MIN_VALUE).negate().eq(SymInt.of(Long.MAX_VALUE).plus(1)))
                    && Symbolic.eval(s.get(0).plus(Long.MIN_VALUE).minus(Long.MIN_VALUE).eq(s.get(0)))
                    && Symbolic.eval(s.get(0).times(Long.MIN_VALUE).times(Long.MIN_VALUE).ge(s.get(0).minus(s.get(0)).minus(1))
                            .or(s.get(0).lt(0)));
        }
    }

    private static final class P050 extends Shape {
        P050(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            return Symbolic.eval(SymBool.of(true)) && !Symbolic.eval(SymInt.of(1).eq(0)) && Symbolic.eval(s.get(0).eq(s.get(0)));
        }
    }

    private static final class P051 extends Shape {
        P051(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Symbolic.eval(null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }

    private static final class P052 extends Shape {
        P052(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Symbolic.eval(s.get(0).gt(7));
            } catch (RuntimeException e) {
                return false;
            }
            return true;
        }
    }

    private static final class P053 extends Shape {
        P053(boolean wanted) {
            super(wanted);
        }

        @Override
        boolean holds(State s, Value a) {
            try {
                Symbolic.check(null);
            } catch (NullPointerException e) {
                return true;
            }
            return false;
        }
    }
}
