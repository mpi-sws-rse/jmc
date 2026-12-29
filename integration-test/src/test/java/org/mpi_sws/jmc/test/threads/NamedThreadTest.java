package org.mpi_sws.jmc.test.threads;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** The names of threads: given at creation or later, and those of main, unnamed and pool threads. */
public class NamedThreadTest {

    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    private static class Named extends Thread {
        private final AtomicInteger count;

        Named(String name, AtomicInteger count) {
            super(name);
            this.count = count;
        }

        @Override
        public void run() {
            if (Thread.currentThread().getName().equals("own")) {
                count.incrementAndGet();
            }
        }
    }

    /** A wrong name shows in main, as a count that is too small. */
    private static void names() throws InterruptedException {
        AtomicInteger count = new AtomicInteger();
        Thread worker =
                new Thread(
                        () -> {
                            if (Thread.currentThread().getName().equals("worker")) {
                                count.incrementAndGet();
                            }
                        },
                        "worker");
        Thread own = new Named("own", count);
        Check.that(worker.getName().equals("worker") && own.getName().equals("own"));
        worker.start();
        own.start();
        worker.join();
        own.join();
        Check.that(count.get() == 2);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random")
    public void namesRandom() throws InterruptedException {
        names();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "pct")
    public void namesPct() throws InterruptedException {
        names();
    }

    /** Two increments of one counter: two orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void namesTrust() throws InterruptedException {
        names();
    }

    /** The second thread can come first. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void orderTrust() throws InterruptedException {
        AtomicInteger count = new AtomicInteger();
        AtomicInteger secondBefore = new AtomicInteger(-1);
        Runnable body =
                () -> {
                    int before = count.getAndIncrement();
                    if (Thread.currentThread().getName().equals("second")) {
                        secondBefore.set(before);
                    }
                };
        Thread first = new Thread(body, "first");
        Thread second = new Thread(body, "second");
        first.start();
        second.start();
        first.join();
        second.join();
        Check.that(secondBefore.get() != 0);
    }

    /** Whatever the name of the thread that runs the check. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void nameOfMain() {
        Check.that(Thread.currentThread().getName().equals("main"));
    }

    /** The name is the same in every execution: main is task 1, the thread is task 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void nameWithoutAName() throws InterruptedException {
        AtomicInteger count = new AtomicInteger();
        Thread worker =
                new Thread(
                        () -> {
                            if (Thread.currentThread().getName().equals("Thread-2")) {
                                count.incrementAndGet();
                            }
                        });
        worker.start();
        worker.join();
        Check.that(count.get() == 1 && worker.getName().equals("Thread-2"));
    }

    /** A thread that is not created, because its name is null, takes no part in the check. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void nullName() throws InterruptedException {
        boolean refused = false;
        try {
            new Thread(() -> {}, (String) null);
        } catch (NullPointerException e) {
            refused = true;
        }
        Check.that(refused);
        names();
    }

    /** An unnamed thread that notes its name. */
    private static Thread noting(String[] names, int i) {
        return new Thread(() -> names[i] = Thread.currentThread().getName());
    }

    private static void inParallel(Runnable first, Runnable second) throws InterruptedException {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        a.join();
        b.join();
    }

    private static void startAndJoin(Thread thread) {
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void createdConcurrently() throws InterruptedException {
        String[] names = new String[3];
        inParallel(
                () -> startAndJoin(noting(names, 0)),
                () -> {
                    startAndJoin(noting(names, 1));
                    startAndJoin(noting(names, 2));
                });
        Check.that(
                List.of(names).equals(List.of("Thread-2001", "Thread-3001", "Thread-3002")));
    }

    /** Whichever of the two tasks creates its thread first. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random")
    public void createdConcurrentlyRandom() throws InterruptedException {
        createdConcurrently();
    }

    /** No two events conflict: 1 execution. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void createdConcurrentlyTrust() throws InterruptedException {
        createdConcurrently();
    }

    private static List<String> namesIn(ExecutorService pool, int tasks) {
        List<Future<String>> futures = new ArrayList<>();
        for (int i = 0; i < tasks; i++) {
            futures.add(pool.submit(() -> Thread.currentThread().getName()));
        }
        List<String> names = new ArrayList<>();
        for (Future<String> future : futures) {
            try {
                names.add(future.get());
            } catch (InterruptedException | ExecutionException e) {
                throw new IllegalStateException(e);
            }
        }
        pool.shutdown();
        return names;
    }

    private static final String MAKES_A_THREAD = "named.thread.test.makes.a.thread";

    private static class MakesAThread {
        // Only for its own test: without managed static initialization JMC runs this again in every later
        // check of the JVM.
        static final Thread MADE =
                System.getProperty(MAKES_A_THREAD) == null ? null : new Thread(() -> {});
    }

    /** The thread that a static initializer makes is not counted for the task that uses the class first. */
    @Test
    public void createdInAStaticInitializer() throws JmcCheckerException {
        System.setProperty(MAKES_A_THREAD, "yes");
        try {
            new JmcModelChecker(
                            new JmcCheckerConfiguration.Builder()
                                    .strategyType("random")
                                    .numIterations(200)
                                    .seed(1L)
                                    .reportPath("build/test-results/jmc-report")
                                    .build())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "createdInAStaticInitializer", NamedThreadTest::usesTheClass));
        } finally {
            System.clearProperty(MAKES_A_THREAD);
        }
    }

    private static void usesTheClass() {
        String[] names = new String[2];
        Function<Integer, Runnable> body =
                i ->
                        () -> {
                            Check.that(MakesAThread.MADE != null);
                            names[i] = new Thread(() -> {}).getName();
                        };
        try {
            inParallel(body.apply(0), body.apply(1));
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        Check.that(names[0].equals("Thread-2001") && names[1].equals("Thread-3001"));
    }

    private static void pools() {
        Check.that(
                namesIn(Executors.newFixedThreadPool(2), 2)
                        .equals(List.of("pool-1-thread-1", "pool-1-thread-2")));
        Check.that(
                namesIn(Executors.newSingleThreadExecutor(), 3)
                        .equals(Collections.nCopies(3, "pool-2-thread-1")));
        Check.that(
                namesIn(Executors.newScheduledThreadPool(1), 2)
                        .equals(Collections.nCopies(2, "pool-3-thread-1")));
        List<String> names = namesIn(Executors.newFixedThreadPool(2), 4);
        Check.that(names.subList(0, 2).equals(List.of("pool-4-thread-1", "pool-4-thread-2")));
        Check.that(Set.of("pool-4-thread-1", "pool-4-thread-2").containsAll(names));
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random")
    public void poolsRandom() {
        pools();
    }

    /** As {@link #pools}, but no pool has more tasks than workers: trust supports that only for a fixed pool of one. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    public void poolsTrust() {
        Check.that(
                namesIn(Executors.newFixedThreadPool(2), 2)
                        .equals(List.of("pool-1-thread-1", "pool-1-thread-2")));
        Check.that(
                namesIn(Executors.newSingleThreadExecutor(), 3)
                        .equals(Collections.nCopies(3, "pool-2-thread-1")));
        Check.that(
                namesIn(Executors.newScheduledThreadPool(1), 1).equals(List.of("pool-3-thread-1")));
    }

    /** A pool that a task creates is numbered after the task, whichever comes first. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random")
    public void poolsCreatedConcurrently() throws InterruptedException {
        List<List<String>> names = new ArrayList<>(List.of(List.of(), List.of()));
        inParallel(
                () -> names.set(0, namesIn(Executors.newFixedThreadPool(1), 1)),
                () -> names.set(1, namesIn(Executors.newFixedThreadPool(1), 1)));
        Check.that(
                names.equals(List.of(List.of("pool-2001-thread-1"), List.of("pool-3001-thread-1"))));
    }

    /** Main has its new name for the rest of the execution, and is main again in the next one. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void setNameOfMain() throws InterruptedException {
        Thread main = Thread.currentThread();
        Check.that(main.getName().equals("main"));
        Thread.currentThread().setName("renamed");
        String[] seen = new String[1];
        startAndJoin(new Thread(() -> seen[0] = main.getName()));
        Check.that(Thread.currentThread().getName().equals("renamed") && seen[0].equals("renamed"));
    }

    /** The thread of a pool keeps the name for its next task. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void setNameInAPool() throws Exception {
        ExecutorService pool = Executors.newSingleThreadExecutor();
        Future<String> first =
                pool.submit(
                        () -> {
                            String before = Thread.currentThread().getName();
                            Thread.currentThread().setName("renamed");
                            return before + " " + Thread.currentThread().getName();
                        });
        Check.that(first.get().equals("pool-1-thread-1 renamed"));
        Check.that(namesIn(pool, 1).equals(List.of("renamed")));
    }

    private static class Renaming extends Thread {
        @Override
        public void run() {
            setName(getName() + "+");
            super.setName(super.getName() + "+");
        }
    }

    /** Calls in a subclass and references to the methods. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void setNameOfAStartedThread() {
        Thread worker = new Renaming();
        startAndJoin(worker);
        Function<Thread, String> name = Thread::getName;
        Check.that(name.apply(worker).equals("Thread-2++"));
        Consumer<String> rename = Thread.currentThread()::setName;
        rename.accept("renamed");
        Supplier<String> own = Thread.currentThread()::getName;
        Check.that(own.get().equals("renamed"));
    }
}
