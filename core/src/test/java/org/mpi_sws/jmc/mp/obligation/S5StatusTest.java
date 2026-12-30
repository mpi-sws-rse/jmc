package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * The status of assertions belongs to the class at its initialisation: S5-TESTS.md 20 (AS), and errors of static
 * initialisers without the scan (JL). The compiler asks for the status of the outermost class, which is this one.
 * A class keeps the status of its initialisation for the whole JVM, so a test that switches assertions off has classes
 * of its own.
 */
class S5StatusTest {

    /** The status of classes without one of their own, before the first test here. */
    private static final boolean DEFAULT = S5ScanTest.class.desiredAssertionStatus();

    /** The status belongs to the class loader: other tests of this JVM need theirs. */
    @AfterEach
    void putBack() {
        ClassLoader loader = S5StatusTest.class.getClassLoader();
        loader.setDefaultAssertionStatus(DEFAULT);
        loader.setClassAssertionStatus(S5StatusTest.class.getName(), DEFAULT);
        loader.setClassAssertionStatus(S5StatusLooks.class.getName(), DEFAULT);
    }

    private static void status(boolean on) {
        S5StatusTest.class.getClassLoader().setClassAssertionStatus(S5StatusTest.class.getName(), on);
        assertEquals(on, S5StatusTest.class.desiredAssertionStatus());
    }

    private static void is(Answer expected, StateMachine m) {
        for (int i = 0; i < 10; i++) {
            Report r = S5ScanTest.run(m, 1);
            if (i == 0) {
                System.out.println("S5 TEXT status, " + m.getClass().getSimpleName() + ": "
                        + r.toString().replace('\n', ' '));
            }
            assertEquals(expected, r.answer(), "run " + i + ": " + r);
        }
    }

    /** Its candidate fails if the assertion of look is checked, and holds otherwise. */
    private abstract static class Asserting extends S5Loop {
        @Override
        protected int number() {
            look();
            return 0;
        }

        abstract void look();
    }

    private static final class OffThenOn extends Asserting {
        static int begun = 1;

        @Override
        void look() {
            assert use == null : "s5";
        }
    }

    @Test
    void as1_offThenOn() {
        status(false);
        assertEquals(1, OffThenOn.begun);
        status(true);
        is(Answer.UNSUPPORTED, new OffThenOn());
    }

    private static final class OnThenOff extends Asserting {
        static int begun = 1;

        @Override
        void look() {
            assert use == null : "s5";
        }
    }

    private static final class OnThenOffHolds extends Asserting {
        static int begun = 1;

        @Override
        void look() {
            assert use != null : "s5";
        }
    }

    @Test
    void as2_onThenOff() {
        status(true);
        assertEquals(1, OnThenOff.begun);
        assertEquals(1, OnThenOffHolds.begun);
        status(false);
        // Checked, but refused all the same: the present status counts too.
        is(Answer.UNSUPPORTED, new OnThenOff());
        is(Answer.UNSUPPORTED, new OnThenOffHolds());
    }

    private static final class Outer extends Asserting {
        static int begun = 1;

        @Override
        void look() {
            assert use != null;
            Inner.look(use);
        }

        private static final class Inner {
            static int begun = 1;

            static void look(String use) {
                assert use == null : "s5";
            }
        }
    }

    /** The outer class checks its assertion, the nested one does not. */
    @Test
    void as3_outerOnNestedOff() {
        status(true);
        assertEquals(1, Outer.begun);
        status(false);
        assertEquals(1, Outer.Inner.begun);
        status(true);
        is(Answer.UNSUPPORTED, new Outer());
    }

    private static final class Outer2 extends Asserting {
        static int begun = 1;

        @Override
        void look() {
            Inner.look(use);
        }

        private static final class Inner {
            static int begun = 1;

            static void look(String use) {
                assert use == null : "s5";
            }
        }
    }

    /** Only the nested class has an assertion; it would be checked, but the present status counts too. */
    @Test
    void as3_nestedOn() {
        status(true);
        assertEquals(1, Outer2.Inner.begun);
        status(false);
        is(Answer.UNSUPPORTED, new Outer2());
    }

    private interface Looks {
        default void look(String use) {
            assert use == null : "s5";
        }
    }

    private static final class ByInterface extends Asserting implements Looks {
        @Override
        void look() {
            look(use);
        }
    }

    @Test
    void as4_interfaceOn() {
        status(true);
        is(Answer.FAILED, new ByInterface());
    }

    private static final class ByInterfaceOff extends Asserting implements S5StatusLooks {
        @Override
        void look() {
            look(use);
        }
    }

    @Test
    void as4_interfaceOff() {
        status(false);
        S5StatusTest.class.getClassLoader().setClassAssertionStatus(S5StatusLooks.class.getName(), false);
        is(Answer.UNSUPPORTED, new ByInterfaceOff());
    }

    private static final class ByLambda extends Asserting {
        @Override
        void look() {
            Runnable r = () -> {
                assert use == null : "s5";
            };
            r.run();
        }
    }

    @Test
    void as4_lambdaOn() {
        status(true);
        is(Answer.FAILED, new ByLambda());
    }

    private static final class ByLambdaOff extends Asserting {
        @Override
        void look() {
            Runnable r = () -> {
                assert use == null : "s5";
            };
            r.run();
        }
    }

    @Test
    void as4_lambdaOff() {
        status(false);
        is(Answer.UNSUPPORTED, new ByLambdaOff());
    }

    private static final class Late {
        static void look(String use) {
            assert use == null : "s5";
        }
    }

    private static final class InitialisesLate extends Asserting {
        @Override
        void look() {
            Late.look(use);
        }
    }

    @Test
    void as5_initialisedInTheRunOn() {
        status(true);
        is(Answer.FAILED, new InitialisesLate());
    }

    private static final class LateOff {
        static void look(String use) {
            assert use == null : "s5";
        }
    }

    private static final class InitialisesLateOff extends Asserting {
        @Override
        void look() {
            LateOff.look(use);
        }
    }

    @Test
    void as5_initialisedInTheRunOff() {
        status(false);
        // The first run decides: a later one finds the class initialised.
        assertEquals(0, S5ScanTest.run(new InitialisesLateOff(), 1).programs());
        is(Answer.UNSUPPORTED, new InitialisesLateOff());
    }

    private static final class SwitchesOff extends Asserting {
        @Override
        void look() {
            getClass().getClassLoader().setDefaultAssertionStatus(false);
            Late.look(use);
        }
    }

    @Test
    void as5_switchedOffByTheProcess() {
        status(true);
        is(Answer.UNSUPPORTED, new SwitchesOff());
    }

    // ---------------------------------------------------------------- without the scan: the class stays unusable

    private static final class Throws1 {
        static int x = Integer.parseInt("s5");
    }

    private static final class CatchesLinkage extends S5Loop {
        @Override
        protected int number() {
            try {
                return Throws1.x;
            } catch (LinkageError e) {
                return 0;
            }
        }
    }

    private static final class Throws2 {
        static int x = Integer.parseInt("s5");
    }

    private static final class CatchesAll extends S5Loop {
        @Override
        protected int number() {
            try {
                return Throws2.x;
            } catch (Throwable e) {
                return 0;
            }
        }
    }

    private static Report withoutScan(StateMachine m) {
        StateMachineProgram p = StateMachineProgram.builder().process("P", State.of("p"), m).build();
        ObligationRunner o = new ObligationRunner(p, 1, java.util.List.of(
                Template.named("a").state("P", State.of("p")).build(),
                Template.named("b").state("P", State.of("q")).build()));
        o.scanCode = false;
        return o.run();
    }

    private static void unusable(StateMachine m, boolean required) {
        boolean proved = false;
        for (int call = 1; call <= 2; call++) {
            Report r = withoutScan(m);
            System.out.println("S5 TEXT unusable, call " + call + ": " + r.toString().replace('\n', ' '));
            for (String t : java.util.List.of("a", "b")) {
                System.out.println("S5 RATE unusable, " + m.getClass().getSimpleName() + " " + call + " " + t + ": "
                        + r.result(t, 1).answer().name());
                proved |= r.result(t, 1).answer() != Answer.UNSUPPORTED;
            }
        }
        Report clean = withoutScan(new S5Loop());
        System.out.println("S5 TEXT unusable, clean afterwards: " + clean.answer().name());
        assertTrue(clean.answer() == Answer.PROVED_UNDER_THE_ASSUMPTIONS || clean.toString().contains("JVM"), clean.toString());
        assertFalse(required && proved, "an obligation is not UNSUPPORTED");
    }

    @Test
    void jl2_linkageErrorCaught() {
        unusable(new CatchesLinkage(), false);
    }

    @Test
    void jl2_allCaught() {
        unusable(new CatchesAll(), false);
    }

    private static final class Throws3 {
        static int x = Integer.parseInt("s5");
    }

    private static final class CatchesTheLaterError extends S5Loop {
        @Override
        protected int number() {
            try {
                return Throws3.x;
            } catch (NoClassDefFoundError e) {
                return 0;
            }
        }
    }

    /** The first use ends with the error of the initialiser, which the check sees; each later one is swallowed. */
    @Test
    void jl2b_laterErrorCaught() {
        unusable(new CatchesTheLaterError(), true);
    }
}
