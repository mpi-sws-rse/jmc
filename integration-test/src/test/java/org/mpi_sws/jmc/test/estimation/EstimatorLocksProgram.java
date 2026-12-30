package org.mpi_sws.jmc.test.estimation;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

/** Programs of two or three threads, with and without locks. Every field is written before it is read. */
final class EstimatorLocksProgram {

    private int x;
    private int y;
    private volatile int shared;

    private EstimatorLocksProgram() {}

    static void run(String program) {
        new EstimatorLocksProgram().start(program);
    }

    private void start(String program) {
        x = 0;
        y = 0;
        shared = 0;
        switch (program) {
            case "increment" -> together(() -> x = x + 1, () -> x = x + 1);
            case "store buffering" ->
                    together(
                            () -> {
                                x = 1;
                                seen(y);
                            },
                            () -> {
                                y = 1;
                                seen(x);
                            });
            case "volatile field" -> together(() -> shared = shared + 1, () -> shared = 5);
            case "three writers" -> together(() -> x = 1, () -> x = 2, () -> x = 3);
            case "ReentrantLock" -> {
                Lock lock = new ReentrantLock();
                Runnable body =
                        () -> {
                            lock.lock();
                            lock.unlock();
                        };
                together(body, body);
            }
            case "tryLock" -> {
                Lock lock = new ReentrantLock();
                Runnable body =
                        () -> {
                            if (lock.tryLock()) {
                                lock.unlock();
                            }
                        };
                together(body, body);
            }
            case "synchronized" -> {
                Runnable body =
                        () -> {
                            synchronized (this) {
                                x = x + 1;
                            }
                        };
                together(body, body);
            }
            case "AtomicInteger" -> {
                AtomicInteger number = new AtomicInteger();
                together(number::incrementAndGet, number::incrementAndGet);
            }
            case "AtomicReference" -> {
                AtomicReference<String> text = new AtomicReference<>("none");
                together(() -> text.set("one"), () -> text.set("two"));
            }
            case "ConcurrentHashMap" -> {
                ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
                together(() -> map.put(1, 1), () -> map.put(1, 2));
            }
            case "one thread" -> x = 1;
            case "a lock each" -> {
                Lock first = new ReentrantLock();
                Lock second = new ReentrantLock();
                together(
                        () -> {
                            first.lock();
                            first.unlock();
                        },
                        () -> {
                            second.lock();
                            second.unlock();
                        });
            }
            // Under LIFO both threads ask for the lock while it is held. The second one started writes y, and
            // the first one can then read y in the step in which it gets the lock.
            case "waits for a lock" -> {
                Lock lock = new ReentrantLock();
                together(
                        () -> {
                            lock.lock();
                            Thread reader =
                                    new Thread(
                                            () -> {
                                                lock.lock();
                                                seen(y);
                                                lock.unlock();
                                            });
                            Thread writer =
                                    new Thread(
                                            () -> {
                                                lock.lock();
                                                lock.unlock();
                                                y = 1;
                                            });
                            reader.start();
                            writer.start();
                            lock.unlock();
                        });
            }
            default -> throw new IllegalArgumentException(program);
        }
    }

    private static void seen(int value) {
        // The read is what counts.
    }

    private static void together(Runnable... bodies) {
        Thread[] threads = new Thread[bodies.length];
        for (int i = 0; i < bodies.length; i++) {
            threads[i] = new Thread(bodies[i]);
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            try {
                thread.join();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
