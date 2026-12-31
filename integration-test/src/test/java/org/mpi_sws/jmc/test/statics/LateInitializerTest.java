package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.StaticInitOrder;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The clean-up code of a stopped task, or a thread that it starts, is the first code in the JVM that uses a class. The
 * static initializer has events, and it has to run to its end, or no later execution can use the class.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class LateInitializerTest {

    static class Box {
        int value;

        Box(int value) {
            this.value = value;
        }
    }

    /** What an initializer does: accesses to fields, an atomic operation and a monitor. */
    static Box make(int n) {
        AtomicInteger count = new AtomicInteger(n);
        Box box = new Box(0);
        synchronized (box) {
            box.value = count.incrementAndGet();
        }
        return box;
    }

    // One for each row, since a class is initialized once in a JVM.
    static class A1 { static int n = 0; static Box box = make(n); }

    static class A2 { static int n = 0; static Box box = make(n); }

    static class A3 { static int n = 0; static Box box = make(n); }

    static class A4 { static int n = 0; static Box box = make(n); }

    static class B1 { static int n = 0; static Box box = make(n); }

    static class B2 { static int n = 0; static Box box = make(n); }

    static class B3 { static int n = 0; static Box box = make(n); }

    static class B4 { static int n = 0; static Box box = make(n); }

    static class C1 { static int n = 0; static Box box = make(n); }

    static class D1 { static int n = 0; static Box box = make(n); }

    static class D2 { static int n = 0; static Box box = make(n); }

    static class D3 { static int n = 0; static Box box = make(n); }

    static class D4 { static int n = 0; static Box box = make(n); }

    /** Its initializer needs the one of another class. */
    static class Outer {
        static Box box = new Box(Inner.box.value);
    }

    static class Inner { static int n = 0; static Box box = make(n); }

    static class Fails {
        static int n = 0;

        static {
            n = 1 / n;
        }
    }

    static class WithAPool {
        static ExecutorService pool = Executors.newFixedThreadPool(1);
    }

    static class WithAThread {
        static int n = 0;

        static {
            new Thread(() -> n++).start();
        }
    }

    private record Use(Runnable first, Runnable read) {}

    // Not static: with managed statics a static field of an instrumented class cannot be used outside a check.
    private final Map<String, Use> uses = Map.ofEntries(
            Map.entry("A random", new Use(() -> A1.box.value++, () -> expect(A1.box.value))),
            Map.entry("A pct", new Use(() -> A2.box.value++, () -> expect(A2.box.value))),
            Map.entry("A fair-pct", new Use(() -> A3.box.value++, () -> expect(A3.box.value))),
            Map.entry("A trust", new Use(() -> A4.box.value++, () -> expect(A4.box.value))),
            Map.entry("B random", new Use(() -> B1.box.value++, () -> expect(B1.box.value))),
            Map.entry("B pct", new Use(() -> B2.box.value++, () -> expect(B2.box.value))),
            Map.entry("B fair-pct", new Use(() -> B3.box.value++, () -> expect(B3.box.value))),
            Map.entry("B trust", new Use(() -> B4.box.value++, () -> expect(B4.box.value))),
            Map.entry("D random", new Use(() -> D1.box.value++, () -> expect(D1.box.value))),
            Map.entry("D pct", new Use(() -> D2.box.value++, () -> expect(D2.box.value))),
            Map.entry("D fair-pct", new Use(() -> D3.box.value++, () -> expect(D3.box.value))),
            Map.entry("D trust", new Use(() -> D4.box.value++, () -> expect(D4.box.value))),
            Map.entry("C trust", new Use(() -> C1.box.value++, () -> expect(C1.box.value))));

    private static void expect(int value) {
        if (value != 1) {
            throw new AssertionError("box holds " + value);
        }
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(20)
                .seed(1L).reportPath("build/test-results/late-initializer").build())
                .check(new JmcFunctionalTestTarget("late", program::run));
    }

    /** A daemon that waits for ever and then runs the code; main waits until it does. */
    private static void waitForEver(Runnable cleanUp) {
        Object monitor = new Object();
        boolean[] waits = new boolean[1];
        Thread t = new Thread(() -> {
            synchronized (monitor) {
                waits[0] = true;
                monitor.notifyAll();
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                } finally {
                    cleanUp.run();
                }
            }
        });
        t.setDaemon(true);
        t.start();
        synchronized (monitor) {
            while (!waits[0]) {
                try {
                    monitor.wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    /** Whether JMC runs the initializers itself, in every execution anew. */
    private static boolean isManaged() {
        return "on".equals(System.getProperty("jmc.managedStatics"));
    }

    /** The program, then another one that uses the class as usual. */
    private static void checkBoth(String strategy, Use use, Runnable program) throws Exception {
        // The later executions do not run the initializer again: no execution uses the class.
        JmcModelCheckerReport first = check(strategy, program);
        assertNull(first.getErrorMessage());
        assertTrue(first.getTotalIterations() > 0);
        JmcModelCheckerReport next = check(strategy, use.read);
        assertNull(next.getErrorMessage());
        assertTrue(next.getTotalIterations() > 0);
    }

    /** Fails if the row did not come to an initializer that has begun late: it would show nothing then. */
    private static void beginsLate(Row row) throws Exception {
        int before = StaticInitOrder.lateOnesForTest();
        row.run();
        assertTrue(isManaged() || StaticInitOrder.lateOnesForTest() > before, "no initializer has begun late");
    }

    private interface Row {
        void run() throws Exception;
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void afterAWaitForEver(String strategy) throws Exception {
        Use use = uses.get("A " + strategy);
        beginsLate(() -> checkBoth(strategy, use, () -> waitForEver(use.first)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void afterAFailedAssumption(String strategy) throws Exception {
        Use use = uses.get("B " + strategy);
        // Read here: clean-up code can end at an access to a field.
        Runnable first = use.first;
        beginsLate(() -> checkBoth(strategy, use, () -> assumeFalseThen(first)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void afterAFailedAssumptionInAThread(String strategy) throws Exception {
        Use use = uses.get("D " + strategy);
        Runnable first = use.first;
        beginsLate(() -> checkBoth(strategy, use, () -> new Thread(() -> assumeFalseThen(first)).start()));
    }

    private static void assumeFalseThen(Runnable cleanUp) {
        try {
            JmcAssume.assume(false);
        } finally {
            cleanUp.run();
        }
    }

    /** Under the other strategies the thread that waits is left over, and such a thread cannot start another one. */
    @Test
    void inAThreadThatCleanUpCodeStarts() throws Exception {
        Use use = uses.get("C trust");
        Runnable first = use.first;
        beginsLate(() -> checkBoth("trust", use, () -> waitForEver(() -> new Thread(first).start())));
    }

    @Test
    void anInitializerInAnotherOne() throws Exception {
        beginsLate(() -> checkBoth("random", new Use(null, () -> expect(Outer.box.value + Inner.box.value - 1)),
                () -> waitForEver(() -> Outer.box.value++)));
    }

    @Test
    void aPoolInAStaticField() throws Exception {
        JmcModelCheckerReport first = check("random", () -> waitForEver(() -> WithAPool.pool.isShutdown()));
        assertNull(first.getErrorMessage());
        JmcModelCheckerReport next = check("random", () -> {
            try {
                expect(WithAPool.pool.submit(() -> 1).get());
            } catch (InterruptedException | ExecutionException e) {
                throw new IllegalStateException(e);
            }
            WithAPool.pool.shutdown();
        });
        assertNull(next.getErrorMessage());
    }

    /** Counts the runs of the initializers; no part of a program. */
    @JmcIgnoreInstrumentation
    static final class Runs {
        static final Map<String, Integer> OF = new ConcurrentHashMap<>();

        static void add(String type) {
            OF.merge(type, 1, Integer::sum);
        }

        static int of(String type) {
            return OF.getOrDefault(type, 0);
        }
    }

    static class ByField {
        static Box box = make(0);

        static {
            Runs.add("field");
        }
    }

    static class ByMethod {
        private static Box box = make(0);

        static {
            Runs.add("method");
        }

        static Box box() {
            return box;
        }
    }

    static class ByConstructor {
        private static Box box = make(0);

        static {
            Runs.add("constructor");
        }

        final Box mine;

        ByConstructor() {
            mine = box;
        }
    }

    static class UnderTrust {
        static Box box = make(0);

        static {
            Runs.add("trust");
        }
    }

    static class OfTheLateOne {
        static Box box = make(0);

        static {
            Runs.add("of the late one");
        }
    }

    static class UsesALateOne {
        static Box box = new Box(OfTheLateOne.box.value);
    }

    private static Box boxOf(String use) {
        return switch (use) {
            case "field" -> ByField.box;
            case "method" -> ByMethod.box();
            case "constructor" -> new ByConstructor().mine;
            case "trust" -> UnderTrust.box;
            default -> OfTheLateOne.box;
        };
    }

    /** Clean-up code changes what the initializer has made; only the program's own use runs the initializer again. */
    @ParameterizedTest
    @CsvSource({"random, field", "random, method", "random, constructor", "trust, trust"})
    void theFirstUseInAnExecutionRunsTheInitializer(String strategy, String use) throws Exception {
        assumeFalse(isManaged());
        check(strategy, () -> waitForEver(() -> boxOf(use).value = 7));
        assertEquals(1, Runs.of(use), "runs after the clean-up");
        JmcModelCheckerReport next = check(strategy, () -> {
            Box seen = boxOf(use);
            expect(seen.value);
            seen.value = 5;
            Box race = new Box(0);
            Thread t = new Thread(() -> race.value++);
            t.start();
            race.value++;
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
        assertNull(next.getErrorMessage());
        assertTrue(next.getTotalIterations() > 1);
        assertEquals(1 + next.getTotalIterations(), Runs.of(use), "once in every execution that uses the class");
    }

    static class Plain {
        static int value;
    }

    static class Writer {
        static int n = 0;

        static {
            Plain.value = 7;
        }
    }

    /** In Java the program reads 0, since nobody uses the other class; JMC cannot set the field back. */
    @Test
    void aFieldThatALateInitializerHasWrittenIsRefused() throws Exception {
        assumeFalse(isManaged());
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("random", () -> {
            if (Plain.value != 0) {
                throw new AssertionError("found " + Plain.value);
            }
            waitForEver(() -> Writer.n++);
        }));
        assertTrue(e.getMessage().contains("not supported: the static initializer of class"), e.getMessage());
        assertTrue(e.getMessage().contains("has written a static field of class"), e.getMessage());
    }

    /** The class with the initializer that uses the other one registers after it. */
    @Test
    void anInitializerCanBeTheFirstUse() throws Exception {
        assumeFalse(isManaged());
        String use = "of the late one";
        check("random", () -> waitForEver(() -> boxOf(use).value = 7));
        for (int i = 0; i < 2; i++) {
            assertNull(check("random", () -> {
                expect(UsesALateOne.box.value);
                expect(OfTheLateOne.box.value);
                OfTheLateOne.box.value = 5;
            }).getErrorMessage());
        }
    }

    /** What the initializers below do; changed between checks. */
    @JmcIgnoreInstrumentation
    static final class Switch {
        static volatile boolean chain;
        static volatile boolean failsLater;
        static volatile boolean failsAtItsFirstUse;
        static volatile boolean usesFailing;
        static volatile int failures;

        static boolean failsNow() {
            return failures-- > 0;
        }
    }

    static class Base { static Box box = make(0); }

    static class Sub extends Base {
        static Box read() {
            return box;
        }
    }

    static class BaseOfARegistered { static Box box = make(0); }

    static class Registered extends BaseOfARegistered {
        static int own = 0;

        static {
            own = 1;
        }

        static Box read() {
            return box;
        }
    }

    /** The field is accessed under the name of a class that does not declare it. */
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anInheritedFieldIsAUse(boolean registered) throws Exception {
        assumeFalse(isManaged());
        check("random", () -> waitForEver(() -> (registered ? BaseOfARegistered.box : Base.box).value = 7));
        for (int i = 0; i < 2; i++) {
            assertNull(check("random", () -> {
                Box seen = registered ? Registered.read() : Sub.read();
                expect(seen.value);
                seen.value = 5;
            }).getErrorMessage());
        }
    }

    static class Parent {
        static Box box = make(0);

        int seen() {
            return box.value;
        }
    }

    static class Child extends Parent {
        static Parent one;

        static {
            one = new Parent();
        }
    }

    /** The program names only the subclass; its field is read, and then a method that it inherits is called. */
    @Test
    void aUseOfASubclassIsAUse() throws Exception {
        assumeFalse(isManaged());
        check("random", () -> waitForEver(() -> Parent.box.value = 7));
        for (int i = 0; i < 2; i++) {
            assertNull(check("random", () -> {
                expect(Child.one.seen());
                expect(new Child().seen());
            }).getErrorMessage());
        }
    }

    static class Log { static int n = 0; }

    static class WritesTheLog {
        static int b = 0;

        static {
            b = Log.n + 1;
        }
    }

    static class NeedsItsParent extends WritesTheLog {
        private static int seen = b;

        static {
            b = 9;
        }

        static int seen() {
            return seen;
        }
    }

    /** The JVM runs the initializer of the subclass before the method that the program calls begins. */
    @Test
    void aSuperclassIsInitializedBeforeTheSubclass() throws Exception {
        assumeFalse(isManaged());
        check("random", () -> waitForEver(() -> WritesTheLog.b = 7));
        for (int i = 0; i < 2; i++) {
            assertNull(check("random", () -> {
                expect(NeedsItsParent.seen());
                if (WritesTheLog.b != 9) {
                    throw new AssertionError("the superclass ran last: " + WritesTheLog.b);
                }
            }).getErrorMessage());
        }
    }

    static class Hits {
        static int hits;
        static Box box = make(0);
    }

    static class WritesTheHits {
        static int n = 0;

        static {
            Hits.hits = 7;
        }
    }

    /** The initializer of the other class runs again as well, but does not assign the field. */
    @Test
    void aFieldOfAnotherWaitingClassIsRefused() throws Exception {
        assumeFalse(isManaged());
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("random", () -> {
            if (Hits.hits != 0) {
                throw new AssertionError("found " + Hits.hits);
            }
            waitForEver(() -> WritesTheHits.n++);
        }));
        assertTrue(e.getMessage().contains("has written a static field of class"), e.getMessage());
    }

    static class Third { static Box box = make(0); }

    static class Second { static Box box = new Box(Third.box.value); }

    static class First {
        static Box box = new Box(Switch.chain ? Second.box.value : 1);
    }

    /** Each initializer has to run after the one that it needs, also in the later executions. */
    @Test
    void aChainOfFirstUsesKeepsItsOrder() throws Exception {
        assumeFalse(isManaged());
        assertNull(check("random", () -> expect(First.box.value)).getErrorMessage());
        check("random", () -> waitForEver(() -> {
            Second.box.value = 7;
            Third.box.value = 7;
        }));
        Switch.chain = true;
        for (int i = 0; i < 2; i++) {
            assertNull(check("random", () -> {
                expect(First.box.value);
                expect(Second.box.value);
                expect(Third.box.value);
                Third.box.value = 5;
            }).getErrorMessage());
        }
    }

    static class FailsLater {
        static Box box = make(0);

        static {
            if (Switch.failsLater) {
                throw new IllegalStateException("later");
            }
        }
    }

    static class UsesTheFailing {
        static Box box = new Box(Switch.usesFailing ? FailsLater.box.value : 1);
    }

    /** The class is not used by the program at first, only by an initializer that is run again. */
    @Test
    void aFailureInAnotherInitializerMakesTheClassWrong() throws Exception {
        assumeFalse(isManaged());
        Switch.failsLater = false;
        Switch.usesFailing = false;
        assertNull(check("random", () -> expect(UsesTheFailing.box.value)).getErrorMessage());
        check("random", () -> waitForEver(() -> FailsLater.box.value = 7));
        Switch.failsLater = true;
        Switch.usesFailing = true;
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check("random", () -> expect(FailsLater.box.value)));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }

    static class FailsForAnother {
        static Box box = make(0);

        static {
            if (Switch.failsLater) {
                throw new IllegalStateException("for another");
            }
        }

        static void doesNothing() {}
    }

    static class CatchesTheFailure {
        static Box box = new Box(value());

        static int value() {
            try {
                return Switch.usesFailing ? FailsForAnother.box.value : 1;
            } catch (ExceptionInInitializerError e) {
                return 1;
            }
        }
    }

    /** No static field is read, so only the call shows that the class cannot be used. */
    @Test
    void aFailureThatAnotherInitializerCatchesIsNotHidden() throws Exception {
        assumeFalse(isManaged());
        Switch.failsLater = false;
        Switch.usesFailing = false;
        assertNull(check("random", () -> expect(CatchesTheFailure.box.value)).getErrorMessage());
        check("random", () -> waitForEver(() -> FailsForAnother.box.value = 7));
        Switch.failsLater = true;
        Switch.usesFailing = true;
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> check("random", () -> FailsForAnother.doesNothing()));
        assertTrue(e.getMessage().contains("FailsForAnother has failed when"), e.getMessage());
        // A program that does not use the class is checked as usual.
        assertNull(check("random", () -> expect(CatchesTheFailure.box.value)).getErrorMessage());
    }

    static class FailsAtItsFirstUse {
        static Box box = make(0);

        static {
            if (Switch.failsAtItsFirstUse) {
                throw new IllegalStateException("at its first use");
            }
        }
    }

    @Test
    void everyUseAfterAFailureFails() throws Exception {
        assumeFalse(isManaged());
        check("random", () -> waitForEver(() -> FailsAtItsFirstUse.box.value = 7));
        Switch.failsAtItsFirstUse = true;
        NoClassDefFoundError e = assertThrows(NoClassDefFoundError.class, () -> check("random", () -> {
            try {
                FailsAtItsFirstUse.box.value++;
            } catch (ExceptionInInitializerError first) {
                FailsAtItsFirstUse.box.value++;
            }
        }));
        assertTrue(e.getMessage().contains("FailsAtItsFirstUse"), e.getMessage());
    }

    static class FailsOnce {
        static Box box = make(0);

        static {
            if (Switch.failsNow()) {
                throw new IllegalStateException("only once");
            }
        }
    }

    /** Java initializes the class in each run anew. The other thread runs after the failure as well. */
    @Test
    void aFailureIsOneOfTheExecutionOnly() throws Exception {
        assumeFalse(isManaged());
        check("random", () -> waitForEver(() -> FailsOnce.box.value = 7));
        Switch.failures = 1;
        JmcModelCheckerReport next = check("random", () -> {
            int seen = 1;
            try {
                seen = FailsOnce.box.value;
            } catch (ExceptionInInitializerError e) {
                // only in the first execution
            }
            Box other = new Box(0);
            Thread t = new Thread(() -> other.value = 1);
            t.start();
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            expect(other.value);
            expect(seen);
        });
        assertNull(next.getErrorMessage());
        assertEquals(20, next.getTotalIterations());
        assertTrue(Switch.failures < 0, "the initializer has not run");
    }

    static class Counter { static int n = 0; }

    static class ReadsTheCounter {
        static Box box = new Box(Counter.n + 1);

        ReadsTheCounter(int unused) {}
    }

    /** Java initializes the class before it evaluates the arguments of the constructor. */
    @Test
    void theInitializerRunsBeforeTheArguments() throws Exception {
        assumeFalse(isManaged());
        check("random", () -> waitForEver(() -> ReadsTheCounter.box.value = 7));
        assertNull(check("random", () -> {
            new ReadsTheCounter(Counter.n++);
            expect(ReadsTheCounter.box.value);
        }).getErrorMessage());
    }

    /** Nobody could run that thread. The class is lost, so the check cannot go on. */
    @Test
    void anInitializerThatStartsAThreadIsRefused() throws Exception {
        isRefused(() -> WithAThread.n++);
    }

    @Test
    void anInitializerThatFailsIsRefused() throws Exception {
        isRefused(() -> Fails.n++);
    }

    static class FailsAfterAFailure {
        static int n = 0;

        static {
            n = 1 / n;
        }
    }

    static class FailsAfterAFailureUnderTrust {
        static int n = 0;

        static {
            n = 1 / n;
        }
    }

    /** The failure of the program is reported, and not that the class is lost. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void aFailureOfTheProgramComesFirst(String strategy) throws Exception {
        boolean trust = strategy.equals("trust");
        Runnable cleanUp = () -> {
            if (trust) {
                FailsAfterAFailureUnderTrust.n++;
            } else {
                FailsAfterAFailure.n++;
            }
        };
        beginsLate(() -> failsFirst(strategy, cleanUp));
    }

    private static void failsFirst(String strategy, Runnable cleanUp) {
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check(strategy, () -> {
            new Thread(() -> {
                throw new AssertionError("of the program");
            }).start();
            Object monitor = new Object();
            synchronized (monitor) {
                try {
                    monitor.wait();
                } catch (InterruptedException x) {
                    throw new IllegalStateException(x);
                } finally {
                    cleanUp.run();
                }
            }
        }));
        assertTrue(e.getMessage().contains("of the program"), e.getMessage());
    }

    private static void isRefused(Runnable use) throws Exception {
        if (isManaged()) {
            assertNull(check("random", () -> waitForEver(use)).getErrorMessage());
            return;
        }
        JmcCheckerException e = assertThrows(JmcCheckerException.class, () -> check("random", () -> waitForEver(use)));
        assertTrue(e.getMessage().contains("not supported"), e.getMessage());
    }
}
