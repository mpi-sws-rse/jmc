package org.mpi_sws.jmc.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * {@code Thread.currentThread()} gives the same object at each call of one thread in one execution, also in main and in
 * a thread of a pool or a process, which are no threads that the program has made.
 */
@Timeout(value = 120, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CurrentThreadTest {

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws Exception {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy).numIterations(20)
                .seed(1L).reportPath("build/test-results/current-thread").build())
                .check(new JmcFunctionalTestTarget("current-thread", program::run));
    }

    private static void passes(String strategy, Runnable program) throws Exception {
        JmcModelCheckerReport report = check(strategy, program);
        assertNull(report.getErrorMessage());
        assertTrue(report.getTotalIterations() > 0);
    }

    private static void require(boolean condition, String otherwise) {
        if (!condition) {
            throw new AssertionError(otherwise);
        }
    }

    /** A lock that its owner can take again. */
    static class OwnLock {
        private Thread owner;
        private int depth;

        synchronized void lock() throws InterruptedException {
            while (owner != null && owner != Thread.currentThread()) {
                wait();
            }
            owner = Thread.currentThread();
            depth++;
        }

        synchronized void unlock() {
            require(owner == Thread.currentThread(), "not the owner");
            if (--depth == 0) {
                owner = null;
                notifyAll();
            }
        }
    }

    /** Main and another thread; without the same object main waits for itself for ever. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void anOwnerTakesItsLockAgain(String strategy) throws Exception {
        passes(strategy, () -> {
            OwnLock lock = new OwnLock();
            int[] count = new int[1];
            Runnable work = () -> {
                try {
                    lock.lock();
                    lock.lock();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                count[0]++;
                lock.unlock();
                lock.unlock();
            };
            Thread other = new Thread(work);
            other.start();
            work.run();
            try {
                other.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            require(count[0] == 2, "count " + count[0]);
        });
    }

    /** As the key of a map, main finds what it has stored. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void mainIsAKey(String strategy) throws Exception {
        passes(strategy, () -> {
            Map<Thread, Integer> own = new HashMap<>();
            own.put(Thread.currentThread(), 1);
            own.merge(Thread.currentThread(), 1, Integer::sum);
            require(own.size() == 1 && own.get(Thread.currentThread()) == 2, "entries: " + own.size());
            require(Thread.currentThread().getId() == Thread.currentThread().getId(), "two ids");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "trust"})
    void aThreadOfAPoolStaysTheSameInItsTask(String strategy) throws Exception {
        passes(strategy, () -> {
            Thread main = Thread.currentThread();
            ExecutorService pool = Executors.newFixedThreadPool(1);
            try {
                Thread first = pool.submit(() -> {
                    Thread seen = Thread.currentThread();
                    require(seen == Thread.currentThread(), "two objects in one task");
                    return seen;
                }).get();
                Thread second = pool.submit(Thread::currentThread).get();
                require(first != main, "main is no thread of the pool");
                require(first == second, "the pool has one thread");
            } catch (InterruptedException | ExecutionException e) {
                throw new IllegalStateException(e);
            }
            pool.shutdown();
            require(main == Thread.currentThread(), "main has changed");
        });
    }

    /** A process runs on a thread of its own, which is no thread that the program has made. */
    @ParameterizedTest
    @ValueSource(strings = {"mp-state", "must", "mp-random"})
    void aProcessStaysTheSame(String strategy) throws Exception {
        passes(strategy, () -> {
            Thread main = Thread.currentThread();
            Runnable body = () -> {
                Thread own = Thread.currentThread();
                require(own == Thread.currentThread(), "two objects in one process");
                require(own.getId() == Thread.currentThread().getId(), "two ids of one process");
                require(own != main, "the process is not main");
            };
            MpProcess.runMain(() -> {
                MpProcess.Handle first = MpProcess.spawn(body);
                MpProcess.Handle second = MpProcess.spawn(body);
                first.await();
                second.await();
            });
            require(main == Thread.currentThread(), "main has changed");
        });
    }

    /** Not a part of the programs. */
    @JmcIgnoreInstrumentation
    static final class Seen {
        static final Set<Thread> MAINS = new HashSet<>();
    }

    /** What an execution leaves in the object, an interrupt for example, must not reach the next one. */
    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void eachExecutionHasItsOwnMain(String strategy) throws Exception {
        Seen.MAINS.clear();
        JmcModelCheckerReport report = check(strategy, () -> {
            Seen.MAINS.add(Thread.currentThread());
            Seen.MAINS.add(Thread.currentThread());
        });
        assertEquals(20, report.getTotalIterations());
        assertEquals(20, Seen.MAINS.size());
    }
}
