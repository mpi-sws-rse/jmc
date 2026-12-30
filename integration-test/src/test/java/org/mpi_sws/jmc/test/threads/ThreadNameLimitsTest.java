package org.mpi_sws.jmc.test.threads;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Which uses of the names of threads the report of a check names as a limit, and which not. */
public class ThreadNameLimitsTest {

    private static final String NONE = "";
    private static final String NUMBER = "Thread.getName()";
    private static final String SET = "Thread.setName()";

    private interface Program {
        void run() throws Exception;
    }

    /** Checks the first word of each limit. */
    private static void limits(String expected, String strategy, Program program)
            throws JmcCheckerException {
        assertEquals(
                expected,
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .numIterations(20)
                                        .strategyType(strategy)
                                        .seed(1L)
                                        .reportPath("build/test-results/thread-names")
                                        .build())
                        .check(new JmcFunctionalTestTarget("names", () -> unchecked(program)))
                        .getLimits()
                        .stream()
                        .map(limit -> limit.substring(0, limit.indexOf(' ')))
                        .collect(Collectors.joining(" ")));
    }

    private static void unchecked(Program program) {
        try {
            program.run();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void run(Thread... threads) throws InterruptedException {
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
    }

    private static String ownName() {
        return Thread.currentThread().getName();
    }

    /** A thread that reads the name of its own object, also if a pool runs it. */
    private static class Reading extends Thread {
        Reading() {
            super("old");
        }

        @Override
        public void run() {
            getName();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void silent(String strategy) throws JmcCheckerException {
        // names given at the creation
        limits(NONE, strategy, () -> run(new Reading(), new Reading()));
        // the creator names the thread and starts it, and these two read the name
        limits(
                NONE,
                strategy,
                () -> {
                    Thread named = new Reading();
                    named.setName("new");
                    named.getName();
                    run(named);
                    named.getName();
                });
        // main, which no task renames
        limits(
                NONE,
                strategy,
                () -> {
                    ownName();
                    run(new Thread(Thread.currentThread()::getName));
                });
        // only one task uses the name
        limits(
                NONE,
                strategy,
                () -> {
                    Thread.currentThread().setName("new");
                    ownName();
                    run(
                            new Thread(
                                    () -> {
                                        Thread.currentThread().setName("own");
                                        ownName();
                                    }));
                });
        // threads and pools whose names nobody reads
        limits(
                NONE,
                strategy,
                () -> {
                    run(new Thread(() -> {}));
                    ExecutorService pool = Executors.newFixedThreadPool(2);
                    pool.submit(() -> {}).get();
                    pool.shutdown();
                });
    }

    private static void readIn(ExecutorService pool) throws Exception {
        pool.submit(ThreadNameLimitsTest::ownName).get();
        pool.shutdown();
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void generatedNames(String strategy) throws JmcCheckerException {
        limits(NUMBER, strategy, () -> new Thread().getName());
        limits(NUMBER, strategy, () -> run(new Thread(ThreadNameLimitsTest::ownName)));
        limits(NUMBER, strategy, () -> run(new Thread(() -> new Thread().getName())));
        for (Supplier<ExecutorService> pool :
                List.<Supplier<ExecutorService>>of(
                        Executors::newSingleThreadExecutor,
                        () -> Executors.newFixedThreadPool(2),
                        () -> Executors.newFixedThreadPool(1, r -> new Thread(r, "made")),
                        () -> Executors.newScheduledThreadPool(1))) {
            limits(NUMBER, strategy, () -> readIn(pool.get()));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void mainIsNotTheOnlyOneToCreateThreads(String strategy) throws JmcCheckerException {
        // another task creates threads too, so that the JDK's number of main's thread can change
        limits(
                NUMBER,
                strategy,
                () -> {
                    Thread other = new Thread(() -> new Thread(), "other");
                    other.start();
                    new Thread().getName();
                    other.join();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void mainIsNotTheOnlyOneToCreatePools(String strategy) throws JmcCheckerException {
        // another task creates a pool too
        limits(
                NUMBER,
                strategy,
                () -> {
                    Thread other =
                            new Thread(() -> Executors.newFixedThreadPool(1).shutdown(), "other");
                    other.start();
                    readIn(Executors.newFixedThreadPool(1));
                    other.join();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void threadOfAPoolThatEnds(String strategy) throws JmcCheckerException {
        // the first thread of the JDK's pool ends by the exception, and pool-1-thread-2 runs the task
        limits(
                NUMBER,
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    pool.execute(
                            () -> {
                                throw new IllegalStateException();
                            });
                    readIn(pool);
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void secondTaskSubmitsLater(String strategy) throws JmcCheckerException {
        // another task submits after the name has been read
        limits(
                NUMBER,
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(2);
                    pool.submit(ThreadNameLimitsTest::ownName).get();
                    pool.submit(() -> {}).get();
                    pool.submit(() -> {}).get(); // on the thread whose name has been read
                    run(new Thread(() -> pool.submit(() -> {}), "other"));
                    pool.shutdown();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void setNames(String strategy) throws JmcCheckerException {
        // a thread that is not started, in both orders
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Thread("old");
                    run(new Thread(() -> t.setName("new"), "a"));
                    run(new Thread(t::getName, "b"));
                });
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Thread("old");
                    run(new Thread(t::getName, "b"));
                    t.setName("new");
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void setRacesWithTheStart(String strategy) throws JmcCheckerException {
        // another task than the creator names the thread while the creator starts it
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Reading();
                    run(new Thread(() -> t.setName("new"), "a"), t);
                });
        // another task starts the thread while the creator names it
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Reading();
                    Thread a = new Thread(t::start, "a");
                    a.start();
                    t.setName("new");
                    a.join();
                    t.join();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void textOfAThread(String strategy) throws JmcCheckerException {
        limits(
                NONE,
                strategy,
                () -> {
                    ThreadGroup group = Thread.currentThread().getThreadGroup();
                    assertEquals("Thread[a,5," + group.getName() + "]", new Thread("a").toString());
                });
        limits(NUMBER, strategy, () -> new Thread().toString());
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Thread(() -> Thread.currentThread().setName("new"), "old");
                    t.start();
                    t.toString();
                    t.join();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void thirdTaskReads(String strategy) throws JmcCheckerException {
        // a reads the name after the start here, but it can read it before the name is set
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Thread(() -> {}, "old");
                    Thread a = new Thread(t::getName, "a");
                    t.setName("new");
                    t.start();
                    a.start();
                    a.join();
                    t.join();
                });
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Thread(() -> {}, "old");
                    Thread a = new Thread(t::getName, "a");
                    a.start();
                    t.setName("new");
                    run(t);
                    a.join();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void setAfterTheStart(String strategy) throws JmcCheckerException {
        // the creator names the thread after the start, and the thread names itself
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Reading();
                    t.start();
                    t.setName("new");
                    t.join();
                });
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Thread(() -> Thread.currentThread().setName("new"), "old");
                    run(t);
                    t.getName();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void threadObjectInAPool(String strategy) throws JmcCheckerException {
        // a pool runs the thread object
        limits(
                SET,
                strategy,
                () -> {
                    Thread t = new Reading();
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    var end = pool.submit(t);
                    t.setName("new");
                    end.get();
                    pool.shutdown();
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    public void setNameOfMain(String strategy) throws JmcCheckerException {
        // main
        limits(
                SET,
                strategy,
                () -> {
                    Thread main = Thread.currentThread();
                    main.setName("new");
                    run(new Thread(main::getName, "a"));
                });
        // two tasks of a pool on one thread
        limits(
                SET,
                strategy,
                () -> {
                    ExecutorService pool = Executors.newFixedThreadPool(1);
                    Callable<String> renaming =
                            () -> {
                                Thread.currentThread().setName("new");
                                return ownName();
                            };
                    pool.submit(renaming).get();
                    readIn(pool);
                });
    }
}
