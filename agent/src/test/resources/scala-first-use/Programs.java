package com.example;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import scala.concurrent.Await;
import scala.concurrent.ExecutionContext;
import scala.concurrent.ExecutionContext$;
import scala.concurrent.Future;
import scala.concurrent.Future$;
import scala.concurrent.impl.Promise$DefaultPromise;
import scala.concurrent.package$;

/** The programs of the test, each a class of its own. */
public final class Programs {

    static final class Shared {
        int x;
        int data;
        int seen = -1;
    }

    private static void check(int expected, Object found) {
        if (!Integer.valueOf(expected).equals(found)) {
            throw new AssertionError("expected " + expected + ", found " + found);
        }
    }

    private static void both(Runnable first, Runnable second) {
        Thread t1 = new Thread(first);
        Thread t2 = new Thread(second);
        t1.start();
        t2.start();
        try {
            t1.join();
            t2.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Right: pass. */
    public static final class AwaitCompleted implements Runnable {
        @Override
        public void run() {
            Promise$DefaultPromise<Integer> promise = new Promise$DefaultPromise<>();
            promise.trySuccess(7);
            check(7, Await.result(promise));
        }
    }

    /** Waits for ever. */
    public static final class AwaitUnfinished implements Runnable {
        @Override
        public void run() {
            Await.result(new Promise$DefaultPromise<Integer>());
        }
    }

    /** Waits for ever. */
    public static final class ReadyUnfinished implements Runnable {
        @Override
        public void run() {
            Await.ready(new Promise$DefaultPromise<Integer>());
        }
    }

    /**
     * Right: the data is written before the promise is completed, and read after it. JMC refuses the
     * wait if it comes first, so a refusal is the usual outcome.
     */
    public static final class AwaitOfAThread implements Runnable {
        @Override
        public void run() {
            Shared shared = new Shared();
            Promise$DefaultPromise<Integer> promise = new Promise$DefaultPromise<>();
            both(
                    () -> {
                        shared.data = 1;
                        promise.trySuccess(0);
                    },
                    () -> {
                        Await.result(promise);
                        shared.seen = shared.data;
                    });
            check(1, shared.seen);
        }
    }

    /** Wrong: either thread can be the first. */
    public static final class TwoWinners implements Runnable {
        @Override
        public void run() {
            Promise$DefaultPromise<Integer> promise = new Promise$DefaultPromise<>();
            both(() -> promise.trySuccess(1), () -> promise.trySuccess(2));
            check(1, Await.result(promise));
        }
    }

    /** Right: pass. */
    public static final class BlockingInMain implements Runnable {
        @Override
        public void run() {
            check(1, package$.MODULE$.blocking(() -> 1));
        }
    }

    /** Right: pass. Each thread has its own data. */
    public static final class BlockingInTwoThreads implements Runnable {
        @Override
        public void run() {
            Shared first = new Shared();
            Shared second = new Shared();
            both(() -> block(first), () -> block(second));
            check(2, first.x + second.x);
        }

        private static void block(Shared shared) {
            package$.MODULE$.blocking(
                    () -> {
                        shared.x = 1;
                        return shared;
                    });
        }
    }

    private static Future<Object> increment(Shared shared, ExecutionContext context) {
        return Future$.MODULE$.apply(
                () -> {
                    shared.x = shared.x + 1;
                    return shared;
                },
                context);
    }

    /**
     * Right: the second future is made after the first one is awaited. Usually refused, as {@link
     * AwaitOfAThread}.
     */
    public static final class FixedPoolSafe implements Runnable {
        @Override
        public void run() {
            Shared shared = new Shared();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            ExecutionContext context = ExecutionContext$.MODULE$.fromExecutor(pool);
            Await.result(increment(shared, context));
            Await.result(increment(shared, context));
            pool.shutdown();
            check(2, shared.x);
        }
    }

    /**
     * Wrong: an update can be lost. Usually refused, as {@link AwaitOfAThread}, so this shows that the
     * wait ends with a refusal by name, and not that the race is found.
     */
    public static final class FixedPoolRacy implements Runnable {
        @Override
        public void run() {
            Shared shared = new Shared();
            ExecutorService pool = Executors.newFixedThreadPool(2);
            ExecutionContext context = ExecutionContext$.MODULE$.fromExecutor(pool);
            Future<Object> first = increment(shared, context);
            Future<Object> second = increment(shared, context);
            Await.result(first);
            Await.result(second);
            pool.shutdown();
            check(2, shared.x);
        }
    }
}
