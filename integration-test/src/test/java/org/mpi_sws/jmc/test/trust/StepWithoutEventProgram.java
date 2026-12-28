package org.mpi_sws.jmc.test.trust;

import java.util.function.IntConsumer;

/**
 * Two threads that add to a number one after the other, and one more call, by main before it starts
 * them or by each of them. The call takes a scheduling step, but orders nothing.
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
        if (byMain) {
            call(call, monitor);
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
                                    call(call, monitor);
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

    private static void call(String call, Object monitor) {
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
            default -> throw new IllegalArgumentException(call);
        }
    }
}
