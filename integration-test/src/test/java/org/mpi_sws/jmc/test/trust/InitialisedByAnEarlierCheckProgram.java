package org.mpi_sws.jmc.test.trust;

import java.util.concurrent.locks.ReentrantLock;

/** Two threads add 1 under a lock that main makes before it uses a class with an initialiser. */
final class InitialisedByAnEarlierCheckProgram {

    /** One class per test: the JVM initialises a class once. */
    static final class ByFifo {
        static int number = Integer.parseInt("1");
    }

    static final class ByLifo {
        static int number = Integer.parseInt("1");
    }

    static final class ByRandom {
        static int number = Integer.parseInt("1");
    }

    /** The initialiser takes a lock. */
    static final class WithALock {
        static int number;

        static {
            ReentrantLock lock = new ReentrantLock();
            lock.lock();
            number = 1;
            lock.unlock();
        }
    }

    private int x;

    private InitialisedByAnEarlierCheckProgram() {}

    static int run(String use) {
        ReentrantLock lock = new ReentrantLock();
        int number =
                switch (use) {
                    case "FIFO" -> ByFifo.number;
                    case "LIFO" -> ByLifo.number;
                    case "RANDOM" -> ByRandom.number;
                    case "a lock" -> WithALock.number;
                    default -> throw new IllegalArgumentException(use);
                };
        InitialisedByAnEarlierCheckProgram p = new InitialisedByAnEarlierCheckProgram();
        Runnable add =
                () -> {
                    lock.lock();
                    p.x += number;
                    lock.unlock();
                };
        Thread first = new Thread(add);
        Thread second = new Thread(add);
        first.start();
        second.start();
        join(first);
        join(second);
        return p.x;
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
