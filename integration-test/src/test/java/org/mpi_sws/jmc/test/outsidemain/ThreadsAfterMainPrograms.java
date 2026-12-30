package org.mpi_sws.jmc.test.outsidemain;

import java.util.concurrent.Executors;
import java.util.concurrent.locks.ReentrantLock;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;

/** Programs whose main ends while other threads wait. */
final class ThreadsAfterMainPrograms {

    /** Set back before each execution. No program sets it while main runs. */
    private static int written = 0;

    private ThreadsAfterMainPrograms() {}

    /** A message without a content. */
    record Ready() implements MpMessage {}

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
                new Thread(() -> goesOn(never, locks)).start();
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
            case "goes on in a pool" -> {
                Executors.newFixedThreadPool(1).submit(() -> goesOn(never, locks));
                never.awaitReady(1);
            }
            case "goes on in a scheduled pool" -> {
                Executors.newScheduledThreadPool(1).submit(() -> goesOn(never, locks));
                never.awaitReady(1);
            }
            case "lock of main in a pool" -> {
                locks.lock(0);
                Executors.newFixedThreadPool(1).submit(task(never, () -> {}, () -> locks.lock(0)));
                never.awaitReady(1);
            }
            case "lock of a parked thread in a pool" -> {
                start(never, () -> locks.lock(0), () -> locks.unlock(0));
                never.awaitReady(1);
                Executors.newFixedThreadPool(1)
                        .submit(
                                task(
                                        never,
                                        () -> {},
                                        () -> {
                                            locks.lock(0);
                                            written = 1;
                                            locks.unlock(0);
                                        }));
                never.awaitReady(2);
            }
            case "ends after the check" -> {
                // Longer than the end of a check waits. Main looks again when the write of the check before is due.
                start(
                        never,
                        () -> {},
                        () -> {
                            PlainLocks.sleep(1500);
                            written = 1;
                        });
                never.awaitReady(1);
                PlainLocks.sleep(1000);
            }
            case "task waits for main" -> {
                ReentrantLock lock = new ReentrantLock();
                lock.lock();
                Executors.newFixedThreadPool(1)
                        .submit(
                                () -> {
                                    never.go = false;
                                    try {
                                        lock.lock();
                                    } finally {
                                        PlainLocks.sleep(50);
                                        written = 1;
                                    }
                                });
                never.go = false;
            }
            case "daemon writes late" -> {
                MpProcess.runMain(
                        () -> {
                            MpProcess.spawnDaemon(
                                    () -> {
                                        try {
                                            Channel.recv(CommunicationModel.ASYN);
                                        } finally {
                                            PlainLocks.sleep(50);
                                            written = 1;
                                        }
                                    });
                            MpProcess.spawn("other", () -> {}).await();
                            if (written != 0) {
                                throw new AssertionError("a process of an earlier execution has written");
                            }
                        });
                // The end of runMain ends the daemon: main must not look at its writes any more.
                return;
            }
            case "process of a failed check" -> {
                MpProcess.runMain(
                        () -> {
                            MpProcess.Handle other =
                                    MpProcess.spawn("other", () -> Channel.recv(CommunicationModel.ASYN));
                            MpProcess.spawn(
                                    "waits",
                                    () -> {
                                        try {
                                            Channel.send(CommunicationModel.ASYN, other.tid(), new Ready());
                                            Channel.recv(CommunicationModel.ASYN);
                                        } finally {
                                            PlainLocks.cleanUpBegins();
                                            PlainLocks.sleep(1500);
                                            try {
                                                written = 1;
                                            } finally {
                                                // JMC ends a process that is left over at the write, once it is done.
                                                PlainLocks.cleanUpEnds();
                                            }
                                        }
                                    });
                            other.await();
                            // Not awaiting the other process is the failure.
                        });
            }
            case "looks twice" ->
                // The write of the check before is due between the two looks.
                MpProcess.runMain(
                        () -> {
                            PlainLocks.mainBegins();
                            PlainLocks.sleep(1000);
                            if (written != 0) {
                                throw new AssertionError("a process of an earlier check has written");
                            }
                        });
            case "process ends late" -> {
                MpProcess.spawn(
                        "waits",
                        task(
                                never,
                                () -> {},
                                () -> {
                                    PlainLocks.sleep(50);
                                    written = 1;
                                }));
                never.awaitReady(1);
            }
            case "process goes on" -> {
                MpProcess.spawn("goes on", () -> goesOn(never, locks));
                never.awaitReady(1);
            }
            case "own number" -> {
                new OwnNumber(never).start();
                never.awaitReady(1);
            }
            case "computes" -> {
                start(never, () -> {}, locks::compute);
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
        new Thread(task(never, first, last)).start();
    }

    private static Runnable task(Never never, Runnable first, Runnable last) {
        return () -> {
            first.run();
            try {
                never.await();
            } finally {
                last.run();
            }
        };
    }

    /** The number is none of the JVM. */
    private static final class OwnNumber extends Thread {
        private final Never never;

        OwnNumber(Never never) {
            this.never = never;
        }

        @Override
        public long getId() {
            return 0;
        }

        @Override
        public void run() {
            try {
                never.await();
            } finally {
                PlainLocks.sleep(100);
                written = 1;
            }
        }
    }

    private static void goesOn(Never never, PlainLocks locks) {
        while (locks.goesOn()) {
            try {
                never.await();
            } catch (Throwable e) {
                // goes on
            }
        }
    }
}
