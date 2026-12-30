package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.strategies.state.StateStrategy;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Writes to static fields under the {@code mp-state} strategy, in programs that the agent instruments.
 *
 * <p>The search runs the program once per execution in one JVM. The runtime runs the static initializers of the classes
 * again before each execution, and nothing else gives a static field its initial value back. So a write
 * to a static field of a class without a static initializer would still be there in the next execution. The strategy
 * ends the check with "not supported" at such a write.
 *
 * <p>Most programs here choose one of two values: one state before the choice, one execution for each value, 2
 * iterations in every mode, and the search takes value 0 first.
 *
 * <p>A class is initialised once in a JVM, and a static field that is not set again keeps its value, so each program
 * has classes of its own, and the test methods touch no static field outside a check. The programs whose
 * static initializers write are in {@link MpStaticWriteInInitializerTest}.
 */
public class MpStaticWriteRefusalTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report-static-write";

    private static final String HERE = "org.mpi_sws.jmc.test.mp.MpStaticWriteRefusalTest$";

    /** A numbered message. */
    public record Note(int n) implements MpMessage {}

    // ------------------------------------------------------------------ checks

    /**
     * Runs the checks. Not instrumented: this code runs outside a check too, where an instrumented read of a static
     * field, such as an enum constant, would wait for a scheduler that does not run.
     */
    @JmcIgnoreInstrumentation
    static final class Checks {

        static Options options(Granularity g, Store s) {
            return new Options(g, s, false, 1000, 100_000, 100_000, 0);
        }

        /** Each granularity without a store and with one. */
        static List<Options> modes() {
            return List.of(options(Granularity.BIG_STEP, Store.OFF), options(Granularity.BIG_STEP, Store.VALUE),
                    options(Granularity.EVENT, Store.FINE), options(Granularity.EVENT, Store.VALUE));
        }

        /** The outcome of a check: the number of iterations if it passes, else the message of the exception. */
        static String check(Options o, Runnable program) {
            JmcCheckerConfiguration.Builder b = new JmcCheckerConfiguration.Builder().numIterations(100).seed(1L)
                    .reportPath(REPORT_PATH);
            if (o == null) {
                b.strategyType("mp-state");
            } else {
                b.strategyConstructor(c -> new StateStrategy(o));
            }
            String outcome;
            try {
                outcome = "passed, " + new JmcModelChecker(b.build())
                        .check(new JmcFunctionalTestTarget("static-write", program::run)).getTotalIterations();
            } catch (JmcCheckerException e) {
                outcome = e.getMessage();
            }
            String mode = o == null ? "by name" : o.granularity() + "/" + o.store();
            System.out.println("STATIC " + mode + ": " + outcome);
            return outcome;
        }
    }

    /** The refusal of a write to a field, named as the write names it. */
    private static String refusal(String field) {
        return "not supported: a write to the static field " + HERE + field + " under mp-state: the class has no static"
                + " initializer that JMC runs again, so the field would keep the value in the next execution";
    }

    /**
     * The refusal of a use of a static field of {@code Counted}, which comes before that of the
     * write.
     */
    private static String refusalOfCounted(String field) {
        return "not supported: enum " + HERE + "Counted has the static field " + field
                + " that can change (it is not"
                + " final): a static field of an enum is not set again in every execution,"
                + " so a change in one"
                + " execution is seen by the next";
    }

    /** {@code main} inside {@code runMain} has the given outcome, by name and in every mode. */
    static void expect(String outcome, Runnable main) {
        List<String> all = new ArrayList<>();
        all.add(Checks.check(null, () -> MpProcess.runMain(main)));
        for (Options o : Checks.modes()) {
            all.add(Checks.check(o, () -> MpProcess.runMain(main)));
        }
        assertEquals(List.of(outcome, outcome, outcome, outcome, outcome), all);
    }

    private static final String PASSED = "passed, 2";

    // ------------------------------------------------------------------ programs

    /** With 0 main sets the flag; with 1 it requires that nobody has. True of the program: it passes. */
    private static void setsOrRequiresUnset(Runnable set, BooleanSupplier get) {
        if (Nondet.chooseIndex(2) == 0) {
            set.run();
        } else if (get.getAsBoolean()) {
            throw new AssertionError("set by another execution");
        }
    }

    /** With 0 main sets the flag; with 1 it requires that somebody has. False of the program: it fails. */
    private static void setsOrRequiresSet(Runnable set, BooleanSupplier get) {
        if (Nondet.chooseIndex(2) == 0) {
            set.run();
        } else if (!get.getAsBoolean()) {
            throw new AssertionError("not set");
        }
    }

    /** Main chooses and does nothing else. */
    static void harmless() {
        Nondet.chooseIndex(2);
    }

    // ------------------------------------------------------------------ the wrong verdicts that the refusal ends

    static class FalseError {
        static boolean s;
    }

    /** The program has no error. If the write stayed, the second execution would fail. */
    @RefusedAtFirstUse("FalseError")
    @Test
    void leakThatWouldFail_isRefused() {
        expect(refusal("FalseError.s"), () -> setsOrRequiresUnset(() -> FalseError.s = true, () -> FalseError.s));
    }

    static class FalsePass {
        static boolean s;
    }

    /** The program fails in the second execution. If the write stayed, the check would pass. */
    @RefusedAtFirstUse("FalsePass")
    @Test
    void leakThatWouldPass_isRefused() {
        expect(refusal("FalsePass.s"), () -> setsOrRequiresSet(() -> FalsePass.s = true, () -> FalsePass.s));
    }

    static class SetAgain {
        static boolean s = Boolean.parseBoolean("false");
    }

    /** The same two programs with a field that the static initializer assigns get the right verdicts. */
    @RefusedAtFirstUse("SetAgain")
    @Test
    void fieldThatTheInitializerAssigns_isAccepted() {
        expect(PASSED, () -> setsOrRequiresUnset(() -> SetAgain.s = true, () -> SetAgain.s));
        expect("Assertion error in iteration 1: not set",
                () -> setsOrRequiresSet(() -> SetAgain.s = true, () -> SetAgain.s));
    }

    // ------------------------------------------------------------------ who writes, and where

    static class ByProcess {
        static int s;
    }

    /** A process writes. */
    @RefusedAtFirstUse("ByProcess")
    @Test
    void writeByAProcess_isRefused() {
        expect(refusal("ByProcess.s"), () -> MpProcess.spawn("p", () -> ByProcess.s = 1).await());
    }

    static class BeforeRunMain {
        static int s;
    }

    /** Main writes before it calls {@code runMain}. */
    @RefusedAtFirstUse("BeforeRunMain")
    @Test
    void writeBeforeRunMain_isRefused() {
        assertEquals(refusal("BeforeRunMain.s"), Checks.check(null, () -> {
            BeforeRunMain.s = 1;
            MpProcess.runMain(MpStaticWriteRefusalTest::harmless);
        }));
    }

    static class Caught {
        static int byMain;
        static int byProcess;
    }

    /** The program catches everything around the write and goes on, in main and in a process. */
    @RefusedAtFirstUse("Caught")
    @Test
    void writeInsideCatchThrowable_isRefused() {
        expect(refusal("Caught.byMain"), () -> {
            try {
                Caught.byMain = 1;
            } catch (Throwable t) {
                // goes on
            }
            harmless();
        });
        expect(refusal("Caught.byProcess"), () -> {
            MpProcess.spawn("p", () -> {
                try {
                    Caught.byProcess = 1;
                } catch (Throwable t) {
                    // goes on
                }
                Nondet.chooseIndex(2);
            }).await();
            harmless();
        });
    }

    static class NeverWritten {
        static int s;
    }

    /** Reads of a field that nobody writes are no error. */
    @RefusedAtFirstUse("NeverWritten")
    @Test
    void readOnly_isAccepted() {
        expect(PASSED, () -> {
            assertEquals(0, NeverWritten.s);
            harmless();
            assertEquals(0, NeverWritten.s);
        });
    }

    static class Box {
        int v;
    }

    static class BoxHeir extends Box {}

    /**
     * The program writes a field of an object through a null reference and catches the exception. That is no write to a
     * static field, nor to any other.
     */
    @Test
    void instanceWriteThroughNull_isAccepted() {
        expect(PASSED, () -> {
            Box none = Nondet.chooseIndex(2) < 2 ? null : new Box();
            BoxHeir noHeir = none == null ? null : new BoxHeir();
            try {
                none.v = 1;
                throw new AssertionError("written through null");
            } catch (NullPointerException e) {
                // as in the program
            }
            try {
                noHeir.v = 1;
                throw new AssertionError("written through null");
            } catch (NullPointerException e) {
                // as in the program
            }
        });
    }

    // ------------------------------------------------------------------ constructs that write no field of the program

    enum Colour { RED, GREEN }

    interface Sizes {
        int SIZE = Integer.parseInt("3");
    }

    record Point(int x) {
        static final Point ORIGIN = new Point(Integer.parseInt("0"));
    }

    static class Asserts {
        static int half(int n) {
            assert n % 2 == 0 : "odd";
            return n / 2;
        }
    }

    private static String name(Colour c) {
        switch (c) {
            case RED:
                return "red";
            default:
                return "other";
        }
    }

    /**
     * The compiler writes static fields for an enum, a switch over an enum, an {@code assert},
     * and a constant of a record that is computed: all in static initializers, of their own
     * classes.
     */
    @RefusedAtFirstUse
    @Test
    void fieldsOfTheCompiler_areAccepted() {
        expect(PASSED, () -> {
            harmless();
            assertEquals("other", name(Colour.GREEN));
            assertEquals(0, Point.ORIGIN.x());
            assertEquals(2, Asserts.half(4));
            Runnable r = new Runnable() {
                @Override
                public void run() {
                    assertEquals(2, Colour.values().length);
                }
            };
            r.run();
        });
    }

    // ------------------------------------------------------------------ refused although harmless

    /** The number is 3 in every execution; the field is no compile-time constant: refused. */
    @Test
    void computedFieldOfAnInterface_isRefused() {
        expect("not supported: class " + HERE + "Sizes"
                        + " is an interface with a field that is not a constant",
                () -> assertEquals(3, Sizes.SIZE));
    }

    static class Parent {
        static int s = Integer.parseInt("1");
    }

    static class Heir extends Parent {}

    static class DeclaresIt {
        static int s = Integer.parseInt("1");
    }

    /**
     * The field is declared in a class whose initializer assigns it, and the write names a subclass that has none:
     * the class that declares the field decides, so the write is accepted like one that names the declaring class.
     */
    @RefusedAtFirstUse("Parent")
    @Test
    void inheritedFieldWrittenThroughSubclass_isAccepted() {
        // One check only: every execution of it, also the second, must find the initial value again.
        assertEquals(PASSED, Checks.check(null, () -> MpProcess.runMain(() -> {
            harmless();
            assertEquals(1, Parent.s);
            Heir.s = 2;
            assertEquals(2, Parent.s);
        })));
        expect(PASSED, () -> {
            harmless();
            DeclaresIt.s = 2;
            assertEquals(2, DeclaresIt.s);
        });
    }

    static class Base {
        static boolean s;
    }

    static class Derived extends Base {
        static int other = Integer.parseInt("1");

        static void set() {
            s = true;
        }

        static boolean get() {
            return s;
        }
    }

    /**
     * The field belongs to a class without an initializer, and the write names a subclass that has one. The
     * initializer of the subclass does not give the field of the superclass its value back, so the write is refused
     * like a write that names the superclass. Accepted, the program below would pass although it fails.
     */
    @RefusedAtFirstUse("Derived")
    @Test
    void fieldOfAClassWithoutInitializerWrittenThroughRegisteredSubclass_isRefused() {
        expect(refusal("Base.s"), () -> setsOrRequiresSet(Derived::set, Derived::get));
    }

    static class AfterMain {
        static boolean s;
    }

    /** A write by main after {@code runMain} has returned is a write of the program like any other. */
    @RefusedAtFirstUse("AfterMain")
    @Test
    void writeAfterRunMainReturned_isRefused() {
        for (Options o : Checks.modes()) {
            assertEquals(refusal("AfterMain.s"), Checks.check(o, () -> {
                MpProcess.runMain(MpStaticWriteRefusalTest::harmless);
                AfterMain.s = true;
            }));
        }
    }

    static class Node {
        static int last;
        final int id;

        Node() {
            this(++last);
        }

        Node(int id) {
            this.id = id;
        }
    }

    /**
     * The agent also reports a write in the arguments of a constructor's call of {@code this(...)} or
     * {@code super(...)}, so it is refused like any other write of the program.
     */
    @RefusedAtFirstUse("Node")
    @Test
    void writeInTheArgumentsOfThisCall_isRefused() {
        assertEquals(refusal("Node.last"),
                Checks.check(null, () -> MpProcess.runMain(() -> {
                    harmless();
                    assertEquals(1, new Node().id);
                })));
    }

    enum Counted {
        ONE;

        static int fromOutside;
        static boolean fromInside;

        static void set() {
            fromInside = true;
        }
    }

    /**
     * The initializer of an enum is not run again: a write from another class is refused, in the
     * enum's terms.
     */
    @Test
    void fieldOfAnEnum_isRefused() {
        expect(refusalOfCounted("fromOutside"), () -> Counted.fromOutside = 1);
    }

    /**
     * The code of an enum reports no event, but its own uses of such a field are refused as well.
     * Value 0 comes first, so the first execution has the write.
     */
    @Test
    void writeByTheEnumItself_isRefused() {
        expect(refusalOfCounted("fromInside"),
                () -> setsOrRequiresSet(Counted::set, () -> Counted.fromInside));
    }

    // ------------------------------------------------------------------ limits: a pass that should fail

    private static void passesAndShouldFail(Runnable set, BooleanSupplier get) {
        for (Options o : Checks.modes()) {
            // Only the first check of the JVM starts from the initial value, but the write of value 0 comes first.
            assertEquals(PASSED, Checks.check(o, () -> MpProcess.runMain(() -> setsOrRequiresSet(set, get))));
        }
    }

    static class Mixed {
        static boolean s;
        static int other = Integer.parseInt("1");
    }

    /**
     * A documented limit, a pass that should fail. The class has a static initializer, which does not assign the field.
     * With a field that it assigns the check fails, see {@link #fieldThatTheInitializerAssigns_isAccepted}.
     */
    @RefusedAtFirstUse("Mixed")
    @Test
    void fieldThatTheInitializerDoesNotAssign_isNotNoticed() {
        passesAndShouldFail(() -> Mixed.s = true, () -> Mixed.s);
    }

    static class OnlyAssert {
        static boolean s;

        static void set(int n) {
            assert n == 1 : "one";
            s = true;
        }
    }

    /** The same limit, a pass that should fail: the class has a static initializer only because of an assert. */
    @RefusedAtFirstUse("OnlyAssert")
    @Test
    void fieldBesideAnAssert_isNotNoticed() {
        passesAndShouldFail(() -> OnlyAssert.set(1), () -> OnlyAssert.s);
    }

    static class ByCleanup {
        static boolean s;
    }

    static class ByCleanupSetAgain {
        static boolean s = Boolean.parseBoolean("false");
    }

    /**
     * With 0 main waits for ever, the check ends process p, and p's handler sets the flag. With 1 main sends p a
     * message, and requires a flag that nobody has set.
     */
    private static void handlerSets(Runnable set, BooleanSupplier get) {
        CommunicationModel m = CommunicationModel.P2P;
        MpProcess.Handle p = MpProcess.spawn("p", () -> {
            try {
                Channel.recv(m);
            } catch (Throwable ended) {
                set.run();
                throw ended;
            }
        });
        if (Nondet.chooseIndex(2) == 0) {
            Channel.recv(m);
        }
        Channel.send(m, p.tid(), new Note(1));
        p.await();
        if (!get.getAsBoolean()) {
            throw new AssertionError("not set");
        }
    }

    /**
     * A documented limit, a pass that should fail. Code of a process that the check has ended is not asked about its
     * writes to static fields, and the value it leaves is there in the next execution. With a field that the
     * initializer assigns the check fails as the program does.
     */
    @RefusedAtFirstUse("ByCleanup")
    @Test
    void writeByCleanupCode_isNotNoticed() {
        for (Options o : Checks.modes()) {
            String limit = Checks.check(o, () -> MpProcess.runMain(
                    () -> handlerSets(() -> ByCleanup.s = true, () -> ByCleanup.s)));
            assertTrue(limit.startsWith("passed, "), limit);
            String control = Checks.check(o, () -> MpProcess.runMain(
                    () -> handlerSets(() -> ByCleanupSetAgain.s = true, () -> ByCleanupSetAgain.s)));
            assertTrue(control.startsWith("Assertion error in iteration ") && control.endsWith(": not set"), control);
        }
    }

    // ------------------------------------------------------------------ two checks in one JVM

    static class First {
        static int s;
    }

    /** A refused check does not change the outcome of a later one, and is refused again with the same message. */
    @RefusedAtFirstUse("First")
    @Test
    void checkAfterARefusedOne_isNotRefused() {
        Runnable writes = () -> MpProcess.runMain(() -> First.s = 1);
        assertEquals(refusal("First.s"), Checks.check(null, writes));
        assertEquals(PASSED, Checks.check(null, () -> MpProcess.runMain(MpStaticWriteRefusalTest::harmless)));
        assertEquals(refusal("First.s"), Checks.check(null, writes));
    }

    static class Left {
        static int s;
    }

    /**
     * A limit, a failure that the program does not have. The event of a static write comes after the write, so the
     * refused write has happened, and a later check in the same JVM starts from its value.
     */
    @RefusedAtFirstUse("Left")
    @Test
    void refusedWrite_isThereForTheNextCheck() {
        assertEquals(refusal("Left.s"), Checks.check(null, () -> MpProcess.runMain(() -> Left.s = 1)));
        assertEquals("Assertion error in iteration 0: expected: <0> but was: <1>",
                Checks.check(null, () -> MpProcess.runMain(() -> assertEquals(0, Left.s))));
    }

    static class Counter {
        static int s = Integer.parseInt("1");
    }

    /**
     * The initializers run again before each execution of a check, also before its first. So a second check in the same
     * JVM starts from the initial value of a field that its initializer assigns, not from what the first check left.
     */
    @RefusedAtFirstUse("Counter")
    @Test
    void secondCheckOfAcceptedWrites_startsFromTheInitialValue() {
        Runnable counts = () -> MpProcess.runMain(() -> {
            harmless();
            assertEquals(1, Counter.s++);
        });
        assertEquals(PASSED, Checks.check(null, counts));
        assertEquals(PASSED, Checks.check(null, counts));
    }

    /** Sets the static field {@code name} by reflection; a failure of the lookup ends the program. */
    private static void setByReflection(Class<?> named, String name, Object value) {
        try {
            Field f = named == ReflectedSub.class ? named.getField(name) : named.getDeclaredField(name);
            if (value instanceof Integer i) {
                f.setInt(null, i);
            } else {
                f.set(null, value);
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    static class Reflected {
        static boolean s;
        static int n;
    }

    /** A write by {@code Field.set} is a write like any other: the class has no initializer, so it is refused. */
    @RefusedAtFirstUse("Reflected")
    @Test
    void writeByReflection_isRefused() {
        expect(refusal("Reflected.s"), () -> setByReflection(Reflected.class, "s", true));
    }

    /** The typed forms are seen too, here {@code setInt} called by a process. */
    @RefusedAtFirstUse("Reflected")
    @Test
    void typedWriteByReflectionOfAProcess_isRefused() {
        expect(
                refusal("Reflected.n"),
                () -> MpProcess.spawn("p", () -> setByReflection(Reflected.class, "n", 1)).await());
    }

    static class ReflectedSetAgain {
        static boolean s = false;
    }

    /** The initializer assigns the field in every execution, so the write by reflection is accepted. */
    @RefusedAtFirstUse("ReflectedSetAgain")
    @Test
    void writeByReflectionToAFieldThatTheInitializerAssigns_isAccepted() {
        expect(
                PASSED,
                () ->
                        setsOrRequiresUnset(
                                () -> setByReflection(ReflectedSetAgain.class, "s", true),
                                () -> ReflectedSetAgain.s));
    }

    public static class ReflectedBase {
        public static boolean inherited;
    }

    public static class ReflectedSub extends ReflectedBase {}

    /** The field is looked up in a subclass; the class that declares it decides. */
    @RefusedAtFirstUse("ReflectedBase")
    @Test
    void writeByReflectionToAnInheritedField_isRefused() {
        expect(refusal("ReflectedBase.inherited"), () -> setByReflection(ReflectedSub.class, "inherited", true));
    }
}
