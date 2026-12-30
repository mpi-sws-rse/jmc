package org.mpi_sws.jmc.test.outsidemain;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Stands for a library that JMC does not see: it calls back on a thread of its own, after some time. */
@JmcIgnoreInstrumentation
final class LateLibrary {

    private static volatile Thread last;
    private static volatile long returnedAt;

    private LateLibrary() {}

    static void callLater(long millis, Runnable callback) {
        Thread t =
                new Thread(
                        () -> {
                            PlainLocks.sleep(millis);
                            callback.run();
                        },
                        "library");
        t.setDaemon(true);
        last = t;
        returnedAt = 0;
        t.start();
    }

    static void returned() {
        returnedAt = System.nanoTime();
    }

    static long returnedAt() {
        return returnedAt;
    }

    static boolean lives() {
        return last.isAlive();
    }

    static void join() throws InterruptedException {
        last.join(10_000);
    }
}
