package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.uninstrumented.CountingLock;
import org.mpi_sws.jmc.uninstrumented.CountingMap;
import org.mpi_sws.jmc.uninstrumented.CountingPool;
import org.mpi_sws.jmc.uninstrumented.CountingReadLock;
import org.mpi_sws.jmc.uninstrumented.CountingVector;
import org.mpi_sws.jmc.uninstrumented.CountingWriteLock;
import org.mpi_sws.jmc.uninstrumented.Worker;

import java.io.Serializable;
import java.util.List;
import java.util.Vector;
import java.util.concurrent.ConcurrentMap;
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

    /** Uses a field of the JDK's vector, which the library's class extends. */
    private static class OwnCountingVector extends CountingVector {
        int count() {
            return elementCount;
        }
    }

    /** Made outside a check, so that the calls are what is refused. The agent leaves enums as they are. */
    private enum Made {
        ONE;

        final CountingPool pool = new CountingPool();
        final CountingLock lock = new CountingLock();
        final CountingMap map = new CountingMap();
        final CountingVector vector = new CountingVector();
        final CountingReadLock readLock = new CountingReadLock();
        final CountingWriteLock writeLock = new CountingWriteLock();
        final Worker worker = new Worker(LibrarySubclassTest::fail);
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

    private static void join(Worker worker) {
        try {
            worker.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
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
        refused(
                strategy,
                JDK + "ConcurrentMap.put(Object, Object)",
                () -> {
                    ConcurrentMap<Integer, Integer> map = Made.ONE.map;
                    map.put(1, 1);
                });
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
        refused(
                strategy,
                "java.lang.Object.notify()",
                () -> {
                    Object monitor = new Object();
                    Runnable notify = (Runnable & Serializable) monitor::notify;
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
        refused(strategy, JDK + "locks.Lock.lock()", () -> ((Lock) Made.ONE.writeLock).lock());
    }

    /** The library's class runs the code of the JDK's vector, which has no events. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void vector(String strategy) {
        refused(
                strategy,
                "java.util.Vector.addElement(Object)",
                () -> ((Vector<Integer>) Made.ONE.vector).addElement(1));
        refused(
                strategy,
                LIBRARY + "CountingVector.addElement(Integer)",
                () -> Made.ONE.vector.addElement(1));
        refused(strategy, LIBRARY + "CountingVector.size()", () -> Made.ONE.vector.size());
        refused(strategy, "new " + LIBRARY + "CountingVector()", () -> new CountingVector());
    }

    /** Outside a check the field works, since the superclass is the JDK's vector and no replacement. */
    @Test
    public void fieldOfAVectorOutsideACheck() {
        OwnCountingVector vector = new OwnCountingVector();
        vector.addElement(1);
        assertEquals(1, vector.count());
    }

    /** A class of the program that the agent leaves as it is. */
    @JmcIgnoreInstrumentation
    private static class LeftOutThread extends Thread {
        @Override
        public void run() {
            fail();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    public void thread(String strategy) {
        refused(strategy, LIBRARY + "Worker.start()", () -> Made.ONE.worker.start());
        refused(strategy, LIBRARY + "Worker.join()", () -> join(Made.ONE.worker));
        refused(strategy, "java.lang.Thread.interrupt()", () -> Made.ONE.worker.interrupt());
        refused(
                strategy,
                "new " + getClass().getName() + "$LeftOutThread()",
                () -> new LeftOutThread().start());
        refused(
                strategy,
                "new " + LIBRARY + "Worker(Runnable)",
                () -> new Worker(LibrarySubclassTest::fail).start());
    }

    /** A class of the program that extends a class which JMC does not replace. */
    private interface Sink {
        boolean add(Object x);
    }

    private static class OwnQueue extends LinkedBlockingQueue<Object> implements Sink {
        Object seen;

        @Override
        public void put(Object x) {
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
                    queue.seen = null;
                    queue.put(1);
                    assertEquals(1, queue.seen);
                });
        String own = getClass().getName() + "$OwnQueue.";
        refused(strategy, own + "poll()", () -> queue.poll());
        refused(strategy, own + "removeIf(Predicate)", () -> queue.removeIf(x -> true));
        // declared by a superclass of LinkedBlockingQueue, and also by the interface of the program
        refused(strategy, own + "add(Object)", () -> queue.add(1));
        // a default method of Collection
        refused(strategy, own + "parallelStream()", () -> queue.parallelStream());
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
