package org.mpi_sws.jmc.test.estimation;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * Four threads that write and then read one atomic integer, joined by main. The reads have several
 * sources, so an estimator picks revisits and asks for re-executions while threads are paused.
 */
final class ReexecutionProgram {

    /** The number of threads that main starts. */
    static final int THREADS = 4;

    /**
     * What one execution of the program did. The program only calls its methods: an access to one
     * of its fields would be a step of the program.
     */
    @JmcIgnoreInstrumentation
    static final class Run {
        private final List<Thread> threads = new ArrayList<>();
        private final boolean[] bodyDone = new boolean[THREADS];
        private boolean mainDone;

        /** Records the threads, before main starts the first. */
        synchronized void created(List<? extends Thread> all) {
            threads.addAll(all);
        }

        /** Records that the body of the thread with this index has run to its end. */
        synchronized void bodyDone(int index) {
            bodyDone[index] = true;
        }

        /** Records that main has run to its end. */
        synchronized void mainDone() {
            mainDone = true;
        }

        /** Whether main has run to its end. */
        synchronized boolean isMainDone() {
            return mainDone;
        }

        /** The number of threads whose body has run to its end. */
        synchronized int bodiesDone() {
            int done = 0;
            for (boolean b : bodyDone) {
                done += b ? 1 : 0;
            }
            return done;
        }

        /** The number of threads that were started and whose body has not run to its end. */
        synchronized int unfinished() {
            int unfinished = 0;
            for (int i = 0; i < threads.size(); i++) {
                unfinished += threads.get(i).isAlive() && !bodyDone[i] ? 1 : 0;
            }
            return unfinished;
        }

        /** Waits at most the given time for all threads to end; returns how many have not. */
        int aliveAfter(long millis) {
            List<Thread> all;
            synchronized (this) {
                all = List.copyOf(threads);
            }
            long end = System.currentTimeMillis() + millis;
            int alive = 0;
            for (Thread t : all) {
                while (t.isAlive() && System.currentTimeMillis() < end) {
                    try {
                        Thread.sleep(1);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                alive += t.isAlive() ? 1 : 0;
            }
            return alive;
        }
    }

    private ReexecutionProgram() {}

    /**
     * Runs the program once.
     *
     * @param run where the execution is recorded
     */
    static void execute(Run run) {
        AtomicInteger x = new AtomicInteger(0);
        Thread[] threads = new Thread[THREADS];
        for (int i = 0; i < THREADS; i++) {
            int me = i;
            threads[i] =
                    new Thread(
                            () -> {
                                x.set(me + 1);
                                x.get();
                                run.bodyDone(me);
                            });
        }
        run.created(List.of(threads));
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            try {
                t.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
        run.mainDone();
    }
}
