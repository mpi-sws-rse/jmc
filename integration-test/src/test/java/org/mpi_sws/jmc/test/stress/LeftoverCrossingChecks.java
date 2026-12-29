package org.mpi_sws.jmc.test.stress;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

/**
 * Stress programs in which a program thread is parked in the runtime when its iteration or check
 * ends, and a later iteration or check exists that the thread could reach. Run through {@link
 * StressMain}, one JVM per launch; the two-check programs are launched as two methods of one JVM.
 * Each program leaves its reach indicator in {@link StressMarks}: the largest number of its threads
 * seen parked at main's end, or, for {@link #callsInAgainAfterTheMark()}, the number of calls into the
 * runtime its thread attempted after a later check set the mark.
 *
 * <p>The class has no static state and no {@code assert} statement, so it has no class initialiser
 * of its own. Every class and object a leftover thread uses after the mark is created by that thread
 * while its iteration is still running. No program retries a call in a loop. Some programs end with a
 * failed check on purpose; the class name does not end in {@code Test}, so the CI test stage does
 * not run it.
 */
public class LeftoverCrossingChecks {

    /** Number of loop steps of a worker. */
    private static final int STEPS = 500;

    /** Iteration in which {@link #assertionInIteration5()} fails. */
    private static final int FAILING_ITERATION = 5;

    /** A worker's shared state: its start flag and a field it writes. */
    static final class Cell {
        boolean started;
        int value;
    }

    private static void loop(Cell c) {
        for (int i = 0; i < STEPS; i++) {
            StressMarks.step();
            c.value = c.value + 1;
        }
    }

    private static Runnable worker(Cell c) {
        return () -> {
            StressMarks.register();
            c.started = true;
            loop(c);
            StressMarks.finished();
        };
    }

    private static void startWorkers(int k) {
        Cell[] cells = new Cell[k];
        for (int i = 0; i < k; i++) {
            cells[i] = new Cell();
            Thread t = new Thread(worker(cells[i]));
            StressMarks.registerThread(t);
            t.start();
        }
        for (Cell c : cells) {
            while (!c.started) {
                // an instrumented read: a scheduling point
            }
        }
    }

    /** Main returns with two workers parked; launched twice in one JVM (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void parkedAtReturn() {
        StressMarks.iterationStart();
        startWorkers(2);
        StressMarks.mainEnd("parkedAtEnd");
    }

    /** Twenty iterations with two workers parked at main's end; main fails in iteration 5 (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20, strategy = "random")
    public void assertionInIteration5() {
        long it = StressMarks.iterationStart();
        startWorkers(2);
        StressMarks.mainEnd("parkedAtEnd");
        if (it == FAILING_ITERATION) {
            throw new AssertionError("iteration " + it);
        }
    }

    private static ExecutorService poolWithParkedWorker() {
        StressMarks.iterationStart();
        ExecutorService ex = Executors.newFixedThreadPool(1);
        Cell c = new Cell();
        ex.submit(worker(c));
        while (!c.started) {
            // an instrumented read
        }
        StressMarks.mainEnd("parkedAtEnd");
        return ex;
    }

    /**
     * A pool worker is parked inside its task when main returns; the strategy's reset shuts the pool
     * down (random).
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void poolWorkerParkedAtTheReset() {
        poolWithParkedWorker();
    }

    /** As {@link #poolWorkerParkedAtTheReset()}, but main calls {@code shutdownNow} before it returns. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void poolShutdownNowWithParkedWorker() {
        poolWithParkedWorker().shutdownNow();
    }

    private static void trustPool() {
        ExecutorService ex = Executors.newFixedThreadPool(1);
        StressMarks.addPool(ex);
        Cell c = new Cell();
        ex.submit(() -> {
            StressMarks.register();
            c.value = c.value + 1;
            c.value = c.value + 1;
        });
        c.value = 5;
    }

    /**
     * A pool task unfinished when main returns, under trust with its debug checks; the pool is shut
     * down by the launcher after the last check.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "trust", debug = true)
    public void trustPoolDebugOn() {
        trustPool();
    }

    /**
     * As {@link #trustPoolDebugOn()}, without the debug checks.
     *
     * <p>Five executions: the task reads, writes, reads and writes the value, and main writes it once.
     * The write of main comes before, between or after these four accesses. In each of the five places
     * it changes which write one of the reads sees or the order of the writes: before the first read,
     * that read sees 5; before the first write, it is overwritten by 1; before the second read, that
     * read sees 5; before the second write, it is overwritten by 2; after it, it is the last write.
     */
    @JmcCheck
    @JmcExpectExecutions(5)
    @JmcCheckConfiguration(numIterations = 100, strategy = "trust")
    public void trustPoolDebugOff() {
        trustPool();
    }

    private static String name(Throwable x) {
        return x.getClass().getSimpleName();
    }

    private static void leftoverBody(Cell c) {
        StressMarks.register();
        // Everything used after the mark is made here, while the iteration still runs.
        Cell target = new Cell();
        ReentrantLock lock = new ReentrantLock();
        Runnable child = () -> {
            StressMarks.register();
        };
        try {
            // Inside the try: the thread can be parked in this write when main returns.
            c.started = true;
            loop(c);
        } catch (Throwable x) {
            StressMarks.count("caught." + name(x));
        } finally {
            if (StressMarks.awaitMark()) {
                StressMarks.attempt("read");
                try {
                    StressMarks.max("readValue", target.value);
                    StressMarks.attemptOutcome("read", "returned");
                } catch (Throwable x) {
                    StressMarks.attemptOutcome("read", name(x));
                }
                StressMarks.attempt("start");
                try {
                    Thread u = new Thread(child);
                    StressMarks.registerThread(u);
                    u.start();
                    StressMarks.attemptOutcome("start", "returned");
                } catch (Throwable x) {
                    StressMarks.attemptOutcome("start", name(x));
                }
                StressMarks.attempt("lock");
                try {
                    lock.lock();
                    StressMarks.attemptOutcome("lock", "returned");
                } catch (Throwable x) {
                    StressMarks.attemptOutcome("lock", name(x));
                }
                StressMarks.attempt("unlock");
                try {
                    lock.unlock();
                    StressMarks.attemptOutcome("unlock", "returned");
                } catch (Throwable x) {
                    StressMarks.attemptOutcome("unlock", name(x));
                }
            }
        }
    }

    /**
     * Check 1 of a two-check launch: main returns with a worker parked. The worker survives its wake
     * by {@code catch (Throwable)} and {@code finally}, waits (outside instrumented code) for the mark
     * that {@link #setsTheMarkThenYields()} would set, then attempts an instrumented read, a thread
     * creation and start, a lock acquire and a release (random). Check 2 is refused before its main runs,
     * because this thread does not end.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void callsInAgainAfterTheMark() {
        StressMarks.iterationStart();
        Cell c = new Cell();
        Thread t = new Thread(() -> leftoverBody(c));
        StressMarks.registerThread(t);
        t.start();
        while (!c.started) {
            // an instrumented read
        }
        StressMarks.mainEnd("parkedAtEnd");
    }

    /**
     * As {@link #callsInAgainAfterTheMark()}, but nothing outlives the check: main sets the mark
     * itself and joins the worker, which makes its four attempts while the check runs (random).
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void callsInAgainWhileCurrent() {
        StressMarks.iterationStart();
        Cell c = new Cell();
        Thread t = new Thread(() -> leftoverBody(c));
        StressMarks.registerThread(t);
        t.start();
        while (!c.started) {
            // an instrumented read
        }
        StressMarks.setMark();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError("interrupted", e);
        }
    }

    /**
     * Check 2 of a two-check launch; after {@link #callsInAgainAfterTheMark()} it is refused, and its main
     * does not run. Its main sets the mark, waits (outside instrumented code, bounded) until
     * the leftover thread's four attempts have ended, then makes three yielding accesses (random).
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void setsTheMarkThenYields() {
        StressMarks.setMark();
        StressMarks.awaitAttempts();
        Cell c = new Cell();
        c.value = 1;
        int v = c.value;
        c.value = v + 1;
    }

    /**
     * A worker parked inside a {@code synchronized} block when main returns; ten iterations (random).
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void parkedInsideSynchronizedBlock() {
        StressMarks.iterationStart();
        Object monitor = new Object();
        Cell c = new Cell();
        Thread t = new Thread(() -> {
            StressMarks.register();
            synchronized (monitor) {
                c.started = true;
                loop(c);
            }
            StressMarks.finished();
        });
        StressMarks.registerThread(t);
        t.start();
        while (!c.started) {
            // an instrumented read
        }
        StressMarks.mainEnd("parkedAtEnd");
    }

    /**
     * Pool of one: a task blocked on a lock that main holds, main blocked in a receive that nobody
     * answers.
     */
    private static void poolBlockedOnMainsLock(boolean secondTask) {
        ReentrantLock lock = new ReentrantLock();
        ExecutorService ex = Executors.newFixedThreadPool(1);
        StressMarks.addPool(ex);
        lock.lock();
        ex.submit(() -> {
            StressMarks.register();
            lock.lock();
            lock.unlock();
        });
        if (secondTask) {
            ex.submit(() -> {
                StressMarks.register();
            });
        }
        Channel.recv(CommunicationModel.ASYN);
    }

    /** {@link #poolBlockedOnMainsLock(boolean)}, one iteration (mp-random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "mp-random")
    public void s1Pool() {
        poolBlockedOnMainsLock(false);
    }

    /** {@link #poolBlockedOnMainsLock(boolean)} with a second task queued, ten iterations (mp-random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "mp-random")
    public void s2Pool() {
        poolBlockedOnMainsLock(true);
    }

    /** {@link #poolBlockedOnMainsLock(boolean)}, ten iterations (mp-random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "mp-random")
    public void mpPool() {
        poolBlockedOnMainsLock(false);
    }
}
