package org.mpi_sws.jmc.test.statics;

/**
 * Two threads race for the first use of a class with a static initialiser. Whichever thread
 * initialises the class, it is initialised once.
 *
 * <p>The static state survives from one execution to the next unless JMC initialises it again. A
 * failure whose message begins with {@code start:} means that it survived.
 */
public class JavaStaticInitRaceSafe {

    int a = -1;
    int b = -1;

    static class Count {
        static int n = 0;
    }

    static class Once {
        static final int TOKEN;

        static {
            Count.n = Count.n + 1;
            TOKEN = Count.n;
        }
    }

    /** Runs the program once. */
    public void run() throws InterruptedException {
        if (Count.n != 0) {
            throw new AssertionError("start: expected 0, found " + Count.n);
        }
        Thread t1 = new Thread(() -> { a = Once.TOKEN; });
        Thread t2 = new Thread(() -> { b = Once.TOKEN; });
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        if (a != 1 || b != 1 || Count.n != 1) {
            throw new AssertionError("initialised " + Count.n + " times; found " + a + " and " + b);
        }
    }
}
