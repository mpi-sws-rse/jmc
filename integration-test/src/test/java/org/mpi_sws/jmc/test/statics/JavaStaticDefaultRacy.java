package org.mpi_sws.jmc.test.statics;

/**
 * A value in static fields, computed at its first use, with a flag that is tested before and inside
 * the monitor. The first thread can compute the value before the second one writes the source.
 *
 * <p>The flag has no initialiser, so the static initialiser of the class does not write it: it has
 * the default value of its type at the start of an execution.
 *
 * <p>The static state survives from one execution to the next unless JMC initialises it again. A
 * failure whose message begins with {@code start:} means that it survived.
 */
public class JavaStaticDefaultRacy {

    int a = -1;
    int b = -1;

    static class Holder {
        static final Object LOCK = new Object();
        static int src = 0;
        static volatile boolean computed;
        static int value;

        static int v() {
            return computed ? value : compute();
        }

        static int compute() {
            synchronized (LOCK) {
                if (!computed) {
                    value = src;
                    computed = true;
                }
            }
            return value;
        }
    }

    /** Runs the program once. */
    public void run() throws InterruptedException {
        if (Holder.src != 0) {
            throw new AssertionError("start: expected 0, found " + Holder.src);
        }
        Thread t1 = new Thread(() -> { a = Holder.v(); });
        Thread t2 = new Thread(() -> { Holder.src = 1; b = Holder.v(); });
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        if (a != 1 || b != 1) {
            throw new AssertionError("expected 1 and 1, found " + a + " and " + b);
        }
    }
}
