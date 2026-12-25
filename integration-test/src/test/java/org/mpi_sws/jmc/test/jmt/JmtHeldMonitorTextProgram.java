package org.mpi_sws.jmc.test.jmt;

/** Programs whose main thread fails while another thread can hold a monitor for good. */
public class JmtHeldMonitorTextProgram {
    volatile int z;
    volatile int held;
    final Object lock = new Object();
    Thread first;
    Thread second;

    /** An assertion failure whose text takes a monitor of the program. */
    static final class LockingFailure extends AssertionError {
        private final transient JmtHeldMonitorTextProgram program;

        LockingFailure(JmtHeldMonitorTextProgram program) {
            this.program = program;
        }

        @Override
        public String getMessage() {
            synchronized (program.lock) {
                return "text under the lock";
            }
        }
    }

    /**
     * The first thread takes the monitor and, if it reads 1 from {@code z} inside it, joins the
     * second there, which joins the first: then neither goes on, and the monitor stays taken.
     * The main thread fails if it reads that the monitor was taken: it then writes 1 to
     * {@code z} and throws a failure whose text takes the monitor. In the executions in which
     * the first thread has read 0 from {@code z}, the monitor is given back and the text
     * returns.
     */
    public void failsWithATextThatTakesAHeldMonitor() {
        failsWhileAMonitorIsHeld(new LockingFailure(this));
    }

    /** The same program with a failure whose text is a string. */
    public void failsWithAPlainTextWhileAMonitorIsHeld() {
        failsWhileAMonitorIsHeld(new AssertionError("monitor held"));
    }

    private void failsWhileAMonitorIsHeld(AssertionError failure) {
        first =
                new Thread(
                        () -> {
                            synchronized (lock) {
                                held = 1;
                                if (z == 1) {
                                    join(second);
                                }
                            }
                        });
        second = new Thread(() -> join(first));
        first.start();
        second.start();
        if (held == 1) {
            z = 1;
            throw failure;
        }
        join(first);
        join(second);
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
