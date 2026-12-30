package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.StaticInitOrder;

import java.util.Map;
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

    static class C2 { static int n = 0; static Box box = make(n); }

    static class C3 { static int n = 0; static Box box = make(n); }

    static class C4 { static int n = 0; static Box box = make(n); }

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
            Map.entry("C random", new Use(() -> C1.box.value++, () -> expect(C1.box.value))),
            Map.entry("C pct", new Use(() -> C2.box.value++, () -> expect(C2.box.value))),
            Map.entry("C fair-pct", new Use(() -> C3.box.value++, () -> expect(C3.box.value))),
            Map.entry("C trust", new Use(() -> C4.box.value++, () -> expect(C4.box.value))));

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
        JmcModelCheckerReport first;
        try {
            first = check(strategy, program);
        } catch (JmcCheckerException e) {
            // Trust compares: the first execution did not have the events of the initializer, the next ones have them at
            // their start. It says so, and the class is not lost: the same program passes from now on.
            assertEquals("trust", strategy, e.getMessage());
            assertTrue(e.getMessage().contains("did not repeat an execution"), e.getMessage());
            first = check(strategy, program);
        }
        assertNull(first.getErrorMessage());
        assertTrue(first.getTotalIterations() > 0);
        JmcModelCheckerReport next = check(strategy, use.read);
        assertNull(next.getErrorMessage());
        assertTrue(next.getTotalIterations() > 0);
    }

    /** The other rows can take another way: once all tasks are being stopped, no event of them counts anyway. */
    private static void beginsLate(Row row) throws Exception {
        int before = StaticInitOrder.lateOnesForTest();
        row.run();
        assertTrue(isManaged() || StaticInitOrder.lateOnesForTest() > before, "no initializer has begun late");
    }

    private interface Row {
        void run() throws Exception;
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void afterAWaitForEver(String strategy) throws Exception {
        Use use = uses.get("A " + strategy);
        beginsLate(() -> checkBoth(strategy, use, () -> waitForEver(use.first)));
    }

    @Test
    void afterAWaitForEverUnderTrust() throws Exception {
        Use use = uses.get("A trust");
        checkBoth("trust", use, () -> waitForEver(use.first));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void afterAFailedAssumption(String strategy) throws Exception {
        Use use = uses.get("B " + strategy);
        checkBoth(strategy, use, () -> {
            try {
                JmcAssume.assume(false);
            } finally {
                use.first.run();
            }
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct"})
    void inAThreadThatCleanUpCodeStarts(String strategy) throws Exception {
        Use use = uses.get("C " + strategy);
        checkBoth(strategy, use, () -> waitForEver(() -> new Thread(use.first).start()));
    }

    @Test
    void inAThreadThatCleanUpCodeStartsUnderTrust() throws Exception {
        Use use = uses.get("C trust");
        beginsLate(() -> checkBoth("trust", use, () -> waitForEver(() -> new Thread(use.first).start())));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void afterAFailedAssumptionInAThread(String strategy) throws Exception {
        Use use = uses.get("D " + strategy);
        // Read here: a thread that is left over ends at an access to a field.
        Runnable first = use.first;
        checkBoth(strategy, use, () -> new Thread(() -> {
            try {
                JmcAssume.assume(false);
            } finally {
                first.run();
            }
        }).start());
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

    /** The failure of the program is reported, and not that the class is lost. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void aFailureOfTheProgramComesFirst(String strategy) {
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
                    FailsAfterAFailure.n++;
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
