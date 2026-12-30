package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.obligation.S5AddedTest.Row;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Classes that begin although the code names them only as a constant: S5-TESTS.md 24. */
@SuppressWarnings({"unused", "ResultOfMethodCallIgnored"})
class S5ClassUseTest {
    /** What the initialisers leave behind. */
    static final class Noted {
        static int n;
    }

    static int clock() {
        return (int) (System.nanoTime() >>> 4) & 1;
    }

    private static <T> Class<T> same(Class<T> c) {
        return c;
    }

    private static <E extends Enum<E>> void first(Class<E> c) {
        Enum<?> e = Enum.valueOf(c, "ONE");
    }

    private static Object none() {
        return null;
    }

    private static boolean isNull(C018 c) {
        return c == null;
    }

    private enum Side { LEFT, RIGHT }

    private record Pair(int a, String b) { }

    @Test
    void cu1_begins() {
        S5AddedTest.refused(List.of(
                new Row("EnumSet.allOf", U000::new),
                new Row("EnumSet.noneOf", U001::new),
                new Row("EnumMap", U002::new),
                new Row("getEnumConstants", U003::new),
                new Row("Enum.valueOf", U004::new),
                new Row("Enum.valueOf, class from a helper", U005::new),
                new Row("Enum.valueOf in a helper", U006::new),
                new Row("constant in a lambda", U007::new),
                new Row("constant captured", U008::new),
                new Row("Enum::valueOf", U009::new),
                new Row("constant passed to a helper", U010::new),
                new Row("method reference, called", U011::new),
                new Row("method reference, not called", U012::new),
                new Row("constructor reference", U013::new)));
    }

    @Test
    void cu2_doesNotBegin() {
        S5AddedTest.accepted(List.of(
                new Row("array", U014::new),
                new Row("array of arrays", U015::new),
                new Row("cast", U016::new),
                new Row("instanceof", U017::new),
                new Row("variable and parameter", U018::new)));
    }

    @Test
    void cu3_ordinary() {
        S5AddedTest.accepted(List.of(
                new Row("own valueOf", U019::new),
                new Row("values", U020::new),
                new Row("switch", U021::new),
                new Row("record", U022::new),
                new Row("lambda", U023::new)));
    }

    // ---------------------------------------------------------------- CU4: assert in a nested class

    static final class Outer {
        static {
            Noted.n = clock();
        }

        static final class Inner extends S5AddedTest.Biased {
            Inner(int bias) {
                super(bias);
            }

            @Override
            int value() {
                assert none() == null;
                return 0;
            }
        }
    }

    @Test
    void cu4_assertInANestedClass() {
        S5AddedTest.recorded(List.of(new Row("assert, clock in the class around it", Outer.Inner::new)));
    }

    // ---------------------------------------------------------------- CU5: a held class

    private enum Held {
        ONE;

        static {
            Noted.n = clock();
        }
    }

    private static final class HoldsAClass extends S5Loop {
        private final Class<Held> held = Held.class;

        @Override
        protected int number() {
            Enum<?> e = Enum.valueOf(held, "ONE");
            return Noted.n;
        }
    }

    private static final class HoldsAClassGiven<E extends Enum<E>> extends S5Loop {
        private final Class<E> held;

        HoldsAClassGiven(Class<E> held) {
            this.held = held;
        }

        @Override
        protected int number() {
            Enum<?> e = Enum.valueOf(held, "ONE");
            return Noted.n;
        }
    }

    private static void refused(String what, StateMachine m) {
        for (int i = 0; i < 40; i++) {
            Report r = S5ScanTest.run(m, 1);
            if (i == 0) {
                System.out.println("S5 TEXT CU " + what + ": " + r.toString().replace('\n', ' '));
            }
            assertEquals(Answer.UNSUPPORTED, r.answer(), what + ": " + r);
            assertEquals(0, r.programs(), what + ": " + r);
        }
    }

    @Test
    void cu5_heldClass() {
        refused("constant in a field", new HoldsAClass());
    }

    @Test
    void cu5_heldClassGiven() {
        refused("class given to the constructor", new HoldsAClassGiven<>(Held.class));
    }

    // ---------------------------------------------------------------- CU1: a dynamic constant

    /** For the class made by hand, which is in another run-time package. */
    public static final class Shared {
        /** What the initialiser of the enum leaves behind. */
        public static int n;
    }

    /** Begins by the dynamic constant only. */
    public enum Dynamic {
        /** The constant. */
        ONE;

        static {
            Shared.n = clock();
        }
    }

    /**
     * {@code class S5Dynamic extends S5Loop} with {@code number()} = load the dynamic constant ONE of type Dynamic, drop
     * it, and return Shared.n. The compiler of Java 17 makes no such constants.
     */
    private static byte[] dynamicClass(String name) throws IOException {
        String shared = Shared.class.getName().replace('.', '/');
        String loop = S5Loop.class.getName().replace('.', '/');
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bytes);
        out.writeInt(0xCAFEBABE);
        out.writeInt(61);
        out.writeShort(28);
        String[] texts = {null, name, loop, "<init>", "()V", "number", "()I", "Code", "BootstrapMethods", shared, "n",
            "I", "ONE", "L" + Dynamic.class.getName().replace('.', '/') + ";", "java/lang/invoke/ConstantBootstraps",
            "enumConstant",
            "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;)Ljava/lang/Enum;"};
        for (int i = 1; i <= 16; i++) {
            out.writeByte(1);
            out.writeUTF(texts[i]);
        }
        int[][] rest = {{7, 1}, {7, 2}, {7, 9}, {7, 14}, {12, 3, 4}, {10, 18, 21}, {12, 10, 11}, {9, 19, 23},
            {12, 15, 16}, {10, 20, 25}};
        for (int[] entry : rest) { // 17 to 26
            out.writeByte(entry[0]);
            for (int i = 1; i < entry.length; i++) {
                out.writeShort(entry[i]);
            }
        }
        // 27 would be the handle, 28 the type of the constant, 29 the constant.
        out.writeByte(15);
        out.writeByte(6);
        out.writeShort(26);
        return finish(out, bytes);
    }

    private static byte[] finish(DataOutputStream out, ByteArrayOutputStream bytes) throws IOException {
        out.writeByte(12);
        out.writeShort(12);
        out.writeShort(13);
        out.writeByte(17);
        out.writeShort(0);
        out.writeShort(28);
        out.writeShort(0x21);
        out.writeShort(17);
        out.writeShort(18);
        out.writeShort(0);
        out.writeShort(0);
        out.writeShort(2);
        method(out, 1, 3, 4, new int[] {42, 183, 0, 22, 177});
        method(out, 4, 5, 6, new int[] {18, 29, 87, 178, 0, 24, 172});
        out.writeShort(1);
        out.writeShort(8);
        out.writeInt(6);
        out.writeShort(1);
        out.writeShort(27);
        out.writeShort(0);
        byte[] all = bytes.toByteArray();
        all[8] = 0;
        all[9] = 30;
        return all;
    }

    private static void method(DataOutputStream out, int access, int name, int type, int[] code) throws IOException {
        out.writeShort(access);
        out.writeShort(name);
        out.writeShort(type);
        out.writeShort(1);
        out.writeShort(7);
        out.writeInt(12 + code.length);
        out.writeShort(1);
        out.writeShort(1);
        out.writeInt(code.length);
        for (int b : code) {
            out.writeByte(b);
        }
        out.writeShort(0);
        out.writeShort(0);
    }

    @Test
    void cu1_dynamicConstant() throws Exception {
        String name = "s5made/S5Dynamic";
        byte[] file = dynamicClass(name);
        class Makes extends ClassLoader {
            Makes() {
                super(S5ClassUseTest.class.getClassLoader());
            }

            Class<?> define() {
                return defineClass(null, file, 0, file.length);
            }

            @Override
            public java.io.InputStream getResourceAsStream(String asked) {
                return asked.equals(name + ".class") ? new java.io.ByteArrayInputStream(file)
                        : super.getResourceAsStream(asked);
            }
        }

        StateMachine m = (StateMachine) new Makes().define().getConstructor().newInstance();
        refused("dynamic constant", m);
        // The class is a good one: it runs, and its constant begins the enum.
        assertEquals(State.of("p", org.mpi_sws.jmc.mp.symbolic.SymInt.of(0)),
                m.next(State.of("p", org.mpi_sws.jmc.mp.symbolic.SymInt.of(0)), Value.of("i",
                        org.mpi_sws.jmc.mp.symbolic.SymInt.of(0))));
    }

    private enum C000 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U000 extends S5AddedTest.Biased {
        U000(int bias) {
            super(bias);
        }

        @Override
        int value() {
            java.util.EnumSet.allOf(C000.class);
            return Noted.n;
        }
    }

    private enum C001 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U001 extends S5AddedTest.Biased {
        U001(int bias) {
            super(bias);
        }

        @Override
        int value() {
            java.util.EnumSet.noneOf(C001.class);
            return Noted.n;
        }
    }

    private enum C002 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U002 extends S5AddedTest.Biased {
        U002(int bias) {
            super(bias);
        }

        @Override
        int value() {
            new java.util.EnumMap<C002, Integer>(C002.class);
            return Noted.n;
        }
    }

    private enum C003 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U003 extends S5AddedTest.Biased {
        U003(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object o = C003.class.getEnumConstants();
            return Noted.n;
        }
    }

    private enum C004 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U004 extends S5AddedTest.Biased {
        U004(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Enum<?> e = Enum.valueOf(C004.class, "ONE");
            return Noted.n;
        }
    }

    private enum C005 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U005 extends S5AddedTest.Biased {
        U005(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Class<C005> c = same(C005.class);
            Enum<?> e = Enum.valueOf(c, "ONE");
            return Noted.n;
        }
    }

    private enum C006 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U006 extends S5AddedTest.Biased {
        U006(int bias) {
            super(bias);
        }

        @Override
        int value() {
            first(C006.class);
            return Noted.n;
        }
    }

    private enum C007 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U007 extends S5AddedTest.Biased {
        U007(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Supplier<Enum<?>> f = () -> Enum.valueOf(C007.class, "ONE");
            f.get();
            return Noted.n;
        }
    }

    private enum C008 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U008 extends S5AddedTest.Biased {
        U008(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Class<C008> c = C008.class;
            Supplier<Enum<?>> f = () -> Enum.valueOf(c, "TWO");
            f.get();
            return Noted.n;
        }
    }

    private enum C009 {
        ONE, TWO;

        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U009 extends S5AddedTest.Biased {
        U009(int bias) {
            super(bias);
        }

        @Override
        int value() {
            java.util.function.BiFunction<Class<C009>, String, C009> f = Enum::valueOf;
            Object o = f.apply(C009.class, "ONE");
            return Noted.n;
        }
    }

    private static final class C010 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U010 extends S5AddedTest.Biased {
        U010(int bias) {
            super(bias);
        }

        @Override
        int value() {
            same(C010.class);
            return Noted.n;
        }
    }

    private static final class C011 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U011 extends S5AddedTest.Biased {
        U011(int bias) {
            super(bias);
        }

        @Override
        int value() {
            IntSupplier f = C011::zero;
            return f.getAsInt() + Noted.n;
        }
    }

    private static final class C012 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U012 extends S5AddedTest.Biased {
        U012(int bias) {
            super(bias);
        }

        @Override
        int value() {
            IntSupplier f = C012::zero;
            return Noted.n;
        }
    }

    private static final class C013 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U013 extends S5AddedTest.Biased {
        U013(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Supplier<Object> f = C013::new;
            f.get();
            return Noted.n;
        }
    }

    private static final class C014 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U014 extends S5AddedTest.Biased {
        U014(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new C014[1].length - 1;
        }
    }

    private static final class C015 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U015 extends S5AddedTest.Biased {
        U015(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new C015[2][3].length - 2;
        }
    }

    private static final class C016 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U016 extends S5AddedTest.Biased {
        U016(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object o = none();
            C016 c = (C016) o;
            return c == null ? 0 : 1;
        }
    }

    private static final class C017 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U017 extends S5AddedTest.Biased {
        U017(int bias) {
            super(bias);
        }

        @Override
        int value() {
            Object o = "a";
            return o instanceof C017 ? 1 : 0;
        }
    }

    private static final class C018 {
        static {
            Noted.n = clock();
        }

        static int zero() {
            return 0;
        }
    }

    private static final class U018 extends S5AddedTest.Biased {
        U018(int bias) {
            super(bias);
        }

        @Override
        int value() {
            C018 c = null;
            return isNull(c) ? 0 : 1;
        }
    }

    private static final class U019 extends S5AddedTest.Biased {
        U019(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Side.valueOf("LEFT").ordinal();
        }
    }

    private static final class U020 extends S5AddedTest.Biased {
        U020(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return Side.values().length - 2;
        }
    }

    private static final class U021 extends S5AddedTest.Biased {
        U021(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return switch (Side.valueOf("RIGHT")) {
                case LEFT -> 1;
                case RIGHT -> 0;
            };
        }
    }

    private static final class U022 extends S5AddedTest.Biased {
        U022(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return new Pair(1, "a").equals(new Pair(1, "a")) ? 0 : 1;
        }
    }

    private static final class U023 extends S5AddedTest.Biased {
        U023(int bias) {
            super(bias);
        }

        @Override
        int value() {
            IntSupplier f = () -> Side.LEFT.ordinal();
            return f.getAsInt();
        }
    }
}
