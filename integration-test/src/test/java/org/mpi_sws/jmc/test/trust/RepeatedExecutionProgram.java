package org.mpi_sws.jmc.test.trust;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.IntConsumer;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.runtime.JmcRuntime;

/**
 * Two threads add to a counter under one lock. Before that, main does something that an execution
 * which is run again may not repeat.
 */
final class RepeatedExecutionProgram {

    /** One class per use: the JVM initialises a class once, whatever check needs it first. */
    static final class InitialisedByFifo {
        static int number = 7;
    }

    static final class InitialisedByLifo {
        static int number = 7;
    }

    static final class InitialisedByRandom {
        static int number = 7;
    }

    static final class InitialisedByPoolFifo {
        static int number = 7;
    }

    static final class InitialisedByPoolLifo {
        static int number = 7;
    }

    static final class InitialisedByPoolRandom {
        static int number = 7;
    }

    /** Counts the executions of the JVM. No model checker sees the field. */
    @JmcIgnoreInstrumentation
    static final class Executions {
        private static int count;

        static int next() {
            return count++;
        }
    }

    /** Whether an execution of the check has asked. A test sets it back before its check. */
    @JmcIgnoreInstrumentation
    static final class WrittenOnce {
        static boolean done;

        static boolean isFirst() {
            boolean first = !done;
            done = true;
            return first;
        }
    }

    /** Counts the assumptions or the executions of a check. No model checker sees the field. */
    @JmcIgnoreInstrumentation
    static final class Assumptions {
        static int count;

        static int next() {
            return count++;
        }
    }

    static final class Cell {
        int value;
    }

    private int x;

    private RepeatedExecutionProgram() {}

    private void add(ReentrantLock lock) {
        lock.lock();
        x = x + 1;
        lock.unlock();
    }

    private void addInTwoThreads(ReentrantLock lock) throws InterruptedException {
        Thread first = new Thread(() -> add(lock));
        Thread second = new Thread(() -> add(lock));
        first.start();
        second.start();
        first.join();
        second.join();
    }

    private void addInAPool(ReentrantLock lock) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        if (pool.isTerminated()) {
            throw new AssertionError("not shut down");
        }
        Future<?> first = pool.submit(() -> add(lock));
        Future<?> second = pool.submit(() -> add(lock));
        try {
            first.get();
            second.get();
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
        pool.shutdown();
    }

    static void run(String what, IntConsumer end) {
        RepeatedExecutionProgram p = new RepeatedExecutionProgram();
        ReentrantLock lock = new ReentrantLock();
        try {
            if (what.endsWith(", wrapped")) {
                try {
                    run(what.replace(", wrapped", ""), end);
                } catch (RuntimeException e) {
                    throw new IllegalStateException("wrapped", e);
                }
                return;
            }
            switch (what) {
                case "nothing" -> p.addInTwoThreads(lock);
                case "other element" -> {
                    int[] array = new int[2];
                    array[Executions.next() % 2] = 1;
                    p.addInTwoThreads(lock);
                }
                case "other array" -> {
                    int[] even = new int[1];
                    int[] odd = new int[1];
                    even[0] = 0;
                    odd[0] = 0;
                    int[] array = Executions.next() % 2 == 0 ? even : odd;
                    array[0] = 1;
                    p.addInTwoThreads(lock);
                }
                case "no such element" -> {
                    int[] array = new int[1];
                    try {
                        array[array.length] = 1;
                    } catch (ArrayIndexOutOfBoundsException e) {
                        p.addInTwoThreads(lock);
                    }
                }
                case "initialiser FIFO" -> {
                    p.x = InitialisedByFifo.number - 7;
                    p.addInTwoThreads(lock);
                }
                case "initialiser LIFO" -> {
                    p.x = InitialisedByLifo.number - 7;
                    p.addInTwoThreads(lock);
                }
                case "initialiser RANDOM" -> {
                    p.x = InitialisedByRandom.number - 7;
                    p.addInTwoThreads(lock);
                }
                case "pool" -> p.addInAPool(lock);
                case "pool, initialiser FIFO" -> {
                    p.x = InitialisedByPoolFifo.number - 7;
                    p.addInAPool(lock);
                }
                case "pool, initialiser LIFO" -> {
                    p.x = InitialisedByPoolLifo.number - 7;
                    p.addInAPool(lock);
                }
                case "pool, initialiser RANDOM" -> {
                    p.x = InitialisedByPoolRandom.number - 7;
                    p.addInAPool(lock);
                }
                case "random number" -> {
                    new JmcRandom().nextInt(2);
                    p.addInTwoThreads(lock);
                }
                case "random number before a join" -> {
                    Thread thread = new Thread(() -> p.add(lock));
                    thread.start();
                    new JmcRandom().nextInt(2);
                    thread.join();
                    p.x = 0;
                    p.addInTwoThreads(lock);
                }
                case "random number of a halted thread", "halted thread" -> {
                    Thread thread =
                            new Thread(
                                    () -> {
                                        try {
                                            JmcAssume.assume(false);
                                        } finally {
                                            if (what.startsWith("random")) {
                                                new JmcRandom().nextInt(2);
                                            }
                                        }
                                    });
                    thread.start();
                    p.addInTwoThreads(lock);
                }
                case "notification" -> {
                    synchronized (lock) {
                        lock.notifyAll();
                    }
                    p.addInTwoThreads(lock);
                }
                case "write only once" -> {
                    Thread thread = new Thread(() -> p.add(lock));
                    thread.start();
                    if (WrittenOnce.isFirst()) {
                        new Cell().value = 1;
                    }
                    thread.join();
                    p.x = 0;
                    p.addInTwoThreads(lock);
                }
                case "write, then step without an operation", "join, then step without an operation" -> {
                    Thread thread = new Thread(() -> p.add(lock));
                    thread.start();
                    if (Assumptions.next() > 0) {
                        JmcRuntime.yield();
                    } else if (what.startsWith("write")) {
                        new Cell().value = 1;
                    }
                    thread.join();
                    p.x = 0;
                    p.addInTwoThreads(lock);
                }
                case "early wait for a pool" -> {
                    ExecutorService pool = Executors.newFixedThreadPool(2);
                    if (pool.awaitTermination(1, TimeUnit.MILLISECONDS)) {
                        throw new AssertionError("not shut down");
                    }
                    p.addInTwoThreads(lock);
                    pool.shutdown();
                }
                case "access through null" -> {
                    Cell none = null;
                    try {
                        none.value = 1;
                    } catch (NullPointerException e) {
                        p.x = 0;
                    }
                    p.addInTwoThreads(lock);
                }
                case "failure, then other object" -> {
                    // The thread fails in the second execution only.
                    Thread thread =
                            new Thread(
                                    () -> {
                                        p.add(lock);
                                        if (!WrittenOnce.isFirst()) {
                                            throw new AssertionError("of the thread");
                                        }
                                    });
                    thread.start();
                    thread.join();
                    run("other object", end);
                    return;
                }
                case "assumption false, then true", "assumption true, then false" -> {
                    boolean firstResult = what.startsWith("assumption true");
                    Thread thread =
                            new Thread(
                                    () -> {
                                        boolean first = Assumptions.next() == 0;
                                        // Nothing follows that would differ too.
                                        JmcAssume.assume(first == firstResult);
                                    });
                    // No join: main would not go on after a false assumption.
                    thread.start();
                    p.addInTwoThreads(lock);
                }
                case "other object" -> {
                    Cell even = new Cell();
                    Cell odd = new Cell();
                    even.value = 0;
                    odd.value = 0;
                    Cell cell = Executions.next() % 2 == 0 ? even : odd;
                    cell.value = 1;
                    p.addInTwoThreads(lock);
                }
                default -> throw new IllegalArgumentException(what);
            }
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        end.accept(p.x);
    }
}
