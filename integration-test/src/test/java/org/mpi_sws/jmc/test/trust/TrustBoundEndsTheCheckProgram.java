package org.mpi_sws.jmc.test.trust;

import org.mpi_sws.jmc.api.symbolic.SymbolicFormula;
import org.mpi_sws.jmc.api.symbolic.integer.ArithmeticFormula;
import org.mpi_sws.jmc.api.symbolic.integer.SymbolicInteger;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

import java.util.concurrent.locks.ReentrantLock;

/** Programs of two threads with few executions. */
final class TrustBoundEndsTheCheckProgram {

    private int x;
    private int y;

    private TrustBoundEndsTheCheckProgram() {}

    static void run(String program) {
        new TrustBoundEndsTheCheckProgram().start(program);
    }

    private void start(String program) {
        x = 0;
        y = 0;
        switch (program) {
            case "store buffering" ->
                    together(
                            () -> {
                                x = 1;
                                seen(y);
                            },
                            () -> {
                                y = 1;
                                seen(x);
                            });
            // Both writes come before both reads, so the graph in which each read sees 0 is left for the end.
            case "reads in other threads" ->
                    together(
                            () -> {
                                x = 1;
                                together(() -> seen(y));
                            },
                            () -> {
                                y = 1;
                                together(() -> seen(x));
                            });
            case "deadlock" -> {
                ReentrantLock a = new ReentrantLock();
                ReentrantLock b = new ReentrantLock();
                together(() -> both(a, b), () -> both(b, a));
            }
            case "assumption" ->
                    together(
                            () -> x = 1,
                            () -> JmcAssume.assume(x == 1));
            // As store buffering, with two results of each comparison: trust has a solver state per revisit.
            case "symbolic" ->
                    together(
                            () -> {
                                x = 1;
                                seen(y);
                                compare("a");
                            },
                            () -> {
                                y = 1;
                                seen(x);
                                compare("b");
                            });
            default -> throw new IllegalArgumentException(program);
        }
    }

    private static void both(ReentrantLock first, ReentrantLock second) {
        first.lock();
        second.lock();
        second.unlock();
        first.unlock();
    }

    private static void compare(String name) {
        new SymbolicFormula().evaluate(new ArithmeticFormula().gt(new SymbolicInteger(name), 5));
    }

    private static void seen(int value) {
        // The read is what counts.
    }

    private static void together(Runnable... bodies) {
        Thread[] threads = new Thread[bodies.length];
        for (int i = 0; i < bodies.length; i++) {
            threads[i] = new Thread(bodies[i]);
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
