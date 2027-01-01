package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

/** The order of static initialisers: S5-TESTS.md 21 (F2). One JVM for each method, or the first one decides. */
class S5InitTest {

    static int one() {
        return 1;
    }

    // ---- two processes, two classes that read each other

    static final class A {
        static final int X = B.y() + 1;

        static int x() {
            return X;
        }
    }

    static final class B {
        static final int Y = A.x() + 1;

        static int y() {
            return Y;
        }
    }

    /** Bad if A was not the first. */
    private static final class ReadsA extends S5Loop {
        ReadsA() {
            super("wrong");
        }

        @Override
        protected int number() {
            return A.x() == 1 ? 1 : 0;
        }
    }

    private static final class ReadsB extends S5Loop {
        ReadsB() {
            super("wrong");
        }

        @Override
        protected int number() {
            return B.y() > 5 ? 1 : 0;
        }
    }

    private static void inOrder(boolean readerOfAFirst) {
        SymInt x = SymInt.variable("x");
        State zero = State.of("p", SymInt.of(0));
        StateMachineProgram.Builder p = StateMachineProgram.builder();
        p = readerOfAFirst ? p.process("P", zero, new ReadsA()).process("Q", zero, new ReadsB())
                : p.process("Q", zero, new ReadsB()).process("P", zero, new ReadsA());
        Report r = new ObligationRunner(p.build(), 1, List.of(Template.named("a").state("P", State.of("p", x))
                .state("Q", State.of("p", SymInt.variable("y"))).build())).run();
        System.out.println("S5 TEXT initialisers, reader of A first " + readerOfAFirst + ": "
                + r.toString().replace('\n', ' '));
        System.out.println("S5 RATE initialisers, reader of A first " + readerOfAFirst + ": " + r.answer().name());
        assertEquals(Answer.UNSUPPORTED, r.answer(), r.toString());
        assertEquals(0, r.programs(), r.toString());
    }

    @Test
    void f2_readerOfAFirst() {
        inOrder(true);
    }

    @Test
    void f2_readerOfBFirst() {
        inOrder(false);
    }

    // ---- throughAThird

    static final class A0 { static final int X = B0.y() + 1; static int x() { return X; } }
    static final class B0 { static final int Y = C0.z() + 1; static int y() { return Y; } }
    static final class C0 { static final int Z = A0.x() + 1; static int z() { return Z; } }

    private static final class M0 extends S5AddedTest.Biased {
        M0(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A0.x() - 3;
        }
    }

    @Test
    void f2_throughAThird() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughAThird", M0::new)));
    }

    // ---- throughANestedClass

    static final class A1 { static final int X = In.Y + one(); static final class In { static final int Y = A1.X + one(); } }

    private static final class M1 extends S5AddedTest.Biased {
        M1(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A1.X - 2;
        }
    }

    @Test
    void f2_throughANestedClass() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughANestedClass", M1::new)));
    }

    // ---- throughAMethodCall

    static final class A2 { static final int X = help(); static int help() { return B2.Y + one(); } }
    static final class B2 { static final int Y = deeper(); static int deeper() { return again(); } static int again() { return A2.X + one(); } }

    private static final class M2 extends S5AddedTest.Biased {
        M2(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A2.X - 2;
        }
    }

    @Test
    void f2_throughAMethodCall() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughAMethodCall", M2::new)));
    }

    // ---- throughAnEnum

    enum A3 { ONLY; final int x; A3() { x = B3.Y + one(); } static int x() { return ONLY == null ? 0 : ONLY.x; } }
    static final class B3 { static final int Y = A3.x() + one(); }

    private static final class M3 extends S5AddedTest.Biased {
        M3(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A3.x() - 2;
        }
    }

    @Test
    void f2_throughAnEnum() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughAnEnum", M3::new)));
    }

    // ---- throughASuperclass

    static class A4 { static final int X = B4.Y + one(); }
    static final class B4 extends A4 { static final int Y = A4.X + one(); }

    private static final class M4 extends S5AddedTest.Biased {
        M4(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A4.X - 2;
        }
    }

    @Test
    void f2_throughASuperclass() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughASuperclass", M4::new)));
    }

    // ---- throughALambda

    static final class A5 { static final int X = ((java.util.function.IntSupplier) () -> B5.Y + one()).getAsInt(); }
    static final class B5 { static final int Y = A5.X + one(); }

    private static final class M5 extends S5AddedTest.Biased {
        M5(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A5.X - 2;
        }
    }

    @Test
    void f2_throughALambda() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughALambda", M5::new)));
    }

    // ---- throughAnObject

    static final class A6 { static final int X = new H6().get(); }
    static final class H6 { int get() { return B6.Y + one(); } }
    static final class B6 { static final int Y = A6.X + one(); }

    private static final class M6 extends S5AddedTest.Biased {
        M6(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A6.X - 2;
        }
    }

    @Test
    void f2_throughAnObject() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughAnObject", M6::new)));
    }

    // ---- throughAnInterface

    interface A7 { int X = B7.Y + S5InitTest.one(); }
    static final class B7 { static final int Y = A7.X + one(); }

    private static final class M7 extends S5AddedTest.Biased {
        M7(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A7.X - 2;
        }
    }

    @Test
    void f2_throughAnInterface() {
        S5AddedTest.refused(List.of(new S5AddedTest.Row("throughAnInterface", M7::new)));
    }

    // ---- chain

    static final class A8 { static final int X = B8.Y + one(); }
    static final class B8 { static final int Y = C8.Z + one(); }
    static final class C8 { static final int Z = one(); }

    private static final class M8 extends S5AddedTest.Biased {
        M8(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A8.X - 3;
        }
    }

    @Test
    void f2_chain() {
        S5AddedTest.accepted(List.of(new S5AddedTest.Row("chain", M8::new)));
    }

    // ---- commonClass

    static final class A9 { static final int X = C9.Z + one(); }
    static final class B9 { static final int Y = C9.Z + one(); }
    static final class C9 { static final int Z = one(); }

    private static final class M9 extends S5AddedTest.Biased {
        M9(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A9.X - B9.Y;
        }
    }

    @Test
    void f2_commonClass() {
        S5AddedTest.accepted(List.of(new S5AddedTest.Row("commonClass", M9::new)));
    }

    // ---- ownEarlierField

    static final class A10 { static final int W = one(); static final int X = W + one(); }

    private static final class M10 extends S5AddedTest.Biased {
        M10(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A10.X - 2;
        }
    }

    @Test
    void f2_ownEarlierField() {
        S5AddedTest.accepted(List.of(new S5AddedTest.Row("ownEarlierField", M10::new)));
    }

    // ---- enumWithArguments

    enum A11 { ONE(1), TWO(2); final int x; A11(int x) { this.x = x; } }

    private static final class M11 extends S5AddedTest.Biased {
        M11(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A11.TWO.x - 2;
        }
    }

    @Test
    void f2_enumWithArguments() {
        S5AddedTest.accepted(List.of(new S5AddedTest.Row("enumWithArguments", M11::new)));
    }

    // ---- namedInMethodsOnly

    static final class A12 { static final int X = one(); static int other() { return B12.Y; } }
    static final class B12 { static final int Y = one(); static int other() { return A12.X; } }

    private static final class M12 extends S5AddedTest.Biased {
        M12(int bias) {
            super(bias);
        }

        @Override
        int value() {
            return A12.X - 1 + A12.other() - B12.other();
        }
    }

    @Test
    void f2_namedInMethodsOnly() {
        S5AddedTest.recorded(List.of(new S5AddedTest.Row("namedInMethodsOnly", M12::new)));
    }
}
