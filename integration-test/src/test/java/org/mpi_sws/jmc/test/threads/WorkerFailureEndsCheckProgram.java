package org.mpi_sws.jmc.test.threads;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/**
 * The programs of {@link WorkerFailureEndsCheckTest} (instrumented). In each, main starts one
 * thread, the worker, unless its comment names another. No {@code static} field.
 */
public class WorkerFailureEndsCheckProgram {

    /** A shared field: its accesses are events. */
    int x;

    /** An exception whose text reads a shared field of the program. */
    static final class ReadingException extends RuntimeException {
        /** The program whose field the text reads. */
        private final transient WorkerFailureEndsCheckProgram program;

        /** Creates the exception for the program. */
        ReadingException(WorkerFailureEndsCheckProgram program) {
            this.program = program;
        }

        @Override
        public String getMessage() {
            return "text with x = " + program.x;
        }
    }

    /** An error whose text reads a shared field of the program. */
    static final class ReadingError extends Error {
        /** The program whose field the text reads. */
        private final transient WorkerFailureEndsCheckProgram program;

        /** Creates the error for the program. */
        ReadingError(WorkerFailureEndsCheckProgram program) {
            this.program = program;
        }

        @Override
        public String getMessage() {
            return "text with x = " + program.x;
        }
    }

    /** Starts a worker with the given body and joins it if {@code joined}. */
    private void runWorker(Runnable body, boolean joined) {
        Thread worker = new Thread(body);
        worker.start();
        if (joined) {
            try {
                worker.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /** Throws any throwable, a checked exception too, without declaring it. */
    @SuppressWarnings("unchecked")
    private <E extends Throwable> void sneakyThrow(Throwable failure) throws E {
        throw (E) failure;
    }

    /** The worker throws {@code failure}, and main joins it. */
    public void workerThrows(Throwable failure) {
        runWorker(() -> this.<RuntimeException>sneakyThrow(failure), true);
    }

    /**
     * The worker writes {@link #x} and throws {@code failure}; main joins it, then starts and
     * joins a second thread, which writes {@link #x} again.
     *
     * @param wentOn run by main at its end if it reads the write of the second thread
     */
    public void workerThrowsAndOthersGoOn(Throwable failure, Runnable wentOn) {
        runWorker(
                () -> {
                    x = 1;
                    this.<RuntimeException>sneakyThrow(failure);
                },
                true);
        runWorker(() -> x = 2, true);
        if (x == 2) {
            wentOn.run();
        }
    }

    /** The worker fails an assertion on a value it has written itself. */
    public void workerAssertionFails(boolean joined) {
        runWorker(
                () -> {
                    x = 1;
                    if (x == 1) {
                        throw new AssertionError("worker assertion");
                    }
                },
                joined);
    }

    /** The worker throws an exception whose text reads {@link #x}. */
    public void workerExceptionTextReadsField() {
        workerThrows(new ReadingException(this));
    }

    /** The worker throws an error whose text reads {@link #x}. */
    public void workerErrorTextReadsField() {
        workerThrows(new ReadingError(this));
    }

    /** The worker calls {@link AtomicInteger#lazySet}. */
    public void workerCallsLazySet() {
        AtomicInteger n = new AtomicInteger();
        runWorker(() -> n.lazySet(1), true);
    }

    /**
     * The worker attempts a free lock, with a time or without.
     *
     * @param locked run by the worker if the attempt succeeds
     */
    public void workerAttemptsLock(boolean timed, Runnable locked) {
        ReentrantLock lock = new ReentrantLock();
        runWorker(
                () -> {
                    boolean success;
                    try {
                        success = timed ? lock.tryLock(1, TimeUnit.SECONDS) : lock.tryLock();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    if (success) {
                        lock.unlock();
                        locked.run();
                    }
                },
                true);
    }

    /** The worker asks whether a free lock is locked. */
    public void workerAsksWhetherLocked() {
        ReentrantLock lock = new ReentrantLock();
        runWorker(
                () -> {
                    if (lock.isLocked()) {
                        x = 1;
                    }
                },
                true);
    }

    /** The worker asks whether it holds a free lock. */
    public void workerAsksWhetherItHoldsTheLock() {
        ReentrantLock lock = new ReentrantLock();
        runWorker(
                () -> {
                    if (lock.isHeldByCurrentThread()) {
                        x = 1;
                    }
                },
                true);
    }

    /**
     * The worker attempts a free lock inside a handler for every {@link RuntimeException}.
     *
     * @param caught run by the worker when the attempt has thrown
     */
    public void workerCatchesWhatLockAttemptThrows(Runnable caught) {
        ReentrantLock lock = new ReentrantLock();
        runWorker(
                () -> {
                    try {
                        if (lock.tryLock()) {
                            lock.unlock();
                        }
                    } catch (RuntimeException e) {
                        caught.run();
                    }
                },
                true);
    }

    /** Makes a choice, which is an event, and writes {@link #x} if the answer is yes. */
    private void choose() {
        if (Nondet.chooseBoolean()) {
            x = 1;
        }
    }

    /** The worker makes a choice. */
    public void workerChooses() {
        runWorker(this::choose, true);
    }

    /** Main makes a choice. */
    public void mainChooses() {
        choose();
    }

    /** Main calls the run method of a thread object, whose body makes a choice. */
    public void inlineRunChooses() {
        new Thread(this::choose).run();
    }

    /**
     * The worker makes a choice inside a handler for every {@link RuntimeException}.
     *
     * @param caught run by the worker when the choice has thrown
     */
    public void workerCatchesWhatChoiceThrows(Runnable caught) {
        runWorker(
                () -> {
                    try {
                        choose();
                    } catch (RuntimeException e) {
                        caught.run();
                    }
                },
                true);
    }

    /** The worker makes a choice and wraps what the choice throws in an exception. */
    public void workerWrapsWhatChoiceThrows() {
        runWorker(
                () -> {
                    try {
                        choose();
                    } catch (RuntimeException e) {
                        throw new IllegalStateException("choice", e);
                    }
                },
                true);
    }

    /** The worker attempts a free lock and wraps what the attempt throws in an exception. */
    public void workerWrapsWhatLockAttemptThrows() {
        ReentrantLock lock = new ReentrantLock();
        runWorker(
                () -> {
                    try {
                        if (lock.tryLock()) {
                            lock.unlock();
                        }
                    } catch (RuntimeException e) {
                        throw new IllegalStateException("lock attempt", e);
                    }
                },
                true);
    }

    /** The worker catches its own exception; {@code caught[0]} is set when it has. */
    public void workerCatchesItsException(boolean[] caught) {
        runWorker(
                () -> {
                    try {
                        x = 1;
                        throw new IllegalStateException("caught by the worker");
                    } catch (IllegalStateException e) {
                        caught[0] = true;
                    }
                },
                true);
    }

    /** The worker catches its own error; {@code caught[0]} is set when it has. */
    public void workerCatchesItsError(boolean[] caught) {
        runWorker(
                () -> {
                    try {
                        x = 1;
                        throw new AssertionError("caught by the worker");
                    } catch (AssertionError e) {
                        caught[0] = true;
                    }
                },
                true);
    }

    /** The worker writes a field and ends. */
    public void workerEndsNormally() {
        runWorker(() -> x = 1, true);
    }

    /** Main fails with {@code failure} after a worker that ended normally. */
    public void mainFails(AssertionError failure) {
        runWorker(() -> x = 1, true);
        throw failure;
    }

    /** The worker fails, and main fails after joining it. */
    public void workerThenMainFail(Error ofWorker, AssertionError ofMain) {
        workerThrows(ofWorker);
        throw ofMain;
    }

    /**
     * Main returns while it holds the lock the worker needs, without a join: the worker can never
     * go on, and the end of the iteration stops it.
     *
     * @param wraps whether the worker throws an error of its own when it is stopped
     * @param stopped run by the worker when it is stopped
     */
    public void workerStoppedAtTheEnd(boolean wraps, Runnable stopped) {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        runWorker(
                () -> {
                    try {
                        lock.lock();
                    } catch (Throwable halt) {
                        stopped.run();
                        if (wraps) {
                            throw new AssertionError("stopped", halt);
                        }
                        throw halt;
                    }
                },
                false);
    }

    /** The worker is halted by a false assumption and wraps the halt in its own exception. */
    public void workerWrapsHaltOfAssumption() {
        runWorker(
                () -> {
                    try {
                        JmcAssume.assume(false);
                    } catch (RuntimeException halt) {
                        throw new IllegalStateException("wrapped", halt);
                    }
                },
                true);
    }

    /** The worker is halted by a false assumption and wraps the halt in its own error. */
    public void workerWrapsHaltOfAssumptionInError() {
        runWorker(
                () -> {
                    try {
                        JmcAssume.assume(false);
                    } catch (RuntimeException halt) {
                        throw new AssertionError("wrapped", halt);
                    }
                },
                true);
    }

    /**
     * The worker is halted by a false assumption, and its {@code finally} block throws {@code
     * failure}.
     */
    public void workerThrowsAfterHaltOfAssumption(Throwable failure) {
        runWorker(
                () -> {
                    try {
                        JmcAssume.assume(false);
                    } finally {
                        this.<RuntimeException>sneakyThrow(failure);
                    }
                },
                true);
    }

    /** The worker is halted by a false assumption. */
    public void workerHaltedByAssumption() {
        runWorker(() -> JmcAssume.assume(false), true);
    }

    /**
     * The worker asks whether it holds a lock while it holds the lock and after it has released
     * it.
     *
     * @param right run by the worker if the answers are yes and no
     */
    public void workerAsksWhetherItHoldsItsLock(Runnable right) {
        ReentrantLock lock = new ReentrantLock();
        runWorker(
                () -> {
                    lock.lock();
                    boolean whileHeld = lock.isHeldByCurrentThread();
                    lock.unlock();
                    boolean afterwards = lock.isHeldByCurrentThread();
                    if (whileHeld && !afterwards) {
                        right.run();
                    }
                },
                true);
    }

    /**
     * The worker asks whether a lock is locked while it holds the lock and after it has released
     * it.
     *
     * @param right run by the worker if the answers are yes and no
     */
    public void workerAsksBeforeAndAfterUnlock(Runnable right) {
        ReentrantLock lock = new ReentrantLock();
        runWorker(
                () -> {
                    lock.lock();
                    boolean whileHeld = lock.isLocked();
                    lock.unlock();
                    boolean afterwards = lock.isLocked();
                    if (whileHeld && !afterwards) {
                        right.run();
                    }
                },
                true);
    }

    /** Main attempts a free lock, with a time or without. */
    public void mainAttemptsLock(boolean timed) throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        boolean success = timed ? lock.tryLock(1, TimeUnit.SECONDS) : lock.tryLock();
        if (success) {
            lock.unlock();
        }
    }

    /** Main asks whether a free lock is locked. */
    public void mainAsksWhetherLocked() {
        if (new ReentrantLock().isLocked()) {
            x = 1;
        }
    }

    /** Main asks whether it holds a free lock. */
    public void mainAsksWhetherItHoldsTheLock() {
        if (new ReentrantLock().isHeldByCurrentThread()) {
            x = 1;
        }
    }

    /** Main calls the run method of a thread object, whose body attempts a free lock. */
    public void inlineRunAttemptsLock() {
        ReentrantLock lock = new ReentrantLock();
        new Thread(
                        () -> {
                            if (lock.tryLock()) {
                                lock.unlock();
                            }
                        })
                .run();
    }

    /**
     * Main calls the run method of a thread object, whose body fails an assertion, and catches
     * the error.
     *
     * @param caught run by main when it has caught the error
     */
    public void inlineRunFailsAndMainCatches(Runnable caught) {
        try {
            new Thread(
                            () -> {
                                throw new AssertionError("of the body");
                            })
                    .run();
        } catch (AssertionError e) {
            caught.run();
        }
    }

    /** Starts two workers with the given body, then joins both. */
    private void runTwoWorkers(Runnable body) {
        Thread first = new Thread(body);
        Thread second = new Thread(body);
        first.start();
        second.start();
        try {
            first.join();
            second.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Two workers read and write {@link #x}; each fails its assertion after its write. Main joins
     * both.
     *
     * @param written whether main writes {@link #x} before it starts the workers
     */
    public void racingWorkersFail(boolean written) {
        racingWorkers(
                written,
                () -> {
                    throw new AssertionError("worker assertion");
                });
    }

    /**
     * Two workers read and write {@link #x}. Main joins both.
     *
     * @param written whether main writes {@link #x} before it starts the workers
     * @param end run by each worker at its end
     */
    public void racingWorkers(boolean written, Runnable end) {
        if (written) {
            x = 1;
        }
        runTwoWorkers(
                () -> {
                    x = x + 1;
                    end.run();
                });
    }

    /**
     * Two workers read and write {@link #x}. A worker that is stopped there starts a thread on
     * its way out, which makes a choice.
     *
     * @param stopped run by a stopped worker before it starts the thread
     */
    public void stoppedWorkersStartAThread(Runnable stopped) {
        runTwoWorkers(
                () -> {
                    boolean ended = false;
                    try {
                        x = x + 1;
                        ended = true;
                    } finally {
                        if (!ended) {
                            stopped.run();
                            new Thread(() -> Nondet.chooseBoolean()).start();
                        }
                    }
                });
    }

    /** The worker throws {@code failure}; main joins it and is halted by a false assumption. */
    public void workerThrowsAndMainIsHalted(Throwable failure) {
        workerThrows(failure);
        JmcAssume.assume(false);
    }

    /** The worker throws {@code ofWorker}; main joins it and throws {@code ofMain}. */
    public void workerThenMainThrow(Error ofWorker, RuntimeException ofMain) {
        workerThrows(ofWorker);
        throw ofMain;
    }

    /**
     * Main returns while it holds the lock the worker needs, without a join. The worker is
     * stopped at the lock at the end of the iteration, and its {@code finally} block throws
     * {@code failure}, or attempts a free lock if that is {@code null}.
     *
     * @param stopped run by the {@code finally} block first
     */
    public void workerStoppedAtTheEndThenFinally(Throwable failure, Runnable stopped) {
        ReentrantLock held = new ReentrantLock();
        ReentrantLock free = new ReentrantLock();
        held.lock();
        runWorker(
                () -> {
                    try {
                        held.lock();
                    } finally {
                        stopped.run();
                        if (failure == null) {
                            free.tryLock();
                        } else {
                            this.<RuntimeException>sneakyThrow(failure);
                        }
                    }
                },
                false);
    }
}
