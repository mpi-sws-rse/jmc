package org.mpi_sws.jmc.test.statics;

/**
 * Two threads race for the first use of a class with a static initialiser. The first thread can
 * initialise the class before the second one writes x.
 *
 * <p>The static state survives from one execution to the next unless JMC initialises it again. A
 * failure whose message begins with {@code start:} means that it survived; it is not the violation
 * of the program.
 */
public class JavaStaticInitRaceRacy {

    int a = -1;
    int b = -1;

    static class Source {
        static int x = 0;
    }

    static class Snapshot {
        static final int VALUE = Source.x;
    }

    /** Runs the program once. */
    public void run() throws InterruptedException {
        if (Source.x != 0) {
            throw new AssertionError("start: expected 0, found " + Source.x);
        }
        Thread t1 = new Thread(() -> { a = Snapshot.VALUE; });
        Thread t2 = new Thread(() -> { Source.x = 1; b = Snapshot.VALUE; });
        t1.start();
        t2.start();
        t1.join();
        t2.join();
        if (a != 1 || b != 1) {
            throw new AssertionError("expected 1 and 1, found " + a + " and " + b);
        }
    }
}
