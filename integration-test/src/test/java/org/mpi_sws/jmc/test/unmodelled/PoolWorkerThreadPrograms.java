package org.mpi_sws.jmc.test.unmodelled;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.function.Supplier;

/**
 * Programs that use a thread of a {@link ForkJoinPool} as a {@link Thread}. Each program is a class of
 * its own, because the JVM verifies a class as a whole. The pool is made by the caller.
 */
final class PoolWorkerThreadPrograms {

    private PoolWorkerThreadPrograms() {}

    /** A thread of the pool. */
    static final class Worker extends ForkJoinWorkerThread {
        Worker(ForkJoinPool pool) {
            super(pool);
        }
    }

    /**
     * Makes the threads of a pool, and passes each to a method that takes and returns a Thread, as the
     * factory of Scala's global pool does.
     */
    static final class WiringFactory implements ForkJoinPool.ForkJoinWorkerThreadFactory {
        @Override
        public ForkJoinWorkerThread newThread(ForkJoinPool pool) {
            ForkJoinWorkerThread thread = new Worker(pool);
            return wire(thread);
        }

        private static <T extends Thread> T wire(T thread) {
            thread.setDaemon(true);
            thread.setUncaughtExceptionHandler(null);
            thread.setName("wired-" + thread.getId());
            return thread;
        }
    }

    /** The thread is an argument, with a long after it. */
    static final class Argument {
        static void run(ForkJoinPool pool) {
            take(new Worker(pool), 7L);
        }

        private static void take(Thread thread, long number) {
            if (number != 7L) {
                throw new AssertionError("found " + number);
            }
        }
    }

    /** Two of the arguments are threads, with others before, between and after them. */
    static final class ArgumentsBetween {
        static void run(ForkJoinPool pool) {
            take("first", new Worker(pool), 7L, new Worker(pool), 0.5);
        }

        private static void take(
                String text, Thread one, long number, Thread two, double fraction) {
            if (one == two || number != 7L || fraction != 0.5) {
                throw new AssertionError(text);
            }
        }
    }

    /** A method of Thread is called on the thread. */
    static final class Receiver {
        static void run(ForkJoinPool pool) {
            Thread thread = new Worker(pool);
            thread.setDaemon(true);
        }
    }

    /** The agent replaces the call of join by other code than other calls. */
    static final class Joined {
        static void run(ForkJoinPool pool) throws InterruptedException {
            Thread thread = new Worker(pool);
            thread.start();
            thread.join();
            thread.join(5L);
        }
    }

    /** The thread is stored in a field of an object. */
    static final class InstanceField {
        private Thread kept;

        static void run(ForkJoinPool pool) {
            new InstanceField().kept = new Worker(pool);
        }
    }

    /** The thread is stored in a static field. */
    static final class StaticField {
        private static Thread kept;

        static void run(ForkJoinPool pool) {
            kept = new Worker(pool);
        }
    }

    /** A method that returns a Thread returns the thread. */
    static final class Returned {
        static void run(ForkJoinPool pool) {
            make(pool);
        }

        private static Thread make(ForkJoinPool pool) {
            return new Worker(pool);
        }
    }

    /** A lambda captures the thread. */
    static final class Captured {
        static void run(ForkJoinPool pool) {
            Thread thread = new Worker(pool);
            Runnable body = () -> thread.setName("captured");
            body.run();
        }
    }

    /** A method reference captures the thread. */
    static final class CapturedByReference {
        static void run(ForkJoinPool pool) {
            Thread thread = new Worker(pool);
            Supplier<String> name = thread::getName;
            name.get();
        }
    }

    /** The class of the thread passes {@code this} on as a Thread. */
    static final class PassesItself extends ForkJoinWorkerThread {
        PassesItself(ForkJoinPool pool) {
            super(pool);
        }

        static void run(ForkJoinPool pool) {
            new PassesItself(pool).pass();
        }

        private void pass() {
            Argument.take(this, 7L);
        }
    }

    /** One of two branches makes a thread that JMC controls. */
    static final class OneOfTwo {
        static void run(ForkJoinPool pool, boolean ofThePool) {
            Thread thread = ofThePool ? new Worker(pool) : new Thread(() -> {});
            thread.setDaemon(true);
        }
    }

    /**
     * The program names a thread of a pool and never makes one. It passes two threads that JMC
     * controls through the same calls, and they have to arrive where they belong.
     */
    static final class NeverMade {
        private Thread kept;

        static void run(ForkJoinPool pool, boolean ofThePool) throws InterruptedException {
            int[] ran = new int[2];
            Thread one = ofThePool ? new Worker(pool) : new Thread(() -> ran[0]++);
            Thread two = ofThePool ? new Worker(pool) : new Thread(() -> ran[1]++);
            NeverMade holder = new NeverMade();
            holder.kept = one;
            take(one, one, 7L, two, 0.5, two);
            if (holder.kept != one || same(pool, two, ofThePool) != two) {
                throw new AssertionError("another thread");
            }
            Runnable starts = () -> two.start();
            one.start();
            starts.run();
            one.join();
            two.join();
            if (ran[0] != 1 || ran[1] != 1) {
                throw new AssertionError("ran " + ran[0] + " and " + ran[1] + " times");
            }
        }

        private static void take(
                Object first, Thread one, long number, Thread two, double fraction, Object second) {
            if (one != first || two != second || number != 7L || fraction != 0.5) {
                throw new AssertionError("arguments in another order");
            }
        }

        private static Thread same(ForkJoinPool pool, Thread thread, boolean ofThePool) {
            return ofThePool ? new Worker(pool) : thread;
        }
    }

    /** The program names a thread of a pool, and passes another thread or null through the same call. */
    static final class Given {
        static void run(ForkJoinPool pool, boolean ofThePool, Object given) {
            Thread thread = ofThePool ? new Worker(pool) : (Thread) given;
            if (same(thread) != given) {
                throw new AssertionError("another thread");
            }
        }

        private static Object same(Thread thread) {
            return thread;
        }
    }

    /** The thread was made before the check. */
    static final class MadeBefore {
        static void run(ForkJoinWorkerThread made) {
            Thread thread = made;
            thread.setDaemon(true);
        }
    }
}
