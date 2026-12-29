package org.mpi_sws.jmc.test.outsidemain;

/** Programs whose main ends while other threads wait. */
final class ThreadsAfterMainPrograms {

    /** Set back before each execution. No program sets it while main runs. */
    private static int written = 0;

    private ThreadsAfterMainPrograms() {}

    /** What a thread waits for. Nobody sets it. */
    private static final class Never {
        boolean go;
        int ready;

        synchronized void await() {
            ready++;
            notifyAll();
            while (!go) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        synchronized void awaitReady(int threads) {
            while (ready < threads) {
                try {
                    wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }

    static void run(String how) {
        if (written != 0) {
            throw new AssertionError("a thread of an earlier execution has written");
        }
        PlainLocks locks = new PlainLocks();
        Never never = new Never();
        switch (how) {
            case "writes" -> {
                start(never, () -> {}, () -> written = 1);
                start(never, () -> {}, () -> written = 1);
                never.awaitReady(2);
            }
            case "ends late" -> {
                start(
                        never,
                        () -> {},
                        () -> {
                            PlainLocks.sleep(50);
                            written = 1;
                        });
                never.awaitReady(1);
            }
            case "gives the lock back late" -> {
                start(
                        never,
                        () -> locks.lock(0),
                        () -> {
                            PlainLocks.sleep(100);
                            locks.unlock(0);
                        });
                never.awaitReady(1);
                start(
                        never,
                        () -> {},
                        () -> {
                            locks.lock(0);
                            written = 1;
                        });
                never.awaitReady(2);
            }
            case "goes on" -> {
                new Thread(() -> goesOn(never)).start();
                never.awaitReady(1);
            }
            case "lock of main" -> {
                locks.lock(0);
                start(never, () -> {}, () -> locks.lock(0));
                never.awaitReady(1);
            }
            case "circle" -> {
                start(never, () -> locks.lock(0), () -> locks.lock(1));
                never.awaitReady(1);
                start(never, () -> locks.lock(1), () -> locks.lock(0));
                never.awaitReady(2);
            }
            case "computes" -> {
                start(never, () -> {}, PlainLocks::compute);
                never.awaitReady(1);
            }
            case "waits" -> {
                start(never, () -> {}, locks::waitForNobody);
                never.awaitReady(1);
            }
            default -> throw new IllegalArgumentException(how);
        }
        if (written != 0) {
            throw new AssertionError("a thread of an earlier execution has written");
        }
    }

    private static void start(Never never, Runnable first, Runnable last) {
        new Thread(
                        () -> {
                            first.run();
                            try {
                                never.await();
                            } finally {
                                last.run();
                            }
                        })
                .start();
    }

    private static void goesOn(Never never) {
        while (true) {
            try {
                never.await();
            } catch (Throwable e) {
                // goes on
            }
        }
    }
}
