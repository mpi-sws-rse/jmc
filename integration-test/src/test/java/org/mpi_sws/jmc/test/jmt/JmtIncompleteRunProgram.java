package org.mpi_sws.jmc.test.jmt;

/** Programs of {@link JmtIncompleteRunTest}. */
public class JmtIncompleteRunProgram {

    int y;
    volatile int v;
    volatile int w;
    volatile int u;
    volatile int z;
    volatile int flag;
    volatile int c;
    Thread first;
    Thread second;

    /**
     * The main thread fails if it reads 1 from {@code y} and 2 from {@code w}. No execution has
     * both: the other thread writes {@code y} only if it reads 0 from {@code v}, and then it
     * writes 1 to {@code w}. The main thread tests the values before it joins the other thread,
     * which then still stands before its write of {@code u}.
     */
    public void failsInNoExecution() {
        Thread t =
                new Thread(
                        () -> {
                            int a = v;
                            if (a == 0) {
                                y = 1;
                            }
                            w = a + 1;
                            u = 1;
                        });
        t.start();
        int r = y;
        v = 1;
        int b = w;
        if (r == 1 && b == 2) {
            throw new AssertionError("read y = 1 and w = 2");
        }
        join(t);
    }

    /**
     * The main thread fails if it reads 1 from {@code y} and 0 from {@code u}, before it joins
     * the thread that writes both; that thread then stands before its write of {@code u}, has
     * not finished and has not written {@code y} yet. The read of {@code y} can read the write,
     * which is not ordered with it: the failure is one of an execution. The run shows that only
     * if the other thread goes on after the failure and writes {@code y}.
     */
    public void failsInAnExecution() {
        Thread t =
                new Thread(
                        () -> {
                            u = 1;
                            y = 1;
                        });
        t.start();
        int r = y;
        v = 1;
        int c = u;
        if (r == 1 && c == 0) {
            throw new AssertionError("read y = 1");
        }
        join(t);
    }

    /**
     * The main thread fails if it reads 1 from {@code y}, after it has written {@code z}. If the
     * first thread then reads 1 from {@code z}, it joins the second thread, which joins the
     * first: neither can go on. The failure is one of an execution with these threads waiting,
     * and of the executions in which the first thread reads 0 from {@code z}.
     */
    public void failsThenOthersJoinEachOther() {
        first =
                new Thread(
                        () -> {
                            y = 1;
                            if (z == 1) {
                                join(second);
                            }
                        });
        second = new Thread(() -> join(first));
        first.start();
        second.start();
        int r = y;
        if (r == 1) {
            z = 1;
            throw new AssertionError("read y = 1 before the joins");
        }
        join(first);
        join(second);
    }

    /**
     * The main thread fails if it reads 1 from {@code y}, after it has written {@code z}. If the
     * other thread then reads 1 from {@code z}, it loops until {@code flag} is written, which no
     * thread does: it does not terminate.
     */
    public void failsThenOtherThreadDoesNotTerminate() {
        Thread t =
                new Thread(
                        () -> {
                            y = 1;
                            if (z == 1) {
                                while (flag == 0) {
                                    Thread.onSpinWait();
                                }
                            }
                        });
        t.start();
        int r = y;
        if (r == 1) {
            z = 1;
            throw new AssertionError("read y = 1 before the loop");
        }
        join(t);
    }

    /** An assertion failure whose text reads a field of the program. */
    static final class ReadingFailure extends AssertionError {
        private final transient JmtIncompleteRunProgram program;

        ReadingFailure(JmtIncompleteRunProgram program) {
            this.program = program;
        }

        @Override
        public String getMessage() {
            return "text with z = " + program.z;
        }
    }

    /**
     * As {@link #failsThenOtherThreadDoesNotTerminate()} with a failure whose text is code of
     * the program that reads a volatile field.
     */
    public void failsWithOwnFailureBeforeALoop() {
        failsBeforeALoopWith(new ReadingFailure(this));
    }

    /**
     * As {@link #failsWithOwnFailureBeforeALoop()} with the failure inside a failure of JUnit
     * that holds other failures and builds its text from theirs.
     */
    public void failsWithFailuresTogetherBeforeALoop() {
        failsBeforeALoopWith(
                new org.opentest4j.MultipleFailuresError(
                        "together", java.util.List.of(new ReadingFailure(this))));
    }

    private void failsBeforeALoopWith(AssertionError failure) {
        Thread t =
                new Thread(
                        () -> {
                            y = 1;
                            if (z == 1) {
                                while (flag == 0) {
                                    Thread.onSpinWait();
                                }
                            }
                        });
        t.start();
        int r = y;
        if (r == 1) {
            z = 1;
            throw failure;
        }
        join(t);
    }

    /**
     * As {@link #failsThenOtherThreadDoesNotTerminate()} with a loop that notifies on a monitor
     * in every round. A task that is stopped at a notification goes on; the run has to be
     * stopped at another event of the loop.
     */
    public void failsThenOtherThreadNotifiesWithoutEnd() {
        Object m = new Object();
        Thread t =
                new Thread(
                        () -> {
                            y = 1;
                            if (z == 1) {
                                while (flag == 0) {
                                    synchronized (m) {
                                        m.notifyAll();
                                    }
                                }
                            }
                        });
        t.start();
        int r = y;
        if (r == 1) {
            z = 1;
            throw new AssertionError("read y = 1 before the loop");
        }
        join(t);
    }

    /**
     * As {@link #failsThenOtherThreadDoesNotTerminate()}, and the main thread also fails after
     * the join, in a run in which every read reads a write that happens before it, if it has
     * read a given value from {@code c}: a failure of the program for certain.
     *
     * @param failing the value of {@code c} with which the main thread fails after the join
     */
    public void failsForCertainAndBeforeALoop(int failing) {
        Thread t =
                new Thread(
                        () -> {
                            c = 1;
                            y = 1;
                            if (z == 1) {
                                while (flag == 0) {
                                    Thread.onSpinWait();
                                }
                            }
                        });
        t.start();
        int a = c;
        int r = y;
        if (r == 1) {
            z = 1;
            throw new AssertionError("read y = 1 before the loop");
        }
        join(t);
        if (a == failing) {
            throw new AssertionError("certain with c = " + failing);
        }
    }

    /** The main thread fails before it joins a thread that stands before a write. */
    public void failsBeforeTheJoin() {
        Thread t = new Thread(() -> u = 1);
        t.start();
        v = 1;
        if (v == 1) {
            throw new AssertionError("before the join");
        }
        join(t);
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
