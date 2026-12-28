package org.mpi_sws.jmc.test.trust;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;

/** Two threads add 1 under a lock that main makes before it uses a class with an initialiser. */
final class InitialisedByAnEarlierCheckProgram {

    /**
     * The property that the test sets while it runs. Without it the initialisers do nothing that lasts:
     * they run at the start of every later check in this JVM, those of other tests included.
     */
    static final String ACTIVE = "jmc.test.initialisedByAnEarlierCheck";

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
            if (Boolean.getBoolean(ACTIVE)) {
                ReentrantLock lock = new ReentrantLock();
                lock.lock();
                number = 1;
                lock.unlock();
            }
        }
    }

    /** The initialiser keeps a lock. */
    static final class WithAHeldLock {
        static int number;
        static ReentrantLock lock = new ReentrantLock();

        static {
            if (Boolean.getBoolean(ACTIVE)) {
                lock.lock();
                number = 1;
            }
        }
    }

    /** The initialiser starts a thread. */
    static final class WithAThread {
        static int number = 1;
        static int written;

        static {
            if (Boolean.getBoolean(ACTIVE)) {
                new Thread(() -> written = 1).start();
            }
        }
    }

    /** The initialiser makes a pool that nobody shuts down. */
    static final class WithAPool {
        static int number = 1;
        static ExecutorService pool;

        static {
            if (Boolean.getBoolean(ACTIVE)) {
                pool = Executors.newFixedThreadPool(1);
                pool.submit(() -> {});
            }
        }
    }

    /** The initialiser fails. */
    static final class Failing {
        static int number = Integer.parseInt("no number");
    }

    /** For the replays. */
    static final class ForReplays {
        static int number = Integer.parseInt("1");
    }

    static final class Counter {
        static int value = 0;
    }

    private int x;
    private String order = "";

    private InitialisedByAnEarlierCheckProgram() {}

    static int run(String use) {
        ReentrantLock lock = new ReentrantLock();
        int number =
                switch (use) {
                    case "FIFO" -> ByFifo.number;
                    case "LIFO" -> ByLifo.number;
                    case "RANDOM" -> ByRandom.number;
                    case "a lock" -> WithALock.number;
                    case "a held lock" -> WithAHeldLock.number;
                    case "a thread" -> WithAThread.number;
                    case "a pool" -> WithAPool.number;
                    case "nothing" -> 1;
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

    /** The value that main reads before a thread adds 1. */
    static int counter() {
        int value = Counter.value;
        Thread thread = new Thread(() -> Counter.value++);
        thread.start();
        join(thread);
        return value;
    }

    static int useFailing(boolean inAThread) {
        if (inAThread) {
            Thread thread = new Thread(() -> useFailing(false));
            thread.start();
            join(thread);
            return 0;
        }
        return Failing.number;
    }

    /** The order in which two threads get a lock twice each. */
    static String order() {
        ReentrantLock lock = new ReentrantLock();
        int number = ForReplays.number;
        InitialisedByAnEarlierCheckProgram p = new InitialisedByAnEarlierCheckProgram();
        Thread first = new Thread(() -> p.append(lock, number));
        Thread second = new Thread(() -> p.append(lock, number + 1));
        first.start();
        second.start();
        join(first);
        join(second);
        return p.order;
    }

    private void append(ReentrantLock lock, int who) {
        for (int i = 0; i < 2; i++) {
            lock.lock();
            order = order + who;
            lock.unlock();
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
