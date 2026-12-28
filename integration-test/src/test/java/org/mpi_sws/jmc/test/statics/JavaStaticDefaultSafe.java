package org.mpi_sws.jmc.test.statics;

/**
 * A value in static fields, computed at its first use, with a flag that is tested before and inside
 * the monitor. Whichever thread computes the value, it is computed once.
 *
 * <p>The flag has no initialiser, so the static initialiser of the class does not write it: it has
 * the default value of its type at the start of an execution.
 *
 * <p>The static state survives from one execution to the next unless JMC initialises it again. A
 * failure whose message begins with {@code start:} means that it survived.
 */
public class JavaStaticDefaultSafe {

    int a = -1;
    int b = -1;

    static class Holder {
        static final Object LOCK = new Object();
        static int inits = 0;
        static volatile boolean computed;
        static int value;

        static int v() {
            return computed ? value : compute();
        }

        static int compute() {
            synchronized (LOCK) {
                if (!computed) {
                    inits = inits + 1;
                    value = 7;
                    computed = true;
                }
            }
            return value;
        }
    }

    /** Runs the program once. */
    public void run() throws InterruptedException {
        if (Holder.inits != 0) {
            throw new AssertionError("start: expected 0, found " + Holder.inits);
        }
        Thread t1 = new Thread(() -> { a = Holder.v(); });
        Thread t2 = new Thread(() -> { b = Holder.v(); });
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        if (a != 7 || b != 7 || Holder.inits != 1) {
            throw new AssertionError("computed " + Holder.inits
                    + " times; found " + a + " and " + b);
        }
    }
}
