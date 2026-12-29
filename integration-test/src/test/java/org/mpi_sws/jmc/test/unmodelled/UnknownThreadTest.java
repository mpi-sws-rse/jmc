package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.stream.IntStream;

/** A check ends as not supported if a thread that JMC does not control runs code of the program. */
public class UnknownThreadTest {

    /** Parts of the work of a refused check can still be in the pool, and must not run in the next check. */
    @AfterEach
    void emptyThePool() {
        assertTrue(DividingLibrary.emptyThePool());
    }

    /** Stands for a library that is not instrumented and runs a function on a thread of its own. */
    @JmcIgnoreInstrumentation
    static final class Library {
        static void sleepForEver() {
            awaitQuietly(new CountDownLatch(1));
        }

        /** Does not wait for the end of the function. */
        static void runUntilItHasStarted(Consumer<Runnable> function) {
            CountDownLatch started = new CountDownLatch(1);
            Thread thread = new Thread(() -> function.accept(started::countDown), "library");
            thread.setDaemon(true);
            thread.start();
            awaitQuietly(started);
        }

        private static void awaitQuietly(CountDownLatch latch) {
            try {
                latch.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }

        static void run(Runnable function) {
            Thread thread = new Thread(function, "library");
            // the refusal ends this thread; the check has its record
            thread.setUncaughtExceptionHandler((t, e) -> {});
            thread.start();
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Stands for a library that is not instrumented and divides work among the caller and the common pool. */
    @JmcIgnoreInstrumentation
    static final class DividingLibrary {
        /** Waits here: in instrumented code the wait would be refused as soon as the check runs. */
        static void runInATask(Callable<Void> work) {
            ForkJoinPool.commonPool().submit(work).join();
        }

        /** Large enough for the JDK to divide it. It does not return if the comparator throws on a pool thread. */
        static void sort(Comparator<Integer> order) {
            Integer[] numbers = new Integer[16384];
            for (int i = 0; i < numbers.length; i++) {
                numbers[i] = i * 7919 % numbers.length;
            }
            if (ForkJoinPool.getCommonPoolParallelism() > 1) {
                Arrays.parallelSort(numbers, order);
                return;
            }
            // On a machine with two processors the JDK sorts in the caller alone.
            int part = numbers.length / 4;
            List<ForkJoinTask<?>> parts = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                int from = i * part;
                parts.add(OWN_POOL.submit(() -> Arrays.sort(numbers, from, from + part, order)));
            }
            parts.forEach(ForkJoinTask::join);
            OWN_POOL.submit(() -> Arrays.sort(numbers, order)).join();
        }

        private static final ForkJoinPool OWN_POOL = new ForkJoinPool(4);

        /** The caller waits for ever if the function throws. */
        static void runAndWait(Runnable function) {
            CountDownLatch done = new CountDownLatch(1);
            ForkJoinPool.commonPool()
                    .execute(
                            () -> {
                                function.run();
                                done.countDown();
                            });
            awaitQuietly(done);
        }

        static boolean emptyThePool() {
            return ForkJoinPool.commonPool().awaitQuiescence(30, TimeUnit.SECONDS)
                    && OWN_POOL.awaitQuiescence(30, TimeUnit.SECONDS);
        }

        /** Keeps all threads of the common pool busy, so that the caller does the whole work. */
        static void runAloneInParallel(int parts, IntConsumer function) {
            int threads = ForkJoinPool.getCommonPoolParallelism();
            CountDownLatch busy = new CountDownLatch(threads);
            CountDownLatch end = new CountDownLatch(1);
            for (int i = 0; i < threads; i++) {
                ForkJoinPool.commonPool()
                        .execute(
                                () -> {
                                    busy.countDown();
                                    awaitQuietly(end);
                                });
            }
            awaitQuietly(busy);
            try {
                IntStream.range(0, parts).parallel().forEach(function);
            } finally {
                end.countDown();
            }
        }

        static void runInParallel(int parts, IntConsumer function) {
            IntStream.range(0, parts).parallel().forEach(function);
        }

        private static void awaitQuietly(CountDownLatch latch) {
            try {
                latch.await();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * Not in {@link Program}: if the agent manages static initialization, a static method of a class with an
     * initializer is a use that JMC sees.
     */
    static final class Settings {
        static int setting = 1;
    }

    /** The program. */
    static final class Program {
        int value;

        void writeInADividedWorkThatTheCallerDoes() {
            DividingLibrary.runAloneInParallel(2, i -> value = i);
        }

        void writeInADividedWork() {
            DividingLibrary.runInParallel(2, i -> value = i);
        }

        void noEventInADividedWork() {
            DividingLibrary.runInParallel(2, i -> Math.abs(i));
            value = 2;
        }

        void writeOnALibraryThread() {
            Library.run(() -> value = 1);
        }

        void yieldOnALibraryThread() {
            ExecutorService pool = Executors.newFixedThreadPool(1);
            Library.run(() -> pool.isTerminated());
            pool.shutdown();
        }

        /** An exception on a pool thread would leave the caller waiting for ever. */
        void readWriteLockInASortByALibrary() {
            ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
            DividingLibrary.sort(
                    (a, b) -> {
                        lock.writeLock().lock();
                        lock.readLock().lock();
                        value = a;
                        lock.writeLock().unlock();
                        lock.readLock().unlock();
                        return a.compareTo(b);
                    });
        }

        void randomNumberInASortByALibrary() {
            DividingLibrary.sort(
                    (a, b) -> {
                        value = ThreadLocalRandom.current().nextInt(10);
                        return a.compareTo(b);
                    });
        }

        void sortByALibrary() {
            DividingLibrary.sort(
                    (a, b) -> {
                        value = a;
                        return a.compareTo(b);
                    });
        }

        void lockInASortByALibrary() {
            Object monitor = new Object();
            AtomicInteger calls = new AtomicInteger();
            DividingLibrary.sort(
                    (a, b) -> {
                        synchronized (monitor) {
                            value = calls.incrementAndGet();
                            monitor.notifyAll();
                        }
                        return a.compareTo(b);
                    });
        }

        /** The first event of a part can be the lock. */
        void rareLockInASortByALibrary() {
            Object monitor = new Object();
            DividingLibrary.sort(
                    (a, b) -> {
                        if (a % 4096 == 0) {
                            synchronized (monitor) {
                                value = a;
                            }
                        }
                        return a.compareTo(b);
                    });
        }

        void rareWriteInASortByALibrary() {
            DividingLibrary.sort(
                    (a, b) -> {
                        if (a % 4096 == 0) {
                            value = a;
                        }
                        return a.compareTo(b);
                    });
        }

        /** The thread is made in the program, so it has its task already when it comes to the pool. */
        void giveAThreadToAPoolOnALibraryThread() {
            Thread thread = new Thread(() -> value++);
            ExecutorService pool = Executors.newFixedThreadPool(1);
            Library.run(() -> pool.execute(thread));
            pool.shutdown();
        }

        /** The library's thread keeps the monitor. */
        void keepAMonitorOnALibraryThread() {
            Object monitor = new Object();
            Library.runUntilItHasStarted(
                    started -> {
                        synchronized (monitor) {
                            value = 1;
                            started.run();
                            Library.sleepForEver();
                        }
                    });
        }

        void lockOnALibraryThread() {
            Library.run(
                    () -> {
                        synchronized (this) {
                            value = 1;
                        }
                    });
        }

        void writeForEverOnALibraryThread() {
            Library.run(
                    () -> {
                        while (true) {
                            value++;
                        }
                    });
        }

        void setAStaticFieldOnALibraryThread() {
            Library.run(() -> Settings.setting = 5);
        }

        void readTheStaticField() {
            value = Settings.setting;
        }

        void waitForALibraryThread() {
            DividingLibrary.runAndWait(() -> value = 1);
        }

        private final ReentrantLock lock = new ReentrantLock();
        private final Condition signalled = lock.newCondition();

        /** When it returns, a thread waits for the signal. */
        private void startAWaitingThread() {
            Condition ready = lock.newCondition();
            Thread waiter =
                    new Thread(
                            () -> {
                                lock.lock();
                                ready.signal();
                                signalled.awaitUninterruptibly();
                                lock.unlock();
                            });
            lock.lock();
            waiter.start();
            ready.awaitUninterruptibly();
            lock.unlock();
        }

        private void signal(boolean all) {
            lock.lock();
            if (all) {
                signalled.signalAll();
            } else {
                signalled.signal();
            }
            lock.unlock();
        }

        void signalOnALibraryThread(boolean all) {
            startAWaitingThread();
            DividingLibrary.runAndWait(() -> signal(all));
        }

        void signalInASortByALibrary() {
            startAWaitingThread();
            DividingLibrary.sort(
                    (a, b) -> {
                        signal(true);
                        return a.compareTo(b);
                    });
        }

        void noEventOnALibraryThread() {
            Library.run(() -> Math.abs(1));
            value = 2;
        }
    }

    private static void check(String strategy, Runnable program) throws JmcCheckerException {
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .numIterations(5)
                                .strategyType(strategy)
                                .seed(1L)
                                .reportPath("build/test-results/jmc-report")
                                .build())
                .check(new JmcFunctionalTestTarget("unknownThread", program::run));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void codeOnAnUnknownThreadIsRefused(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(strategy, () -> new Program().writeOnALibraryThread()));
        assertEquals(
                "not supported: code of the program on a thread that JMC does not control (java.lang.Thread \"library\")",
                e.getMessage());
    }

    /** Under random, isTerminated only yields: there is no event. */
    @Test
    @Timeout(60)
    void aYieldOnAnUnknownThreadIsRefused() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check("random", () -> new Program().yieldOnALibraryThread()));
        assertEquals(
                "not supported: code of the program on a thread that JMC does not control (java.lang.Thread \"library\")",
                e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void aThreadThatDoesNothingJmcSeesIsNot(String strategy) throws JmcCheckerException {
        check(strategy, () -> new Program().noEventOnALibraryThread());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void dividedWorkThatTheCallerDoesAloneIsRefused(String strategy) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(strategy, () -> new Program().writeInADividedWorkThatTheCallerDoes()));
        assertEquals(
                "not supported: code of the program in a parallel stream or another ForkJoinTask",
                e.getMessage());
    }

    /** Whoever comes first, the caller or a thread of the pool. */
    @RepeatedTest(40)
    @Timeout(60)
    void dividedWorkIsRefused() {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check("trust", () -> new Program().writeInADividedWork()));
        assertTrue(e.getMessage().startsWith("not supported: code of the program "), e.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void dividedWorkWithoutAnEventIsNot(String strategy) throws JmcCheckerException {
        check(strategy, () -> new Program().noEventInADividedWork());
    }

    /** The test itself can run in a task of the pool, as in the parallel mode of JUnit. */
    @Test
    @Timeout(60)
    void aCheckInATaskOfThePoolIsNotRefused() {
        DividingLibrary.runInATask(
                () -> {
                    check("trust", () -> new Program().value = 1);
                    return null;
                });
    }

    private static void assertRefusedInTheEnd(String strategy, Runnable program) {
        JmcCheckerException e =
                assertThrows(JmcCheckerException.class, () -> check(strategy, program));
        assertTrue(e.getMessage().startsWith("not supported: code of the program "), e.getMessage());
    }

    /** An exception on a thread of the pool would leave main waiting for ever. */
    @RepeatedTest(20)
    @Timeout(60)
    void aSortThatALibraryDividesEnds() {
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            assertRefusedInTheEnd(strategy, () -> new Program().sortByALibrary());
            assertRefusedInTheEnd(strategy, () -> new Program().lockInASortByALibrary());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void aWaitForALibraryThreadEnds(String strategy) {
        assertRefusedInTheEnd(strategy, () -> new Program().waitForALibraryThread());
    }

    /** The signal wakes no task of the check; an exception would leave main waiting for ever. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void aSignalThereEnds(String strategy) throws JmcCheckerException {
        for (int i = 0; i < 5; i++) {
            assertRefusedInTheEnd(strategy, () -> new Program().signalOnALibraryThread(false));
            assertRefusedInTheEnd(strategy, () -> new Program().signalOnALibraryThread(true));
            assertRefusedInTheEnd(strategy, () -> new Program().signalInASortByALibrary());
            check(strategy, () -> new Program().value = 1);
        }
    }

    /** The parts of the sort that still run when main has got the refusal are no part of the next check. */
    @RepeatedTest(20)
    @Timeout(60)
    void theNextCheckIsNotRefused() throws JmcCheckerException {
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            assertRefusedInTheEnd(strategy, () -> new Program().sortByALibrary());
            check(strategy, () -> new Program().value = 1);
        }
    }

    /** Few parts have an event, so main can get the refusal while the others have not begun. */
    @RepeatedTest(20)
    @Timeout(60)
    void aSortWithFewEventsEnds() throws JmcCheckerException {
        for (String strategy : new String[] {"random", "pct", "trust"}) {
            assertRefusedInTheEnd(strategy, () -> new Program().rareLockInASortByALibrary());
            check(strategy, () -> new Program().value = 1);
            assertRefusedInTheEnd(strategy, () -> new Program().rareWriteInASortByALibrary());
            check(strategy, () -> new Program().value = 1);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void aThreadGivenToAPoolThereIsRefused(String strategy) {
        assertRefusedInTheEnd(strategy, () -> new Program().giveAThreadToAPoolOnALibraryThread());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void aMonitorThatIsKeptThereDoesNotStopTheNextCheck(String strategy) {
        assertRefusedInTheEnd(strategy, () -> new Program().keepAMonitorOnALibraryThread());
        assertRefusedInTheEnd(strategy, () -> new Program().lockOnALibraryThread());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void replacementsWithATaskNameEndThere(String strategy) throws JmcCheckerException {
        for (int i = 0; i < 5; i++) {
            assertRefusedInTheEnd(strategy, () -> new Program().readWriteLockInASortByALibrary());
            assertRefusedInTheEnd(strategy, () -> new Program().randomNumberInASortByALibrary());
            check(strategy, () -> new Program().value = 1);
        }
    }

    /** After 10 s the thread gets the exception after all. */
    @Test
    @Timeout(60)
    void codeThatDoesNotEndThereIsStopped() {
        assertRefusedInTheEnd("random", () -> new Program().writeForEverOnALibraryThread());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    @Timeout(60)
    void aStaticFieldWrittenThereIsNoSetUp(String strategy) throws JmcCheckerException {
        assertRefusedInTheEnd(strategy, () -> new Program().setAStaticFieldOnALibraryThread());
        check(strategy, () -> new Program().readTheStaticField());
    }
}
