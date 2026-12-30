package org.mpi_sws.jmc.test.outsidemain;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.WatchService;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Assertions;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Stands for a library that JMC does not see and that has threads of its own. */
@JmcIgnoreInstrumentation
final class LateLibrary {

    /** Far longer than a test: what waits for this time goes on only when the test ends it. */
    private static final long LONG_SECONDS = 600;

    private static volatile AutoCloseable open = () -> {};

    /** Opened when an execution of the program ends. */
    private static volatile CountDownLatch end = new CountDownLatch(1);

    /** When the last execution of the program ended, and when the library called; 0 if not. */
    private static volatile long ended;

    private static volatile long called;

    private LateLibrary() {}

    static void end() {
        ended = System.nanoTime();
        end.countDown();
    }

    static boolean hasCalledAfterTheEnd() {
        return called != 0 && called - ended > 0;
    }

    /** Ends what the last call has left. */
    static void close() throws Exception {
        open.close();
        open = () -> {};
    }

    static void use(String how, Runnable callback) {
        called = 0;
        try {
            switch (how) {
                case "calls soon" -> {
                    CountDownLatch execution = new CountDownLatch(1);
                    end = execution;
                    Thread t =
                            new Thread(
                                    () -> {
                                        awaitWithLimit(execution);
                                        // Main still has to end; the check then looks for up to a second.
                                        PlainLocks.sleep(100);
                                        called = System.nanoTime();
                                        callback.run();
                                    },
                                    "library");
                    t.start();
                    open = () -> {
                        execution.countDown();
                        t.join();
                    };
                }
                case "calls late" -> {
                    // Only a wait with a limit: a thread that waits without one is at rest.
                    CountDownLatch checked = new CountDownLatch(1);
                    Thread t =
                            new Thread(
                                    () -> {
                                        awaitWithLimit(checked);
                                        callback.run();
                                    },
                                    "library");
                    t.start();
                    open = () -> {
                        checked.countDown();
                        t.join();
                    };
                }
                case "timer" -> {
                    ScheduledExecutorService timer = Executors.newScheduledThreadPool(1);
                    open = timer::shutdownNow;
                    timer.schedule(callback, LONG_SECONDS, TimeUnit.SECONDS);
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
                case "waits for a process" -> process(false);
                case "waits for the collector" -> {
                    Thread t =
                            new Thread(
                                    () -> {
                                        try {
                                            new java.lang.ref.ReferenceQueue<>().remove();
                                        } catch (InterruptedException e) {
                                            // ends
                                        }
                                    },
                                    "library");
                    t.start();
                    open = () -> {
                        t.interrupt();
                        t.join();
                    };
                    PlainLocks.sleep(200);
                }
                case "virtual waits for a process" -> process(true);
                case "sleeps in a call of JUnit" -> {
                    Thread t =
                            new Thread(
                                    () -> Assertions.assertDoesNotThrow(LateLibrary::sleepUntilInterrupted), "library");
                    t.start();
                    open = () -> {
                        t.interrupt();
                        t.join();
                    };
                }
                case "hands its work over" -> {
                    AtomicBoolean ends = new AtomicBoolean();
                    handOver(ends);
                    open = () -> ends.set(true);
                }
                case "wake each other" -> {
                    Thread[] threads = new Thread[2];
                    AtomicBoolean ends = new AtomicBoolean();
                    for (int i = 0; i < 2; i++) {
                        int other = 1 - i;
                        threads[i] =
                                new Thread(
                                        () -> {
                                            while (!ends.get()) {
                                                LockSupport.unpark(threads[other]);
                                                LockSupport.park();
                                            }
                                            LockSupport.unpark(threads[other]);
                                        },
                                        "library");
                    }
                    threads[0].start();
                    threads[1].start();
                    open = () -> {
                        ends.set(true);
                        for (Thread t : threads) {
                            LockSupport.unpark(t);
                        }
                        threads[0].join();
                        threads[1].join();
                    };
                }
                case "action for the end of a process that is no child" -> {
                    ProcessHandle process = grandchild();
                    CompletableFuture<Void> action = process.onExit().thenRun(callback);
                    // The next check must not meet the action.
                    open = () -> {
                        end(process);
                        action.handle((result, failure) -> null).join();
                    };
                }
                case "waits for the action of a process that is no child" -> {
                    ProcessHandle process = grandchild();
                    Thread t = new Thread(() -> process.onExit().join(), "library");
                    t.start();
                    open = () -> {
                        end(process);
                        t.join();
                    };
                    PlainLocks.sleep(200);
                }
                case "waits for a file" -> {
                    WatchService files = FileSystems.getDefault().newWatchService();
                    Thread t =
                            new Thread(
                                    () -> {
                                        try {
                                            files.take();
                                        } catch (InterruptedException | ClosedWatchServiceException e) {
                                            // ends
                                        }
                                    },
                                    "library");
                    t.start();
                    open = () -> {
                        files.close();
                        t.join();
                    };
                    PlainLocks.sleep(200);
                }
                case "a process lives" -> {
                    Process process = new ProcessBuilder("sleep", "60").start();
                    open = () -> process.destroyForcibly().waitFor();
                }
                case "goes on after the time limit of JUnit" -> {
                    CountDownLatch ended = new CountDownLatch(1);
                    AtomicBoolean ends = new AtomicBoolean();
                    Assertions.assertThrows(
                            AssertionError.class,
                            () ->
                                    Assertions.assertTimeoutPreemptively(
                                            Duration.ofMillis(100),
                                            () -> {
                                                // JUnit interrupts it, and it goes on.
                                                while (!ends.get()) {
                                                    LockSupport.parkNanos(1_000_000);
                                                }
                                                ended.countDown();
                                            }));
                    open = () -> {
                        ends.set(true);
                        ended.await();
                    };
                }
                case "a finalizer runs" -> {
                    CountDownLatch runs = new CountDownLatch(1);
                    CountDownLatch ends = new CountDownLatch(1);
                    dropFinalizable(runs, ends);
                    while (!runs.await(100, TimeUnit.MILLISECONDS)) {
                        System.gc();
                    }
                    open = ends::countDown;
                }
                case "timer of Surefire" -> {
                    ScheduledExecutorService timer =
                            Executors.newScheduledThreadPool(1, r -> new Thread(r, "surefire-forkedjvm-ping-30s"));
                    open = timer::shutdownNow;
                    timer.scheduleWithFixedDelay(() -> {}, 0, 30, TimeUnit.SECONDS);
                    PlainLocks.sleep(200);
                }
                case "virtual accepts" -> {
                    ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                    virtual(() -> accept(server));
                    open = server::close;
                    PlainLocks.sleep(200);
                }
                case "virtual with a line break in its name" -> {
                    CountDownLatch never = new CountDownLatch(1);
                    virtual(
                            () -> {
                                Thread.currentThread().setName("a\nb");
                                awaitQuietly(never);
                            });
                    open = never::countDown;
                    PlainLocks.sleep(200);
                }
                case "virtual sleeps" -> {
                    Thread t = virtual(LateLibrary::sleepUntilInterrupted);
                    open = () -> {
                        t.interrupt();
                        t.join();
                    };
                }
                case "virtual has waited with a time limit" -> {
                    LinkedBlockingQueue<Integer> queue = new LinkedBlockingQueue<>();
                    CountDownLatch ended = new CountDownLatch(1);
                    virtual(
                            () -> {
                                try {
                                    queue.poll(30, TimeUnit.SECONDS);
                                } catch (InterruptedException e) {
                                    // ends
                                }
                                ended.countDown();
                            });
                    PlainLocks.sleep(200);
                    queue.add(1);
                    ended.await();
                }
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

    /** A process that a process of this JVM has started and left. */
    private static ProcessHandle grandchild() throws Exception {
        Process shell = new ProcessBuilder("sh", "-c", "sleep 60 > /dev/null 2>&1 & echo $!").start();
        String pid = new String(shell.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII);
        shell.waitFor();
        return ProcessHandle.of(Long.parseLong(pid.trim())).orElseThrow();
    }

    private static void end(ProcessHandle process) throws Exception {
        process.destroyForcibly();
        process.onExit().get();
    }

    private static void dropFinalizable(CountDownLatch runs, CountDownLatch ends) {
        new Finalizable(runs, ends);
    }

    @SuppressWarnings({"deprecation", "removal"})
    private static final class Finalizable {
        private final CountDownLatch runs;
        private final CountDownLatch ends;

        private Finalizable(CountDownLatch runs, CountDownLatch ends) {
            this.runs = runs;
            this.ends = ends;
        }

        @Override
        protected void finalize() {
            runs.countDown();
            awaitQuietly(ends);
        }
    }

    private static void process(boolean virtual) throws Exception {
        Process process = new ProcessBuilder("sleep", "" + LONG_SECONDS).start();
        open = () -> process.destroyForcibly().waitFor();
        Runnable body =
                () -> {
                    try {
                        process.waitFor();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                };
        Thread t = virtual ? virtual(body) : new Thread(body, "library");
        if (!virtual) {
            t.start();
        }
        open = () -> {
            process.destroyForcibly().waitFor();
            t.join();
        };
        PlainLocks.sleep(200);
    }

    /** Each thread starts the next one and ends. */
    private static void handOver(AtomicBoolean ends) {
        if (!ends.get()) {
            new Thread(() -> handOver(ends), "library").start();
        }
    }

    private static synchronized boolean isSet(boolean[] flag) {
        return flag[0];
    }

    private static synchronized void set(boolean[] flag) {
        flag[0] = true;
    }

    /** Java 17 has no virtual threads. */
    private static Thread virtual(Runnable body) throws ReflectiveOperationException {
        Thread t = (Thread) Thread.class.getMethod("startVirtualThread", Runnable.class).invoke(null, body);
        open = () -> t.join(10_000);
        return t;
    }

    private static void sleepUntilInterrupted() {
        try {
            TimeUnit.SECONDS.sleep(LONG_SECONDS);
        } catch (InterruptedException e) {
            // ends
        }
    }

    private static void awaitWithLimit(CountDownLatch latch) {
        try {
            latch.await(LONG_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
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
