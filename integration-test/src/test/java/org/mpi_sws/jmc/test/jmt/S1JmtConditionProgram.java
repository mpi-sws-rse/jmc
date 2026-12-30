package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

/** The programs of {@link S1JmtConditionTest} (instrumented). */
public class S1JmtConditionProgram {

    static final String CERTAIN = "the failure of the other order";
    static final String AFTER = "the failure after the refusal";

    private volatile int v;
    private int c;

    /** Asks for a symbolic condition, which the strategy refuses, and catches the exception. */
    private static void caught() {
        try {
            Symbolic.eval(SymInt.variable("x").lt(0));
        } catch (RuntimeException e) {
            return;
        }
        throw new IllegalStateException("the strategy answered the symbolic condition");
    }

    private static void joined(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A thread other than the main thread catches the refusal and goes on. */
    public void inAnotherThread() {
        Thread t =
                new Thread(
                        () -> {
                            caught();
                            v = 2;
                        });
        t.start();
        joined(t);
    }

    /** The main thread catches the refusal and fails, while another thread has not finished. */
    public void thenMainFails() {
        Thread t =
                new Thread(
                        () -> {
                            int a = v;
                            v = a + 1;
                        });
        t.start();
        caught();
        throw new AssertionError(AFTER);
    }

    /** Runs the body; if it is stopped, its clean-up code asks for a condition. */
    private static void asking(Runnable body) {
        try {
            body.run();
        } catch (Throwable stop) {
            if (S1JmtConditionTest.asks()) {
                caught();
            }
            throw stop;
        }
    }

    /** A thread is stopped by a failed assume, and its clean-up code asks for a condition. */
    public void afterAFailedAssume() {
        Thread t = new Thread(() -> asking(() -> JmcAssume.assume(false)));
        t.start();
        joined(t);
    }

    /** Two threads take two monitors in opposite orders; the clean-up code asks for a condition. */
    public void afterADeadlock() {
        Object a = new Object();
        Object b = new Object();
        Thread t = new Thread(() -> asking(() -> both(b, a)));
        t.start();
        asking(() -> both(a, b));
        joined(t);
    }

    private void both(Object first, Object second) {
        synchronized (first) {
            synchronized (second) {
                c = 1;
            }
        }
    }

    /** A thread does not end, so that the bound of the events is passed. */
    public void afterTheEventBound() {
        Thread t =
                new Thread(
                        () ->
                                asking(
                                        () -> {
                                            while (true) {
                                                v = 1;
                                            }
                                        }));
        t.start();
        asking(() -> joined(t));
    }

    /**
     * Two threads lock a monitor, in either order; every read reads a write that happens before
     * it. In one order the main thread fails, in the other one it asks for a symbolic condition.
     *
     * @param failing what the main thread reads in the order in which it fails
     */
    public void inOneOrderOnly(int failing) {
        Object monitor = new Object();
        Thread t =
                new Thread(
                        () -> {
                            synchronized (monitor) {
                                c = 1;
                            }
                        });
        t.start();
        int a;
        synchronized (monitor) {
            a = c;
        }
        joined(t);
        if (a == failing) {
            throw new AssertionError(CERTAIN);
        }
        caught();
    }
}
