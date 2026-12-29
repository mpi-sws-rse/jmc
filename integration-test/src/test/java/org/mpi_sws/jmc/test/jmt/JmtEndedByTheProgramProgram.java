package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.runtime.HaltCheckerException;

/** The programs of {@link JmtEndedByTheProgramTest} (instrumented). */
public class JmtEndedByTheProgramProgram {

    private int x;

    /** The main thread ends the check at once. */
    public void endsAtOnce(HaltCheckerException halt) {
        throw halt;
    }

    /** The main thread ends the check after a thread it has started and joined. */
    public void endsAfterAJoinedThread(HaltCheckerException halt) {
        Thread t = new Thread(() -> x = 1);
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        throw halt;
    }

    /** The main thread ends the check while a thread it has started is not joined. */
    public void endsWithoutJoining(HaltCheckerException halt) {
        Thread t = new Thread(() -> x = 1);
        t.start();
        throw halt;
    }

    /** A thread fails an assertion; the main thread joins it and ends the check. */
    public void endsAfterAThreadHasFailed(HaltCheckerException halt) {
        Thread t =
                new Thread(
                        () -> {
                            throw new AssertionError("of the thread");
                        });
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        throw halt;
    }

    private volatile int v;

    /**
     * Two executions: the read of the volatile field gives 0 or 1. The main thread ends the
     * check in the one that reads 1.
     */
    public void endsWhenItReadsOne() {
        Thread t = new Thread(() -> v = 1);
        t.start();
        int a = v;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (a == 1) {
            throw HaltCheckerException.ok();
        }
    }

    /**
     * The main thread waits without end, which is a deadlock, and throws the halt from the
     * {@code finally} block it passes when it is stopped.
     */
    public void endsInFinally() {
        Object m = new Object();
        try {
            synchronized (m) {
                try {
                    m.wait();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        } finally {
            throw HaltCheckerException.ok();
        }
    }

    private int y;

    private int seen;

    private volatile int w;

    /**
     * The thread {@code t} fails if it reads 1 from the plain field, which it can only by a read
     * of the later write of the main thread; the main thread ends the check exactly then, while
     * the thread {@code u} has not finished. In the runs before, in which {@code t} reads 0,
     * the main thread joins {@code u}.
     */
    public void endsWhenAThreadHasReadALaterWrite(int accesses) {
        Thread t =
                new Thread(
                        () -> {
                            int a = y;
                            seen = a;
                            if (a != 0) {
                                throw new AssertionError("read " + a + " in the thread");
                            }
                        });
        Thread u =
                new Thread(
                        () -> {
                            for (int i = 0; i < accesses; i++) {
                                w = i;
                            }
                        });
        t.start();
        u.start();
        y = 1;
        try {
            t.join();
            if (seen == 1) {
                throw HaltCheckerException.ok();
            }
            u.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * A thread fails an assertion and is joined; the main thread ends the check while another
     * thread has not finished. No read of the program reads a write that does not happen
     * before it.
     */
    public void endsAfterAThreadHasFailedWhileAnotherRuns(HaltCheckerException halt) {
        Thread t =
                new Thread(
                        () -> {
                            throw new AssertionError("of the thread");
                        });
        Thread u =
                new Thread(
                        () -> {
                            for (int i = 0; i < 10; i++) {
                                w = i;
                            }
                        });
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        u.start();
        throw halt;
    }

    /** No end by the program: two executions. */
    public void endsNormally() {
        Thread t = new Thread(() -> x = 1);
        t.start();
        int a = x;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (a != 0 && a != 1) {
            throw new AssertionError("read " + a);
        }
    }
}
