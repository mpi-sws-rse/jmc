package org.mpi_sws.jmc.test.outsidemain;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Stands for a library that JMC does not see and that has threads of its own. */
@JmcIgnoreInstrumentation
final class LateLibrary {

    private static volatile AutoCloseable open = () -> {};

    private LateLibrary() {}

    /** Ends what the last call has left. */
    static void close() throws Exception {
        open.close();
        open = () -> {};
    }

    static void use(String how, Runnable callback) {
        try {
            switch (how) {
                case "calls soon" -> thread(300, callback);
                case "calls late" -> thread(3000, callback);
                case "timer" -> {
                    ScheduledExecutorService timer = Executors.newScheduledThreadPool(1);
                    open = timer::shutdownNow;
                    timer.schedule(callback, 3, TimeUnit.SECONDS);
                }
                case "idle worker" -> idle(Executors.newFixedThreadPool(1));
                case "idle worker with a limit" ->
                    idle(new ThreadPoolExecutor(0, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>()));
                case "common pool" -> ForkJoinPool.commonPool().submit(() -> {}).get();
                case "waits" -> {
                    CountDownLatch never = new CountDownLatch(1);
                    Thread t = new Thread(() -> awaitQuietly(never), "library");
                    t.start();
                    open = () -> {
                        never.countDown();
                        t.join();
                    };
                }
                case "server" -> {
                    ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                    Thread t = new Thread(() -> accept(server), "library");
                    t.start();
                    open = () -> {
                        server.close();
                        t.join();
                    };
                    PlainLocks.sleep(200);
                }
                case "virtual sleeps" -> virtual(() -> PlainLocks.sleep(3000));
                case "virtual computes" -> {
                    boolean[] ends = new boolean[1];
                    virtual(
                            () -> {
                                while (!isSet(ends)) {
                                    Thread.onSpinWait();
                                }
                            });
                    open = () -> set(ends);
                }
                case "virtual waits" -> {
                    CountDownLatch never = new CountDownLatch(1);
                    virtual(() -> awaitQuietly(never));
                    open = never::countDown;
                    PlainLocks.sleep(200);
                }
                default -> throw new IllegalArgumentException(how);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static synchronized boolean isSet(boolean[] flag) {
        return flag[0];
    }

    private static synchronized void set(boolean[] flag) {
        flag[0] = true;
    }

    /** Java 17 has no virtual threads. */
    private static void virtual(Runnable body) throws ReflectiveOperationException {
        Thread t = (Thread) Thread.class.getMethod("startVirtualThread", Runnable.class).invoke(null, body);
        open = () -> t.join(10_000);
    }

    private static void thread(long millis, Runnable callback) {
        Thread t =
                new Thread(
                        () -> {
                            PlainLocks.sleep(millis);
                            callback.run();
                        },
                        "library");
        t.start();
        open = () -> t.join(10_000);
    }

    private static void idle(ExecutorService pool) throws Exception {
        open = pool::shutdownNow;
        pool.submit(() -> {}).get();
    }

    private static void accept(ServerSocket server) {
        try {
            server.accept();
        } catch (java.io.IOException e) {
            // closed
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
