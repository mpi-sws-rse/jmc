package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.uninstrumented.CountingLock;
import org.mpi_sws.jmc.uninstrumented.CountingPool;
import org.mpi_sws.jmc.uninstrumented.CountingReadLock;
import org.mpi_sws.jmc.uninstrumented.Worker;

import java.io.Serializable;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * A class of a library that extends a thread pool or a lock of the JDK and overrides its methods. The
 * agent does not instrument it, so its tasks run on threads that JMC does not control, and a task that
 * fails would be lost. Each use ends the check, whatever type the program names.
 */
public class LibrarySubclassTest {

    private static final String LIBRARY = "org.mpi_sws.jmc.uninstrumented.";
    private static final String JDK = "java.util.concurrent.";

    /** A class of the program that extends the library's class runs on the same threads. */
    private static class OwnCountingPool extends CountingPool {
        @Override
        public void execute(Runnable task) {
            super.execute(task);
        }
    }

    /** The superclass of this one is JMC's after instrumentation. */
    private static class OwnScheduledPool extends ScheduledThreadPoolExecutor {
        private int submitted;

        OwnScheduledPool() {
            super(1);
        }

        @Override
        public void execute(Runnable task) {
            submitted++;
            super.execute(task);
        }
    }

    /** Made outside a check, so that the calls are what is refused. The agent leaves enums as they are. */
    private enum Made {
        ONE;

        final CountingPool pool = new CountingPool();
        final CountingLock lock = new CountingLock();
        final CountingReadLock readLock = new CountingReadLock();
    }

    @BeforeAll
    static void makeOutsideACheck() {
        Made.valueOf("ONE");
    }

    private static JmcModelCheckerReport check(String strategy, Runnable program)
            throws JmcCheckerException {
        return new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(20)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/library-subclass")
                                .build())
                .check(new JmcFunctionalTestTarget("subclass", program::run));
    }

    private static void refused(String strategy, String call, Runnable program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program), call);
        assertEquals("not supported: " + call, e.getMessage());
    }

    private static void fail() {
        throw new AssertionError("the task has failed");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void throughItsOwnType(String strategy) {
        refused(
                strategy,
                LIBRARY + "CountingPool.execute(Runnable)",
                () -> Made.ONE.pool.execute(LibrarySubclassTest::fail));
        refused(
                strategy,
                LIBRARY + "CountingPool.executeTwice(Runnable)",
                () -> Made.ONE.pool.executeTwice(LibrarySubclassTest::fail));
        refused(
                strategy,
                LIBRARY + "CountingPool.execute(Runnable)",
                () -> {
                    Consumer<Runnable> execute = Made.ONE.pool::execute;
                    List.<Runnable>of(LibrarySubclassTest::fail).forEach(execute);
                });
        refused(strategy, LIBRARY + "CountingLock.lock()", () -> Made.ONE.lock.lock());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void throughATypeOfTheJdk(String strategy) {
        refused(
                strategy,
                JDK + "ThreadPoolExecutor.execute(Runnable)",
                () -> ((ThreadPoolExecutor) Made.ONE.pool).execute(LibrarySubclassTest::fail));
        refused(
                strategy,
                JDK + "ExecutorService.execute(Runnable)",
                () -> ((ExecutorService) Made.ONE.pool).execute(LibrarySubclassTest::fail));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void creation(String strategy) {
        refused(strategy, "new " + LIBRARY + "CountingPool()", () -> new CountingPool());
        refused(
                strategy,
                "new " + LIBRARY + "CountingLock()",
                () -> {
                    Supplier<ReentrantLock> make = CountingLock::new;
                    make.get();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void extendedByTheProgram(String strategy) {
        refused(
                strategy,
                "new " + LIBRARY + "CountingPool()",
                () -> new OwnCountingPool().execute(LibrarySubclassTest::fail));
    }

    /** Such a reference keeps the method that it names, so it is refused when it is created. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void serializableReference(String strategy) {
        refused(
                strategy,
                LIBRARY + "CountingPool.execute(Runnable)",
                () -> {
                    Consumer<Runnable> execute =
                            (Consumer<Runnable> & Serializable) Made.ONE.pool::execute;
                    execute.accept(LibrarySubclassTest::fail);
                });
        refused(
                strategy,
                "new " + LIBRARY + "CountingPool()",
                () -> {
                    Supplier<CountingPool> make =
                            (Supplier<CountingPool> & Serializable) CountingPool::new;
                    make.get();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void readLock(String strategy) {
        refused(strategy, JDK + "locks.Lock.lock()", () -> ((Lock) Made.ONE.readLock).lock());
        refused(
                strategy,
                LIBRARY + "CountingReadLock.lock()",
                () -> Made.ONE.readLock.lock());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void thread(String strategy) {
        refused(
                strategy,
                "new " + LIBRARY + "Worker(Runnable)",
                () -> new Worker(LibrarySubclassTest::fail).start());
    }

    /** A class of the program that extends a class which JMC does not replace. */
    private static class OwnQueue extends LinkedBlockingQueue<Integer> {
        int seen;

        @Override
        public void put(Integer x) {
            seen = x;
        }
    }

    /** What the class declares itself is the program's; what it inherits is the JDK's. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void inheritedThroughTheProgramsType(String strategy) throws Exception {
        OwnQueue queue = new OwnQueue();
        check(
                strategy,
                () -> {
                    queue.seen = 0;
                    queue.put(1);
                    assertEquals(1, queue.seen);
                });
        refused(strategy, getClass().getName() + "$OwnQueue.poll()", () -> queue.poll());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void classOfTheObject(String strategy) throws Exception {
        check(strategy, () -> assertEquals(CountingPool.class, Made.ONE.pool.getClass()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void poolOfTheProgram(String strategy) throws Exception {
        int[] ended = new int[1];
        JmcModelCheckerReport report =
                check(
                        strategy,
                        () -> {
                            OwnScheduledPool pool = new OwnScheduledPool();
                            int[] n = new int[1];
                            try {
                                pool.submit(() -> n[0] = 1).get();
                            } catch (Exception e) {
                                throw new IllegalStateException(e);
                            }
                            ThreadPoolExecutor same = pool;
                            same.execute(() -> {});
                            same.shutdown();
                            ended[0] += n[0];
                        });
        assertEquals(report.getTotalIterations(), ended[0]);
    }
}
