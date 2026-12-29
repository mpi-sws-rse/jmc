package org.mpi_sws.jmc.test.trust;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.IntConsumer;

/**
 * Two threads that add to a number one after the other, and one more call, by main before it starts
 * them or by each of them. The call takes a scheduling step. Only a notification has an event in the
 * graph, and no thread waits for it here.
 */
final class StepWithoutEventProgram {

    private int x;

    private StepWithoutEventProgram() {}

    /**
     * Runs the program once.
     *
     * @param call the call
     * @param byMain whether main makes it, and not the threads
     * @param end gets what the first thread has read
     */
    static void run(String call, boolean byMain, IntConsumer end) {
        StepWithoutEventProgram p = new StepWithoutEventProgram();
        Object monitor = new Object();
        ExecutorService pool =
                switch (call.split(" ")[0]) {
                    case "pool" -> Executors.newFixedThreadPool(2);
                    case "scheduled" -> Executors.newScheduledThreadPool(2);
                    default -> null;
                };
        if (byMain) {
            call(call, monitor, pool);
        }
        int[] read = new int[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int me = i;
            threads[i] =
                    new Thread(
                            () -> {
                                synchronized (monitor) {
                                    read[me] = p.x;
                                    p.x = read[me] + 1;
                                }
                                if (!byMain) {
                                    call(call, monitor, pool);
                                }
                            });
            threads[i].start();
        }
        try {
            threads[0].join();
            threads[1].join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        end.accept(read[0]);
    }

    /**
     * Main notifies again and again, and nobody waits.
     *
     * @param times how often, or -1 for ever
     */
    static void notifies(int times) {
        Object monitor = new Object();
        synchronized (monitor) {
            for (int i = 0; i != times; i++) {
                monitor.notify();
            }
        }
    }

    /**
     * Two threads take a monitor. Main enters a monitor twice before it starts them, for ever if this
     * is not the first execution. The second time is no event.
     */
    static void entersForEverLater(boolean first) {
        Object monitor = new Object();
        synchronized (monitor) {
            boolean again;
            do {
                synchronized (monitor) {
                    again = !first;
                }
            } while (again);
        }
        run("none", true, read -> {});
    }

    /** As {@link #notifies}, by a thread that main waits for, and for ever. */
    static void aThreadNotifies() {
        Thread thread = new Thread(() -> notifies(-1));
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Main and a thread take two monitors in opposite orders. If main does not get its second one, it
     * notifies for ever in a {@code finally} block.
     */
    static void notifiesAfterADeadlock() {
        Object first = new Object();
        Object second = new Object();
        Thread thread =
                new Thread(
                        () -> {
                            synchronized (second) {
                                synchronized (first) {
                                    first.notify();
                                }
                            }
                        });
        synchronized (first) {
            boolean mine = false;
            try {
                // Main can be stopped in start() too, before it asks for its second monitor.
                thread.start();
                synchronized (second) {
                    mine = true;
                }
            } finally {
                while (!mine) {
                    first.notify();
                }
            }
        }
    }

    private static void call(String call, Object monitor, ExecutorService pool) {
        switch (call) {
            case "none" -> {}
            case "notify" -> {
                synchronized (monitor) {
                    monitor.notify();
                }
            }
            case "notifyAll" -> {
                synchronized (monitor) {
                    monitor.notifyAll();
                }
            }
            case "pool isTerminated", "scheduled isTerminated" -> pool.isTerminated();
            case "pool awaitTermination", "scheduled awaitTermination" -> {
                try {
                    // Without a shutdown before.
                    pool.awaitTermination(1, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
            default -> throw new IllegalArgumentException(call);
        }
    }
}
