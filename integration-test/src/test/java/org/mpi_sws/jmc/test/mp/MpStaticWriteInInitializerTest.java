package org.mpi_sws.jmc.test.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.test.mp.MpStaticWriteRefusalTest.Checks;

/**
 * Static initializers that write a static field of a class that has none, under the {@code mp-state} strategy. The
 * runtime runs every registered initializer of the JVM again in later checks too, so these tests can change the
 * outcome of one another, and of any other test in the same JVM: run one method at a time.
 */
public class MpStaticWriteInInitializerTest {

    private static final String REPORT_PATH = "build/test-results/jmc-report-static-write";

    /** The refusal of a write to a field, named as the write names it. */
    private static String refusal(String field) {
        return "not supported: a write to the static field org.mpi_sws.jmc.test.mp.MpStaticWriteInInitializerTest$"
                + field + " under mp-state: the class has no static initializer that JMC runs again, so the field would"
                + " keep the value in the next execution";
    }

    static class Target {
        static int s;
    }

    static class Writer {
        static int own = Integer.parseInt("1");

        static {
            Target.s = 5;
        }
    }

    /** The initializer writes the field of a class that has none; it is repeated, so the value is always there. */
    @Test
    void initializerWritingAnotherClass_isAccepted() {
        MpStaticWriteRefusalTest.expect("passed, 2", () -> {
            MpStaticWriteRefusalTest.harmless();
            assertEquals(1, Writer.own);
            assertEquals(5, Target.s);
        });
    }

    /** Counts the runs of an initializer over all executions. Not instrumented, so nothing is reported for it. */
    @JmcIgnoreInstrumentation
    static final class Runs {
        private static int n;

        static int next() {
            return ++n;
        }

        static int count() {
            return n;
        }
    }

    static class TargetCounted {
        static int s;
    }

    static class WriterCounted {
        static int own = Integer.parseInt("1");

        static {
            TargetCounted.s = Runs.next();
        }
    }

    /** The initializer runs once in each of the two executions, and each finds the value of its own run. */
    @Test
    void initializerWritingAnotherClass_runsOnceInEachExecution() {
        assertEquals("passed, 2", Checks.check(null, () -> MpProcess.runMain(() -> {
            MpStaticWriteRefusalTest.harmless();
            assertEquals(1, WriterCounted.own);
            assertEquals(Runs.count(), TargetCounted.s);
        })));
        assertEquals(2, Runs.count());
    }

    static class TargetLater {
        static int s;
    }

    static class WriterLater {
        static int own = Integer.parseInt("1");

        static {
            TargetLater.s = 5;
        }
    }

    /** The write of the initializer is accepted; the same field written by the program afterwards is refused. */
    @Test
    void programWritingTheFieldLater_isRefused() {
        MpStaticWriteRefusalTest.expect(refusal("TargetLater.s"), () -> {
            assertEquals(1, WriterLater.own);
            TargetLater.s = 6;
        });
    }

    static class TargetSometimes {
        static int s;
    }

    static class WriterSometimes {
        static int own = Integer.parseInt("1");

        static {
            if (TargetSometimes.s < 2) {
                TargetSometimes.s++;
            }
        }
    }

    /**
     * A limit, a failure that the program does not have. The initializer writes on its first two runs only, and what it
     * writes depends on the value that the execution before left. The first execution finds 1, as every one should.
     */
    @Test
    void initializerWritingOnSomeRuns_isNotNoticed() {
        assertEquals("Assertion error in iteration 1: expected: <1> but was: <2>",
                Checks.check(null, () -> MpProcess.runMain(() -> {
                    MpStaticWriteRefusalTest.harmless();
                    assertEquals(1, WriterSometimes.own);
                    assertEquals(1, TargetSometimes.s);
                })));
    }

    static class TargetEarly {
        static int s;
    }

    static class WriterEarly {
        static int own = Integer.parseInt("1");

        static {
            TargetEarly.s = 5;
        }
    }

    /**
     * A limit, a failure that the program does not have. The program reads the field before it uses the class whose
     * initializer writes it. In a later execution that initializer has already run, at the start.
     */
    @Test
    void readBeforeTheFirstUseOfTheWriter_isNotNoticed() {
        assertEquals("Assertion error in iteration 1: expected: <0> but was: <5>",
                Checks.check(null, () -> MpProcess.runMain(() -> {
                    MpStaticWriteRefusalTest.harmless();
                    assertEquals(0, TargetEarly.s);
                    assertEquals(1, WriterEarly.own);
                })));
    }

    static class TargetUnused {
        static int s;
    }

    static class WriterUnused {
        static int own = Integer.parseInt("1");

        static {
            TargetUnused.s = 5;
        }
    }

    static class TargetControl {
        static int s;
    }

    static class WriterControl {
        static int own = Integer.parseInt("1");

        static {
            TargetControl.s = 5;
        }
    }

    /**
     * A limit, a pass that should fail. With one value the program uses the class whose initializer writes the field;
     * with the other it requires the written value without using the class, and fails. The search takes value 0 first:
     * if that is the value without the use, the failure is found, else the initializer has run in between.
     */
    @Test
    void executionThatDoesNotUseTheWriter_isNotNoticed() {
        assertEquals("Assertion error in iteration 0: expected: <5> but was: <0>",
                Checks.check(null, () -> MpProcess.runMain(() -> {
                    if (Nondet.chooseIndex(2) == 1) {
                        assertEquals(1, WriterControl.own);
                    } else {
                        assertEquals(5, TargetControl.s);
                    }
                })));
        assertEquals("passed, 2", Checks.check(null, () -> MpProcess.runMain(() -> {
            if (Nondet.chooseIndex(2) == 0) {
                assertEquals(1, WriterUnused.own);
            } else {
                assertEquals(5, TargetUnused.s);
            }
        })));
    }

    static class Below extends Above {
        static int s = Integer.parseInt("3");
    }

    static class Above {
        static int own = Integer.parseInt("1");

        static {
            Below.s = 7;
        }
    }

    /** The initializer of a superclass writes a field of the subclass, whose own initializer has not begun. */
    @Test
    void superclassInitializerWritingTheSubclass_isAccepted() {
        MpStaticWriteRefusalTest.expect("passed, 2", () -> {
            MpStaticWriteRefusalTest.harmless();
            assertEquals(3, Below.s);
            assertEquals(1, Above.own);
        });
    }

    static class Target2 {
        static int s;
    }

    static class Writer2 {
        static int own = Integer.parseInt("1");

        static {
            Target2.s = 5;
        }
    }

    /** A check whose program has such an initializer changes nothing for a later check of a program without it. */
    @Test
    void checkAfterOneWithSuchAnInitializer_isNotRefused() {
        assertEquals("passed, 1", Checks.check(null, () -> MpProcess.runMain(() -> assertEquals(1, Writer2.own))));
        assertEquals("passed, 2", Checks.check(null, () -> MpProcess.runMain(MpStaticWriteRefusalTest::harmless)));
    }

    static class Target3 {
        static int s;
    }

    static class Writer3 {
        static int own = Integer.parseInt("1");

        static {
            Target3.s = 5;
        }
    }

    /**
     * A check with another strategy, which refuses no such write, initialises a class whose initializer writes a field
     * of a class that has none. A later check of a program that uses neither class passes.
     */
    @Test
    void checkAfterOneOfAnotherStrategy_isNotRefused() throws Exception {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().numIterations(1).seed(1L).strategyType("random")
                .reportPath(REPORT_PATH).build())
                .check(new JmcFunctionalTestTarget("first", () -> assertEquals(1, Writer3.own)));
        assertEquals("passed, 2", Checks.check(null, () -> MpProcess.runMain(MpStaticWriteRefusalTest::harmless)));
    }

    static class TargetFilled {
        static int s;
    }

    static class Filler {
        static int own = fill();

        static int fill() {
            TargetFilled.s = 7;
            return 1;
        }
    }

    /** A write in a method that an initializer calls is a write of that initializer. */
    @Test
    void methodCalledByAnInitializer_isAccepted() {
        MpStaticWriteRefusalTest.expect("passed, 2", () -> {
            MpStaticWriteRefusalTest.harmless();
            assertEquals(1, Filler.own);
            assertEquals(7, TargetFilled.s);
        });
    }

    static class Held {
        static int s = Integer.parseInt("0");
    }

    static class WriterFirst {
        static int own = Integer.parseInt("1");

        static {
            Held.s = 5;
        }
    }

    /**
     * A documented limit, a failure that the program does not have. The initializers are run again in the order in
     * which the classes were first used, and a class counts as used when its initializer begins: the writing class
     * comes before the class of the field, whose own initializer then sets the field back to 0 in the second
     * execution.
     */
    @Test
    void initializerWritingAClassUsedAfterIt_isUndoneInTheNextExecution() {
        assertEquals("Assertion error in iteration 1: expected: <5> but was: <0>",
                Checks.check(null, () -> MpProcess.runMain(() -> {
                    MpStaticWriteRefusalTest.harmless();
                    assertEquals(1, WriterFirst.own);
                    assertEquals(5, Held.s);
                })));
    }

    static class CountedByInterface {
        static int n;

        static int next() {
            return ++n;
        }
    }

    interface Numbered {
        int FIRST = CountedByInterface.next();
    }

    /**
     * The initializer of an interface is not run again, so a write that it makes is not repeated and is refused like
     * a write of the program.
     */
    @Test
    void writeUnderTheInitializerOfAnInterface_isRefused() {
        assertEquals(refusal("CountedByInterface.n"), Checks.check(null, () -> MpProcess.runMain(() -> {
            MpStaticWriteRefusalTest.harmless();
            assertEquals(1, Numbered.FIRST);
        })));
    }

    static class Source {
        static boolean done = Boolean.parseBoolean("false");
    }

    static class Copy {
        static boolean seen = Source.done;
    }

    /**
     * A documented limit, a failure that the program does not have. The initializer of one class reads a field of
     * another. Its class is used first, so it is run again first and copies what the first execution left in the
     * field, before the field's own class sets it back: the second execution finds the copy set, which no execution
     * of the program does. The limit is one of the order in which the runtime runs initializers again; once that
     * order is the one in which the initializers finished, this program passes and the test must expect it.
     */
    @Test
    void initializerReadingAnotherClass_copiesTheValueOfTheExecutionBefore() {
        assertEquals("Assertion error in iteration 1: expected: <false> but was: <true>",
                Checks.check(null, () -> MpProcess.runMain(() -> {
                    MpStaticWriteRefusalTest.harmless();
                    assertEquals(false, Copy.seen);
                    Source.done = true;
                })));
    }

    static class CountedBelowAClass {
        static int n;

        static int next() {
            return ++n;
        }
    }

    interface NumberedBelow {
        int FIRST = CountedBelowAClass.next();
    }

    static class UsesTheInterface {
        static int own = NumberedBelow.FIRST;
    }

    /**
     * The innermost initializer decides: the write is made under the initializer of an interface, which is not run
     * again, although the initializer of a registered class that uses the interface is further out on the stack.
     */
    @Test
    void writeUnderAnInterfaceInitializerBelowAClassInitializer_isRefused() {
        assertEquals(refusal("CountedBelowAClass.n"), Checks.check(null, () -> MpProcess.runMain(() -> {
            MpStaticWriteRefusalTest.harmless();
            assertEquals(1, UsesTheInterface.own);
        })));
    }
}
