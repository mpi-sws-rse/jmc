package org.mpi_sws.jmc.test.trust;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/**
 * Programs that can deadlock. The result of an execution names the threads that got each lock, in
 * order, the values read, and the last value written. An execution that deadlocks has no result.
 */
final class LockDeadlockProgram {

    private final List<ReentrantLock> locks = new ArrayList<>();
    private final Map<String, String> result = new TreeMap<>();
    private int x;

    private LockDeadlockProgram() {}

    /**
     * Runs a thread for each script and joins them. The steps of a script are {@code l0} and {@code
     * u0} for taking and releasing the lock 0, {@code r} for reading x, {@code w} for writing the
     * number of the thread to x, {@code s} for a condition on a new symbolic integer, and {@code a}
     * for the assumption that x is 0, which ends the thread if it does not hold.
     *
     * @param scripts the steps of each thread, separated by blanks
     * @param numberOfLocks the number of locks
     * @return the result of the execution
     */
    static String run(List<String> scripts, int numberOfLocks) {
        LockDeadlockProgram program = new LockDeadlockProgram();
        for (int i = 0; i < numberOfLocks; i++) {
            program.locks.add(new ReentrantLock());
        }
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < scripts.size(); i++) {
            int me = i + 1;
            String[] steps = scripts.get(i).split(" ");
            threads.add(new Thread(() -> program.steps(me, steps)));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        joinAll(threads);
        program.result.put("x", "" + program.x);
        return program.result.toString();
    }

    private void steps(int me, String[] steps) {
        int reads = 0;
        int conditions = 0;
        for (String step : steps) {
            if (step.startsWith("l")) {
                locks.get(step.charAt(1) - '0').lock();
                result.merge(step, "" + me, String::concat);
            } else if (step.startsWith("u")) {
                locks.get(step.charAt(1) - '0').unlock();
            } else if (step.equals("r")) {
                int value = x;
                reads++;
                result.put("r" + me + reads, "" + value);
            } else if (step.equals("s")) {
                conditions++;
                SymbolicInteger u = new SymbolicInteger("u" + me + conditions);
                boolean positive = new SymbolicFormula().evaluate(new ArithmeticFormula().gt(u, 0));
                result.put("s" + me + conditions, positive ? "1" : "0");
            } else if (step.equals("a")) {
                int value = x;
                result.put("a" + me, "" + value);
                JmcAssume.assume(value == 0);
            } else {
                x = me;
            }
        }
    }

    /**
     * Two threads take two monitors in opposite orders.
     *
     * @return the threads in the order in which they held both monitors
     */
    static String monitors() {
        Object a = new Object();
        Object b = new Object();
        StringBuilder order = new StringBuilder();
        Thread first =
                new Thread(
                        () -> {
                            synchronized (a) {
                                synchronized (b) {
                                    order.append(1);
                                }
                            }
                        });
        Thread second =
                new Thread(
                        () -> {
                            synchronized (b) {
                                synchronized (a) {
                                    order.append(2);
                                }
                            }
                        });
        first.start();
        second.start();
        joinAll(List.of(first, second));
        return order.toString();
    }

    /**
     * Main and a thread take two locks in opposite orders, and main releases its first lock and
     * writes in a {@code finally} block, which it also runs when it is stopped in a deadlock. A
     * third thread reads what main writes there.
     *
     * @return the order in which main and the thread held both locks, and the value read
     */
    static String mainWithFinally() {
        LockDeadlockProgram program = new LockDeadlockProgram();
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        StringBuilder order = new StringBuilder();
        int[] seen = new int[1];
        Thread other =
                new Thread(
                        () -> {
                            b.lock();
                            a.lock();
                            order.append("t");
                            a.unlock();
                            b.unlock();
                        });
        Thread reader = new Thread(() -> seen[0] = program.x);
        other.start();
        reader.start();
        a.lock();
        try {
            b.lock();
            order.append("m");
            b.unlock();
        } finally {
            program.x = 1;
            a.unlock();
        }
        joinAll(List.of(other, reader));
        return order + " " + seen[0];
    }

    /**
     * Main holds a lock that three threads need, and joins them. It writes 1000 times in a {@code
     * finally} block.
     *
     * @return nothing: no execution completes
     */
    static String alwaysDeadlocks() {
        LockDeadlockProgram program = new LockDeadlockProgram();
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            int me = i;
            threads.add(
                    new Thread(
                            () -> {
                                program.x = me;
                                lock.lock();
                            }));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        try {
            joinAll(threads);
        } finally {
            for (int i = 0; i < 1000; i++) {
                program.x = i;
            }
        }
        return "complete";
    }

    /**
     * Two threads take two locks in opposite orders. Main asserts in a {@code finally} block that
     * both have finished, which holds in every execution that is not a deadlock.
     *
     * @param swallow whether main catches the exception that stops it, and goes on
     * @return the threads that have finished
     */
    static String assertionAfterTheDeadlock(boolean swallow) {
        ReentrantLock a = new ReentrantLock();
        ReentrantLock b = new ReentrantLock();
        StringBuilder finished = new StringBuilder();
        List<Thread> threads =
                List.of(
                        new Thread(() -> takeBoth(a, b, () -> finished.append(1))),
                        new Thread(() -> takeBoth(b, a, () -> finished.append(2))));
        for (Thread thread : threads) {
            thread.start();
        }
        try {
            joinAll(threads);
        } catch (RuntimeException e) {
            if (!swallow) {
                throw e;
            }
        } finally {
            if (!swallow && finished.length() < 2) {
                throw new AssertionError("only finished: " + finished);
            }
        }
        return finished.toString();
    }

    private static void takeBoth(ReentrantLock first, ReentrantLock second, Runnable inside) {
        first.lock();
        second.lock();
        inside.run();
        second.unlock();
        first.unlock();
    }

    /**
     * A thread waits until main has set x, and main notifies it.
     *
     * @param swallow whether the thread catches the exceptions of the wait, and goes on
     * @return the value that the thread sees
     */
    static String waitAndNotify(boolean swallow) {
        LockDeadlockProgram program = new LockDeadlockProgram();
        int[] seen = new int[1];
        Thread waiting =
                new Thread(
                        () -> {
                            synchronized (program) {
                                while (program.x == 0) {
                                    try {
                                        program.wait();
                                    } catch (InterruptedException e) {
                                        if (!swallow) {
                                            throw new IllegalStateException(e);
                                        }
                                    }
                                }
                                seen[0] = program.x;
                            }
                        });
        waiting.start();
        synchronized (program) {
            program.x = 1;
            program.notify();
        }
        joinAll(List.of(waiting));
        return "" + seen[0];
    }

    /**
     * A thread takes a lock that it holds.
     *
     * @return a constant
     */
    static String sameLockTwice() {
        ReentrantLock lock = new ReentrantLock();
        Thread thread = new Thread(() -> takeBoth(lock, lock, () -> {}));
        thread.start();
        joinAll(List.of(thread));
        return "complete";
    }

    /**
     * Main takes a lock that it holds, and asserts in a {@code finally} block that it got it.
     *
     * @return a constant
     */
    static String sameLockTwiceInMain() {
        ReentrantLock lock = new ReentrantLock();
        boolean acquired = false;
        lock.lock();
        try {
            lock.lock();
            acquired = true;
        } finally {
            if (!acquired) {
                throw new AssertionError("not acquired");
            }
        }
        return "complete";
    }

    /**
     * Main holds a lock that a thread needs, and joins it. A {@code finally} block makes an object
     * that JMC does not support.
     *
     * @return a constant
     */
    static String unsupportedAfterTheDeadlock() {
        ReentrantLock lock = new ReentrantLock();
        lock.lock();
        Thread thread = new Thread(lock::lock);
        thread.start();
        try {
            joinAll(List.of(thread));
        } finally {
            new Semaphore(1);
        }
        return "complete";
    }

    private static void joinAll(List<Thread> threads) {
        for (Thread thread : threads) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
