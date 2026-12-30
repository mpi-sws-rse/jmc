package org.mpi_sws.jmc.test.stress;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.annotations.JmcTimeout;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

/**
 * Stress programs for the paths on which a thread calls the scheduler while it is not the task that
 * holds the turn: an executor shut down with a worker parked in a task, main returning (or failing)
 * while threads are parked, a failing iteration followed by the tear-down, a program interrupt of a
 * parked task, and two checks in one JVM. Each program leaves a reach indicator in {@link
 * StressMarks}, so that the runner can count the checks in which the path was taken. A worker still
 * parked when the check ends is released by the tear-down and leaves at the task manager's check
 * under its lock; the programs that count this install the wake hook of {@link
 * StressMarks#watchLeftoverWakes()}. Workers loop 500 instrumented accesses; under the random
 * strategy main spins on an instrumented flag until the workers have started, so that the moment is
 * reached on most schedules; the trust (FIFO) variants do not spin (a started thread that was never
 * scheduled is parked in its start wait). Two of the programs end with a failed assertion on
 * purpose, and {@link #programInterruptsParkedTask()} ends as not supported; the class name does
 * not end in {@code Test}, so the CI test stage does not run it (run by method name, through
 * {@link StressMain} or Gradle).
 */
public class OffTurnPathsChecks {

    /** Number of loop steps of a worker. */
    private static final int STEPS = 500;

    /** A worker's shared state: its start flag and a field it writes. */
    static final class Cell {
        boolean started;
        int value;
    }

    private static Runnable worker(Cell c) {
        return () -> {
            // Before the first instrumented access: a thread released at the end of the check, which
            // stops at its first instrumented access, still counts as having moved.
            StressMarks.step();
            StressMarks.register();
            c.started = true;
            for (int i = 0; i < STEPS; i++) {
                StressMarks.step();
                c.value = c.value + 1;
            }
            StressMarks.finished();
        };
    }

    /** Starts {@code k} workers; with {@code spin}, waits until each has started. */
    private static List<Cell> startWorkers(int k, boolean spin) {
        List<Cell> cells = new ArrayList<>();
        for (int i = 0; i < k; i++) {
            Cell c = new Cell();
            cells.add(c);
            Thread t = new Thread(worker(c));
            StressMarks.registerThread(t);
            t.start();
        }
        if (spin) {
            for (Cell c : cells) {
                while (!c.started) {
                    // an instrumented read: a scheduling point
                }
            }
        }
        return cells;
    }

    private static void mainReturns(int k, boolean spin) {
        StressMarks.watchLeftoverWakes();
        StressMarks.iterationStart();
        startWorkers(k, spin);
        StressMarks.mainEnd("parkedAtEnd");
    }

    /** Main returns with one worker parked (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void mainReturnsWithParkedThread() {
        mainReturns(1, true);
    }

    /** Main returns with two workers parked (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void mainReturnsWithTwoParkedThreads() {
        mainReturns(2, true);
    }

    /** Main returns with four workers parked (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void mainReturnsWithFourParkedThreads() {
        mainReturns(4, true);
    }

    /** Main fails an assertion with two workers parked (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void mainAssertFailsWithParkedThreads() {
        StressMarks.watchLeftoverWakes();
        StressMarks.iterationStart();
        startWorkers(2, true);
        StressMarks.mainEnd("parkedAtEnd");
        throw new AssertionError("main fails with two workers parked");
    }

    /** Iterations with two workers parked at main's end; main fails in iteration 5 (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20, strategy = "random")
    public void failingIterationThenTearDown() {
        long it = StressMarks.iterationStart();
        startWorkers(2, true);
        StressMarks.mainEnd("parkedAtEnd");
        if (it >= 5) {
            throw new AssertionError("iteration " + it);
        }
    }

    /** An executor is shut down while its worker is parked inside a task (random). */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void executorShutdownWithParkedWorker() {
        StressMarks.iterationStart();
        ExecutorService ex = Executors.newFixedThreadPool(1);
        Cell c = new Cell();
        ex.submit(worker(c));
        while (!c.started) {
            // an instrumented read
        }
        StressMarks.mainEnd("parkedAtShutdown");
        ex.shutdown();
    }

    /**
     * As {@link #executorShutdownWithParkedWorker()}, with JMC's debug log (one log file per
     * iteration under the report path), to see which thread runs which step around the shut-down.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random", debug = true)
    public void executorShutdownWithParkedWorkerDebug() {
        executorShutdownWithParkedWorker();
    }

    /**
     * As {@link #executorShutdownWithParkedWorker()}, but main goes on after the shut-down: it starts a
     * thread that writes a field, joins it and reads the field; three iterations (random). Each
     * iteration that gets past the read counts {@code afterShutdownDone}.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 3, strategy = "random")
    public void executorShutdownThenContinue() {
        executorShutdownWithParkedWorker();
        Cell d = new Cell();
        Thread t = new Thread(() -> d.value = 1);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new AssertionError("interrupted", e);
        }
        if (d.value != 1) {
            throw new AssertionError("the write of the joined thread is lost");
        }
        StressMarks.count("afterShutdownDone");
    }

    /** Reads the interrupt flag of the calling thread; not instrumented. */
    @JmcIgnoreInstrumentation
    static final class OwnFlag {

        private OwnFlag() {}

        /** Counts {@code workerInterrupted} if the calling thread is interrupted. */
        static void countIfSet() {
            if (Thread.currentThread().isInterrupted()) {
                StressMarks.count("workerInterrupted");
            }
        }
    }

    /**
     * Main interrupts a parked worker (random). JMC does not model the interrupt: on every run the
     * call throws in main, which counts {@code refusedInMain}, and the check fails with "not
     * supported: java.lang.Thread.interrupt()". The worker is not interrupted: it stays parked
     * until the end of the check releases it ({@code leftoverWake}), and then its interrupt flag
     * is not set (no {@code workerInterrupted}). The flag alone does not show this, since a wait
     * that ends by an interrupt clears it.
     *
     * <p>Not a JUnit test, since the check always fails: {@link StressMain} runs it, and {@code
     * stress-table.py} has the planned result. {@code InterruptRefusedTest} tests the refusal in CI.
     * With a configuration of its own JUnit would find the method; the limit takes the place of the
     * number of iterations, and the refusal ends the check in the first one.
     */
    @JmcTimeout(60)
    public void programInterruptsParkedTask() {
        StressMarks.watchLeftoverWakes();
        StressMarks.iterationStart();
        Cell c = new Cell();
        Runnable body = worker(c);
        Thread t =
                new Thread(
                        () -> {
                            try {
                                body.run();
                            } finally {
                                OwnFlag.countIfSet();
                            }
                        });
        StressMarks.registerThread(t);
        t.start();
        while (!c.started) {
            // an instrumented read
        }
        StressMarks.mainEnd("parkedAtInterrupt");
        try {
            t.interrupt();
        } catch (JmcUnsupportedFeatureException e) {
            StressMarks.count("refusedInMain");
            throw e;
        }
    }

    /**
     * As {@link #mainReturnsWithParkedThread()}, but a worker released by the tear-down waits in the
     * wake hook (outside the instrumented code, at most 3 s) until the next check of the JVM has
     * started an iteration, and only then reaches the task manager's check; run twice in one JVM. The
     * second check waits for the thread of the first, so that none leaves during it.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "random")
    public void mainReturnsLingering() {
        StressMarks.lingerIntoNextCheck(true);
        mainReturns(1, true);
    }

    /** As {@link #mainReturnsWithParkedThread()}, under trust FIFO without the spin. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "trust",
            schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    public void trustMainReturnsWithParkedThread() {
        mainReturns(1, false);
    }

    /** As {@link #mainReturnsWithTwoParkedThreads()}, under trust FIFO without the spin. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "trust",
            schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    public void trustMainReturnsWithTwoParkedThreads() {
        mainReturns(2, false);
    }

    /** As {@link #mainReturnsWithFourParkedThreads()}, under trust FIFO without the spin. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1, strategy = "trust",
            schedulingPolicy = TrustStrategy.SchedulingPolicy.FIFO)
    public void trustMainReturnsWithFourParkedThreads() {
        mainReturns(4, false);
    }
}
