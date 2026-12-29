package org.mpi_sws.jmc.test.trust;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/**
 * Programs that wait for notifications. The result of an execution names the threads that got each
 * monitor, in order and also after a wait, the values read, and the last value written.
 */
final class WaitNotifyProgram {

    private final List<Object> monitors = new ArrayList<>();
    private final Map<String, String> result = new TreeMap<>();
    private int x;

    private WaitNotifyProgram() {}

    /**
     * Runs a thread for each script and joins them. The steps of a script are {@code l0} and {@code
     * u0} for entering and leaving the monitor 0, well nested, {@code t0}, {@code n0} and {@code N0}
     * for wait, notify and notifyAll on it, {@code c0} for waiting on it while x is 0, {@code r} for
     * reading x, and {@code w} for writing the number of the thread to x.
     *
     * @param scripts the steps of each thread, separated by blanks
     * @param numberOfMonitors the number of monitors
     * @return the result of the execution
     */
    static String run(List<String> scripts, int numberOfMonitors) {
        WaitNotifyProgram program = new WaitNotifyProgram();
        // The measurement of coverage does not support a read of a field that nobody has written.
        program.x = 0;
        for (int i = 0; i < numberOfMonitors; i++) {
            program.monitors.add(new Object());
        }
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < scripts.size(); i++) {
            int me = i + 1;
            String[] steps = scripts.get(i).split(" ");
            threads.add(new Thread(() -> program.steps(me, steps, 0)));
        }
        for (Thread thread : threads) {
            thread.start();
        }
        joinAll(threads);
        program.result.put("x", "" + program.x);
        return program.result.toString();
    }

    /** Runs the steps from the given one to the end of the block, and returns the one after it. */
    private int steps(int me, String[] steps, int from) {
        int i = from;
        while (i < steps.length) {
            String step = steps[i];
            i++;
            if (step.startsWith("u")) {
                return i;
            } else if (step.startsWith("l")) {
                synchronized (monitor(step)) {
                    entered(me, step);
                    i = steps(me, steps, i);
                }
            } else if (step.startsWith("t")) {
                await(me, step);
            } else if (step.startsWith("c")) {
                while (read(me) == 0) {
                    await(me, step);
                }
            } else if (step.startsWith("n")) {
                monitor(step).notify();
            } else if (step.startsWith("N")) {
                monitor(step).notifyAll();
            } else if (step.equals("r")) {
                read(me);
            } else {
                x = me;
            }
        }
        return i;
    }

    private Object monitor(String step) {
        return monitors.get(step.charAt(1) - '0');
    }

    private void entered(int me, String step) {
        result.merge("l" + step.charAt(1), "" + me, String::concat);
    }

    private int read(int me) {
        int value = x;
        result.merge("r" + me, "" + value, String::concat);
        return value;
    }

    private void await(int me, String step) {
        try {
            monitor(step).wait();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        entered(me, step);
    }

    /**
     * A thread waits with the monitor held twice. Main enters it meanwhile, and is not in it together
     * with the thread.
     *
     * @return the number of the thread that was in the monitor last
     */
    static String monitorHeldTwice() {
        WaitNotifyProgram program = new WaitNotifyProgram();
        Object monitor = new Object();
        Thread waiting =
                new Thread(
                        () -> {
                            synchronized (monitor) {
                                synchronized (monitor) {
                                    while (program.x == 0) {
                                        try {
                                            monitor.wait();
                                        } catch (InterruptedException e) {
                                            throw new IllegalStateException(e);
                                        }
                                    }
                                }
                                int before = program.x;
                                program.x = 5;
                                assert before == 1 : "main was in the monitor: " + before;
                            }
                        });
        waiting.start();
        synchronized (monitor) {
            program.x = 2;
            program.x = 1;
            monitor.notifyAll();
        }
        joinAll(List.of(waiting));
        return "" + program.x;
    }

    /**
     * A thread waits, and main notifies it after two writes in the monitor. The thread fails if it did
     * wait.
     *
     * @return a constant
     */
    static String failsAfterTheWait() {
        WaitNotifyProgram program = new WaitNotifyProgram();
        boolean[] waited = new boolean[1];
        Thread waiting =
                new Thread(
                        () -> {
                            synchronized (program) {
                                while (program.x == 0) {
                                    waited[0] = true;
                                    try {
                                        program.wait();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }
                            }
                        });
        waiting.start();
        synchronized (program) {
            program.x = 1;
            program.notify();
        }
        joinAll(List.of(waiting));
        if (waited[0]) {
            throw new AssertionError("the thread did wait");
        }
        return "complete";
    }

    /**
     * Main waits with a time limit.
     *
     * @return a constant
     */
    static String withATimeLimit() {
        Object monitor = new Object();
        synchronized (monitor) {
            try {
                monitor.wait(10);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        return "complete";
    }

    /**
     * Main waits on a thread, which notifies it when it ends.
     *
     * @return a constant
     */
    static String onAThread() {
        Thread thread = new Thread(() -> {});
        synchronized (thread) {
            thread.start();
            try {
                thread.wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        return "complete";
    }

    /**
     * As {@link #onAThread}, in a loop that ignores the interrupt.
     *
     * @return never
     */
    static String onAThreadInALoop() {
        Thread thread = new Thread(() -> {});
        synchronized (thread) {
            while (true) {
                try {
                    thread.wait();
                } catch (InterruptedException e) {
                    // goes on
                }
            }
        }
    }

    /** Starts a thread that waits on the object once. */
    private static Thread waitsOnce(Object monitor) {
        Thread waiting =
                new Thread(
                        () -> {
                            synchronized (monitor) {
                                try {
                                    monitor.wait();
                                } catch (InterruptedException e) {
                                    throw new IllegalStateException(e);
                                }
                            }
                        });
        waiting.start();
        return waiting;
    }

    /**
     * Two threads wait. A thread fails, and after its end main notifies one of them.
     *
     * @return a constant
     */
    static String failsBeforeNotifyOfSeveral() {
        Object monitor = new Object();
        List<Thread> waiting = List.of(waitsOnce(monitor), waitsOnce(monitor));
        Thread fails =
                new Thread(
                        () -> {
                            throw new AssertionError("the thread fails");
                        });
        fails.start();
        joinAll(List.of(fails));
        synchronized (monitor) {
            monitor.notify();
        }
        joinAll(waiting);
        return "complete";
    }

    /**
     * A thread fails, and after its end main joins a thread that nobody starts.
     *
     * @return a constant
     */
    static String failsBeforeAnUnorderedJoin() {
        Thread fails =
                new Thread(
                        () -> {
                            throw new AssertionError("the thread fails");
                        });
        fails.start();
        joinAll(List.of(fails, new Thread(() -> {})));
        return "complete";
    }

    /**
     * Two threads wait. A third one is halted by an assumption, and calls notify in a finally block.
     *
     * @return a constant
     */
    static String notifiesAfterAnAssumption() {
        Object monitor = new Object();
        List<Thread> threads = new ArrayList<>(List.of(waitsOnce(monitor), waitsOnce(monitor)));
        Thread halted =
                new Thread(
                        () -> {
                            synchronized (monitor) {
                                try {
                                    JmcAssume.assume(false);
                                } finally {
                                    monitor.notify();
                                }
                            }
                        });
        halted.start();
        threads.add(halted);
        joinAll(threads);
        return "complete";
    }

    /**
     * A thread waits until main has written, and main notifies once. Another thread is halted by an
     * assumption, and calls wait in a finally block. Main joins the first one.
     *
     * @return whether the first thread has waited, 0 or 1
     */
    static String waitsAfterAnAssumption() {
        WaitNotifyProgram program = new WaitNotifyProgram();
        int[] waited = new int[1];
        Thread waiting =
                new Thread(
                        () -> {
                            synchronized (program) {
                                while (program.x == 0) {
                                    waited[0] = 1;
                                    waitOn(program);
                                }
                            }
                        });
        Thread halted =
                new Thread(
                        () -> {
                            synchronized (program) {
                                try {
                                    JmcAssume.assume(false);
                                } finally {
                                    waitOn(program);
                                }
                            }
                        });
        waiting.start();
        halted.start();
        synchronized (program) {
            program.x = 1;
            program.notify();
        }
        joinAll(List.of(waiting));
        return "" + waited[0];
    }

    /** A thread waits at a condition of a lock without looking for a reason: a signal can come too early. */
    static String awaitsAlways() {
        ReentrantLock lock = new ReentrantLock();
        Condition changed = lock.newCondition();
        Thread waiting =
                new Thread(
                        () -> {
                            lock.lock();
                            awaitOn(changed);
                            lock.unlock();
                        });
        waiting.start();
        lock.lock();
        changed.signal();
        lock.unlock();
        joinAll(List.of(waiting));
        return "woken";
    }

    /**
     * As {@link #waitsAfterAnAssumption}, with a condition of a lock.
     *
     * @return whether the first thread has waited, 0 or 1
     */
    static String awaitsAfterAnAssumption() {
        WaitNotifyProgram program = new WaitNotifyProgram();
        ReentrantLock lock = new ReentrantLock();
        Condition changed = lock.newCondition();
        int[] waited = new int[1];
        Thread waiting =
                new Thread(
                        () -> {
                            lock.lock();
                            while (program.x == 0) {
                                waited[0] = 1;
                                awaitOn(changed);
                            }
                            lock.unlock();
                        });
        Thread halted =
                new Thread(
                        () -> {
                            lock.lock();
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                try {
                                    awaitOn(changed);
                                } finally {
                                    lock.unlock();
                                }
                            }
                        });
        waiting.start();
        halted.start();
        lock.lock();
        program.x = 1;
        changed.signal();
        lock.unlock();
        joinAll(List.of(waiting));
        return "" + waited[0];
    }

    private static void awaitOn(Condition condition) {
        try {
            condition.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void waitOn(Object monitor) {
        try {
            monitor.wait();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A thread writes with a lock held and is halted by an assumption. It notifies and releases the lock
     * in finally blocks. Main reads with the lock held.
     *
     * @return the value that main reads
     */
    static String notifiesAndUnlocksAfterAnAssumption() {
        WaitNotifyProgram program = new WaitNotifyProgram();
        ReentrantLock lock = new ReentrantLock();
        Thread halted =
                new Thread(
                        () -> {
                            lock.lock();
                            program.x = 1;
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                synchronized (program) {
                                    program.notifyAll();
                                }
                                lock.unlock();
                            }
                        });
        halted.start();
        lock.lock();
        try {
            return "" + program.x;
        } finally {
            lock.unlock();
        }
    }

    /**
     * A thread waits for ever, and another one fails.
     *
     * @param ends gets a line where the thread fails, and one where main has joined both
     */
    static void failsWhileAThreadWaits(List<String> ends) {
        Thread waiting = waitsOnce(new Object());
        Thread fails =
                new Thread(
                        () -> {
                            ends.add("failed");
                            throw new AssertionError("the thread fails");
                        });
        fails.start();
        joinAll(List.of(waiting, fails));
        ends.add("joined");
    }

    /**
     * The task of a pool waits until main has written.
     *
     * @return whether the task did wait
     */
    static String waitsInAPool() {
        WaitNotifyProgram program = new WaitNotifyProgram();
        ExecutorService pool = Executors.newFixedThreadPool(1);
        Future<Boolean> task =
                pool.submit(
                        () -> {
                            boolean waited = false;
                            synchronized (program) {
                                while (program.x == 0) {
                                    waited = true;
                                    program.wait();
                                }
                            }
                            return waited;
                        });
        synchronized (program) {
            program.x = 1;
            program.notify();
        }
        try {
            return "" + task.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new IllegalStateException(e);
        } finally {
            pool.shutdown();
        }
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
