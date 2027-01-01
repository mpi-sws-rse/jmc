package org.mpi_sws.jmc.test.jmt;

/** The programs of {@link JmtAfterEndTest} (instrumented). */
public class JmtAfterEndProgram {

    /** Written only inside a {@code finally} block; no initializer. */
    static int s;

    /**
     * Written by the first run of {@link #staticReadInsideTry()}; no initializer. Each program
     * has its own static field, since the fields keep their values for the tests that follow
     * in the same JVM.
     */
    static int s2;

    /** Written by {@link #hiddenFailure}; no initializer. */
    static int s3;

    /** As {@link #s3}, for the other value of the read. */
    static int s4;

    /** Written only by {@link #staticWriteInFinallyOfAnotherThread}; no initializer. */
    static int s5;

    /** Written only by the static initializer of {@link WritesOnce}; no initializer. */
    static int s6;

    /** Its first use is in clean-up code. */
    static class WritesOnce {
        static int n = 1;

        static {
            if (JmtAfterEndTest.isFirstRunOfTheInitializer()) {
                s6 = 1;
            }
        }
    }

    private volatile int v;

    private static void waitWithoutEnd() {
        Object m = new Object();
        synchronized (m) {
            try {
                m.wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }

    /**
     * Two executions (the read of {@code v} gives 0 or 1), each ending at the wait. The {@code
     * finally} block, entered only when the main thread is stopped, writes the static field;
     * the next run reads the field.
     */
    public void staticWriteInFinally() {
        Thread t = new Thread(() -> v = 1);
        t.start();
        int a = v;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (s != 0) {
            throw new AssertionError("read " + s + " from the static field, after reading " + a);
        }
        try {
            waitWithoutEnd();
        } finally {
            s = 1;
        }
    }

    /** As {@link #staticWriteInFinally()}, but the static initializer of a class writes the field there. */
    public void staticWriteOfALateInitializer() {
        Thread t = new Thread(() -> v = 1);
        t.start();
        int a = v;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (s6 != 0) {
            throw new AssertionError("read " + s6 + " from the static field, after reading " + a);
        }
        try {
            waitWithoutEnd();
        } finally {
            WritesOnce.n++;
        }
    }

    /**
     * As {@link #staticWriteInFinally()}, but a second thread reads the static field, waits
     * without end and writes the field in its {@code finally} block, which it enters only
     * when it is stopped. The main thread waits for it.
     */
    public void staticWriteInFinallyOfAnotherThread() {
        Thread t = new Thread(() -> v = 1);
        Thread u =
                new Thread(
                        () -> {
                            if (s5 != 0) {
                                throw new AssertionError(
                                        "read " + s5 + " from the static field in the thread");
                            }
                            try {
                                waitWithoutEnd();
                            } finally {
                                s5 = 1;
                            }
                        });
        t.start();
        int a = v;
        try {
            t.join();
            u.start();
            u.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * The second thread fails in every execution in which main has read {@code failsAt}. In the
     * other executions it waits without end and writes the static field when it is stopped. If
     * that value is taken for the initial one of the next run, the failure is not found.
     */
    public void hiddenFailure(int failsAt) {
        Thread t = new Thread(() -> v = 1);
        t.start();
        int a = v;
        Thread u =
                new Thread(
                        () -> {
                            if (a == failsAt && (failsAt == 0 ? s3 : s4) == 0) {
                                throw new AssertionError("fails at " + a);
                            }
                            try {
                                waitWithoutEnd();
                            } finally {
                                if (failsAt == 0) {
                                    s3 = 1;
                                } else {
                                    s4 = 1;
                                }
                            }
                        });
        try {
            t.join();
            u.start();
            u.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Two executions, as above, each ending normally. The first run writes the static field;
     * the second run cannot tell its initial value and is stopped at the read, inside a {@code
     * try} whose {@code finally} block then fails an assertion that fails in no execution.
     */
    public void staticReadInsideTry() {
        Thread t = new Thread(() -> v = 1);
        t.start();
        int a = v;
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (a != 0 && a != 1) {
            throw new AssertionError("read " + a);
        }
        boolean done = false;
        try {
            if (s2 == 0) {
                s2 = 1;
            }
            done = true;
        } finally {
            if (!done) {
                throw new AssertionError("unfinished");
            }
        }
    }

    /** The main thread waits without end; the {@code finally} block fails an assertion. */
    public void waitThenFailInFinally() {
        try {
            waitWithoutEnd();
        } finally {
            throw new AssertionError("reported from finally");
        }
    }

    /**
     * The main thread holds a monitor and joins a thread that waits for the monitor: neither
     * can go on, and the other thread has not finished. The {@code finally} block fails an
     * assertion. It is outside the synchronized block: the stopped main thread is stopped again
     * at the exit of that block, and the assertion failure is what leaves the method.
     */
    public void joinWaiterForOwnMonitorThenFailInFinally() {
        Object m = new Object();
        Thread t =
                new Thread(
                        () -> {
                            synchronized (m) {
                                v = 1;
                            }
                        });
        try {
            synchronized (m) {
                t.start();
                try {
                    t.join();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        } finally {
            throw new AssertionError("reported from finally");
        }
    }
}
