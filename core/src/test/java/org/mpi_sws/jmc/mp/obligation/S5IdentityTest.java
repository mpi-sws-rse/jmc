package org.mpi_sws.jmc.mp.obligation;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.obligation.S5AddedTest.Row;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

/**
 * Comparison of references in a transition: S5-TESTS.md 21 (F1, F3). value() is 0 if the construct does what it
 * should; the wrong candidate adds 1.
 */
@SuppressWarnings({"unused", "StringEquality", "NumberEquality"})
class S5IdentityTest {

    @Test
    void f1_refused() {
        S5AddedTest.refused(List.of(
                new Row("states", R000::new),
                new Row("states, not equal", R001::new),
                new Row("values", R002::new),
                new Row("terms", R003::new),
                new Row("control point and literal", R004::new),
                new Row("new String", R005::new),
                new Row("literals", R006::new),
                new Row("strings, not equal", R007::new),
                new Row("small Integer", R008::new),
                new Row("large Integer", R009::new),
                new Row("Long", R010::new),
                new Row("objects", R011::new),
                new Row("own class", R012::new),
                new Row("this", R013::new),
                new Row("arrays", R014::new),
                new Row("lambdas", R015::new),
                new Row("classes", R016::new),
                new Row("conditional expression", R017::new),
                new Row("in a lambda", R018::new),
                new Row("in a helper", R019::new),
                new Row("in a static initialiser", R020::new),
                new Row("in an own equals", R021::new),
                new Row("type variable", R022::new),
                new Row("Objects in a list", R023::new),
                new Row("interface comparison in a loop", R024::new),
                new Row("IdentityHashMap", R025::new),
                new Row("identityHashCode", R026::new),
                new Row("doubleToRawLongBits", R027::new),
                new Row("floatToRawIntBits", R028::new)));
    }

    @Test
    void f1_accepted() {
        S5AddedTest.accepted(List.of(
                new Row("null", R029::new),
                new Row("not null", R030::new),
                new Row("null on the left", R031::new),
                new Row("enum constants", R032::new),
                new Row("enum, not equal", R033::new),
                new Row("enum by a method", R034::new),
                new Row("enum in a field", R035::new),
                new Row("enum of two branches", R036::new),
                new Row("enum as a parameter", R037::new),
                new Row("instanceof", R038::new),
                new Row("instanceof with a pattern", R039::new),
                new Row("switch on a string", R040::new),
                new Row("switch on an enum", R041::new),
                new Row("String.equals", R042::new),
                new Row("Objects.equals of strings", R043::new),
                new Row("int", R044::new),
                new Row("long", R045::new),
                new Row("char", R046::new),
                new Row("boolean", R047::new),
                new Row("Integer and int", R048::new),
                new Row("doubleToLongBits", R049::new),
                new Row("floatToIntBits", R050::new)));
    }

    @Test
    void f1_either() {
        S5AddedTest.recorded(List.of(
                new Row("enum and Object", R051::new),
                new Row("enum and interface", R052::new),
                new Row("contains, the same object", R053::new),
                new Row("contains, another object", R054::new),
                new Row("indexOf", R055::new),
                new Row("remove an object", R056::new),
                new Row("Arrays.asList, contains", R057::new),
                new Row("Objects.equals", R058::new),
                new Row("equals", R059::new),
                new Row("List.equals", R060::new),
                new Row("record equals", R061::new),
                new Row("lambda, contains", R062::new),
                new Row("list of states, contains", R063::new),
                new Row("enum in a list", R064::new),
                new Row("enum in an array", R065::new),
                new Row("enum in values()", R066::new),
                new Row("enum in a loop", R067::new),
                new Row("enum and a null variable", R068::new)));
    }

    private static final class Bare { }

    private interface Sided { }

    private enum Side implements Sided { LEFT, RIGHT }

    private static Side side(int i) {
        return i == 0 ? Side.LEFT : Side.RIGHT;
    }

    private static final class Located {
        private final Side side;

        Located(Side side) {
            this.side = side;
        }
    }

    private record Holds(Bare b) { }

    private static final class Helper {
        static boolean same(Object a, Object b) {
            return a == b;
        }

        static <T> boolean equal(T a, T b) {
            return a == b;
        }

        static boolean isLeft(Side s) {
            return s == Side.LEFT;
        }
    }

    private static final class AtTheStart {
        static final int X = new Bare().equals(null) || same() ? 1 : 0;

        private static boolean same() {
            Object a = new Bare();
            return a == new Bare();
        }
    }

    private static final class Quick {
        @Override
        public boolean equals(Object o) {
            return this == o || o instanceof Quick;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    private static final class R000 extends S5AddedTest.Biased {
        R000(int bias) {
            super(bias);
        }

        @Override
        int value() {
            State a = State.of("a");
            return a == State.of("a") ? 1 : 0;
        }
    }

    private static final class R001 extends S5AddedTest.Biased {
        R001(int bias) {
            super(bias);
        }

        @Override
        int value() {
            State a = State.of("a");
            return a != State.of("a") ? 0 : 1;
        }
    }

    private static final class R002 extends S5AddedTest.Biased {
        R002(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Value a = Value.of("a");
            return a == Value.of("a") ? 1 : 0;
        }
    }

    private static final class R003 extends S5AddedTest.Biased {
        R003(int bias) {
            super(bias);
        }

        @Override
        int value() {
            SymInt a = SymInt.of(1);
            return a == SymInt.of(1) ? 1 : 0;
        }
    }

    private static final class R004 extends S5AddedTest.Biased {
        R004(int bias) {
            super(bias);
        }

        @Override
        int value() {
            String a = State.of("a").control();
            return a == "a" ? 0 : 1;
        }
    }

    private static final class R005 extends S5AddedTest.Biased {
        R005(int bias) {
            super(bias);
        }

        @Override
        int value() {
            String a = new String("a");
            return a == "a" ? 1 : 0;
        }
    }

    private static final class R006 extends S5AddedTest.Biased {
        R006(int bias) {
            super(bias);
        }

        @Override
        int value() {
            String a = "a";
            String b = "a";
            return a == b ? 0 : 1;
        }
    }

    private static final class R007 extends S5AddedTest.Biased {
        R007(int bias) {
            super(bias);
        }

        @Override
        int value() {
            String a = new String("a");
            return a != "a" ? 0 : 1;
        }
    }

    private static final class R008 extends S5AddedTest.Biased {
        R008(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Integer a = 5;
            Integer b = 5;
            return a == b ? 0 : 1;
        }
    }

    private static final class R009 extends S5AddedTest.Biased {
        R009(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Integer a = 1000;
            Integer b = 1000;
            return a == b ? 1 : 0;
        }
    }

    private static final class R010 extends S5AddedTest.Biased {
        R010(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Long a = 5L;
            Long b = 5L;
            return a == b ? 0 : 1;
        }
    }

    private static final class R011 extends S5AddedTest.Biased {
        R011(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object a = new Bare();
            Object b = new Bare();
            return a == b ? 1 : 0;
        }
    }

    private static final class R012 extends S5AddedTest.Biased {
        R012(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            return a == new Bare() ? 1 : 0;
        }
    }

    private static final class R013 extends S5AddedTest.Biased {
        R013(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object a = new Bare();
            return a == this ? 1 : 0;
        }
    }

    private static final class R014 extends S5AddedTest.Biased {
        R014(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int[] a = new int[1];
            int[] b = new int[1];
            return a == b ? 1 : 0;
        }
    }

    private static final class R015 extends S5AddedTest.Biased {
        R015(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Runnable a = () -> { };
            Runnable b = () -> { };
            return a == b ? 1 : 0;
        }
    }

    private static final class R016 extends S5AddedTest.Biased {
        R016(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Class<?> a = getClass();
            return a == Bare.class ? 1 : 0;
        }
    }

    private static final class R017 extends S5AddedTest.Biased {
        R017(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            Bare b = new Bare();
            boolean c = one() == 1 ? a == b : a != b;
            return c ? 1 : 0;
        }
    }

    private static final class R018 extends S5AddedTest.Biased {
        R018(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Predicate<Bare> p = x -> x == null || x == new Bare();
            return p.test(new Bare()) ? 1 : 0;
        }
    }

    private static final class R019 extends S5AddedTest.Biased {
        R019(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Helper.same(new Bare(), new Bare()) ? 1 : 0;
        }
    }

    private static final class R020 extends S5AddedTest.Biased {
        R020(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return AtTheStart.X;
        }
    }

    private static final class R021 extends S5AddedTest.Biased {
        R021(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Quick().equals(new Quick()) ? 0 : 1;
        }
    }

    private static final class R022 extends S5AddedTest.Biased {
        R022(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Helper.<Bare>equal(new Bare(), new Bare()) ? 1 : 0;
        }
    }

    private static final class R023 extends S5AddedTest.Biased {
        R023(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Object> l = new ArrayList<>();
            l.add(new Bare());
            return l.get(0) == new Bare() ? 1 : 0;
        }
    }

    private static final class R024 extends S5AddedTest.Biased {
        R024(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object a = new Bare();
            for (int i = 0; i < 2; i++) {
                if (a == new Bare()) {
                    return 1;
                }
            }
            return 0;
        }
    }

    private static final class R025 extends S5AddedTest.Biased {
        R025(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new java.util.IdentityHashMap<Bare, Integer>().size();
        }
    }

    private static final class R026 extends S5AddedTest.Biased {
        R026(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return System.identityHashCode(new Bare()) & 1;
        }
    }

    private static final class R027 extends S5AddedTest.Biased {
        R027(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return (int) Double.doubleToRawLongBits(0.0);
        }
    }

    private static final class R028 extends S5AddedTest.Biased {
        R028(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Float.floatToRawIntBits(0.0f);
        }
    }

    private static final class R029 extends S5AddedTest.Biased {
        R029(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            return a == null ? 1 : 0;
        }
    }

    private static final class R030 extends S5AddedTest.Biased {
        R030(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            return a != null ? 0 : 1;
        }
    }

    private static final class R031 extends S5AddedTest.Biased {
        R031(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            return null == a ? 1 : 0;
        }
    }

    private static final class R032 extends S5AddedTest.Biased {
        R032(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side a = Side.LEFT;
            return a == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R033 extends S5AddedTest.Biased {
        R033(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side a = Side.LEFT;
            return a != Side.RIGHT ? 0 : 1;
        }
    }

    private static final class R034 extends S5AddedTest.Biased {
        R034(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return side(one()) == Side.RIGHT ? 0 : 1;
        }
    }

    private static final class R035 extends S5AddedTest.Biased {
        R035(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Located(Side.LEFT).side == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R036 extends S5AddedTest.Biased {
        R036(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side a = one() == 1 ? Side.LEFT : Side.RIGHT;
            return a == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R037 extends S5AddedTest.Biased {
        R037(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Helper.isLeft(Side.LEFT) ? 0 : 1;
        }
    }

    private static final class R038 extends S5AddedTest.Biased {
        R038(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object a = new Bare();
            return a instanceof Bare ? 0 : 1;
        }
    }

    private static final class R039 extends S5AddedTest.Biased {
        R039(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object a = Side.LEFT;
            return a instanceof Side s && s.ordinal() == 0 ? 0 : 1;
        }
    }

    private static final class R040 extends S5AddedTest.Biased {
        R040(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return switch (State.of("a").control()) {
                case "a" -> 0;
                case "b" -> 1;
                default -> 1;
            };
        }
    }

    private static final class R041 extends S5AddedTest.Biased {
        R041(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return switch (side(one())) {
                case RIGHT -> 0;
                case LEFT -> 1;
            };
        }
    }

    private static final class R042 extends S5AddedTest.Biased {
        R042(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new String("a").equals("a") ? 0 : 1;
        }
    }

    private static final class R043 extends S5AddedTest.Biased {
        R043(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return java.util.Objects.equals(new String("a"), "a") ? 0 : 1;
        }
    }

    private static final class R044 extends S5AddedTest.Biased {
        R044(int bias) {
            super(bias);
        }

        @Override
        int value() {
            int a = one();
            return a == 1 ? 0 : 1;
        }
    }

    private static final class R045 extends S5AddedTest.Biased {
        R045(int bias) {
            super(bias);
        }

        @Override
        int value() {
            long a = one();
            return a == 1L ? 0 : 1;
        }
    }

    private static final class R046 extends S5AddedTest.Biased {
        R046(int bias) {
            super(bias);
        }

        @Override
        int value() {
            char a = "a".charAt(0);
            return a == 'a' ? 0 : 1;
        }
    }

    private static final class R047 extends S5AddedTest.Biased {
        R047(int bias) {
            super(bias);
        }

        @Override
        int value() {
            boolean a = one() == 1;
            return a == true ? 0 : 1;
        }
    }

    private static final class R048 extends S5AddedTest.Biased {
        R048(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Integer a = 1000;
            return a == 1000 ? 0 : 1;
        }
    }

    private static final class R049 extends S5AddedTest.Biased {
        R049(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return (int) Double.doubleToLongBits(0.0);
        }
    }

    private static final class R050 extends S5AddedTest.Biased {
        R050(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Float.floatToIntBits(0.0f);
        }
    }

    private static final class R051 extends S5AddedTest.Biased {
        R051(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object a = Side.LEFT;
            return a == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R052 extends S5AddedTest.Biased {
        R052(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Sided a = Side.LEFT;
            return a == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R053 extends S5AddedTest.Biased {
        R053(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            List<Bare> l = new ArrayList<>();
            l.add(a);
            return l.contains(a) ? 0 : 1;
        }
    }

    private static final class R054 extends S5AddedTest.Biased {
        R054(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            List<Bare> l = new ArrayList<>();
            l.add(a);
            return l.contains(new Bare()) ? 1 : 0;
        }
    }

    private static final class R055 extends S5AddedTest.Biased {
        R055(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            List<Bare> l = new ArrayList<>();
            l.add(a);
            return l.indexOf(a);
        }
    }

    private static final class R056 extends S5AddedTest.Biased {
        R056(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            List<Bare> l = new ArrayList<>();
            l.add(a);
            return l.remove(new Bare()) ? 1 : 0;
        }
    }

    private static final class R057 extends S5AddedTest.Biased {
        R057(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            return java.util.Arrays.asList(a, new Bare()).contains(a) ? 0 : 1;
        }
    }

    private static final class R058 extends S5AddedTest.Biased {
        R058(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            List<Bare> l = new ArrayList<>();
            l.add(a);
            return java.util.Objects.equals(a, new Bare()) ? 1 : 0;
        }
    }

    private static final class R059 extends S5AddedTest.Biased {
        R059(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Bare().equals(new Bare()) ? 1 : 0;
        }
    }

    private static final class R060 extends S5AddedTest.Biased {
        R060(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Bare a = new Bare();
            List<Bare> l = new ArrayList<>();
            l.add(a);
            return l.equals(List.of(a)) ? 0 : 1;
        }
    }

    private static final class R061 extends S5AddedTest.Biased {
        R061(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Holds(new Bare()).equals(new Holds(new Bare())) ? 1 : 0;
        }
    }

    private static final class R062 extends S5AddedTest.Biased {
        R062(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Runnable a = () -> { };
            return List.of(a).contains(a) ? 0 : 1;
        }
    }

    private static final class R063 extends S5AddedTest.Biased {
        R063(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return List.of(State.of("a")).contains(State.of("a")) ? 0 : 1;
        }
    }

    private static final class R064 extends S5AddedTest.Biased {
        R064(int bias) {
            super(bias);
        }

        @Override
        int value() {
            List<Side> l = List.of(Side.LEFT);
            return l.get(0) == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R065 extends S5AddedTest.Biased {
        R065(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side[] l = {Side.LEFT};
            return l[0] == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R066 extends S5AddedTest.Biased {
        R066(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Side.values()[0] == Side.LEFT ? 0 : 1;
        }
    }

    private static final class R067 extends S5AddedTest.Biased {
        R067(int bias) {
            super(bias);
        }

        @Override
        int value() {
            for (Side s : Side.values()) {
                if (s == Side.RIGHT) {
                    return 0;
                }
            }
            return 1;
        }
    }

    private static final class R068 extends S5AddedTest.Biased {
        R068(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Side a = null;
            return a == Side.LEFT ? 1 : 0;
        }
    }
}
