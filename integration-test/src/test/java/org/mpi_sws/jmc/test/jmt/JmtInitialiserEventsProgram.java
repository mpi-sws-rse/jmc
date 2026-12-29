package org.mpi_sws.jmc.test.jmt;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

/**
 * Programs for the two events that the runtime reports around a static initialiser.
 *
 * <p>The programs raise the events themselves. The beginning of an initialiser that is run at
 * the first use of its class in every run names the class and says so (parameter {@code
 * inEveryRun}); the other forms name only the class, or nothing. In each program two threads
 * each write their own field and read that of the other. Java allows both to read 0, which no
 * interleaving gives.
 *
 * <p>The programs use no enum and no other class with a static initialiser: the runtime would
 * raise the events of that initialiser as well.
 */
public class JmtInitialiserEventsProgram {
    private int written;
    private int ofFirst;
    private int ofSecond;
    private int readByFirst = -1;
    private int readBySecond = -1;
    private volatile int shared;
    private final Object monitor = new Object();

    private static void raise(JmcRuntimeEvent.Type type, String className, boolean inEveryRun) {
        JmcRuntimeEvent.Builder builder =
                new JmcRuntimeEvent.Builder().type(type).taskId(JmcRuntime.currentTask());
        if (className != null) {
            builder.param("class", className);
        }
        if (inEveryRun) {
            builder.param("inEveryRun", Boolean.TRUE);
        }
        JmcRuntime.updateEvent(builder.build());
    }

    /** Raises the beginning of an initialiser that is run in every run. */
    private static void begin(String className) {
        raise(JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT, className, true);
    }

    private static void end() {
        raise(JmcRuntimeEvent.Type.END_STATIC_INIT_EVENT, null, false);
    }

    /** A step between the two events: a write of a field that is not volatile. */
    public void plainWrite() {
        written = 5;
    }

    /** A step between the two events: a write of a volatile field. */
    public void volatileWrite() {
        shared = 5;
    }

    /** A step between the two events: the lock of a monitor. */
    public void lock() {
        synchronized (monitor) {
            written = 5;
        }
    }

    /** A step between the two events: the start of a thread. */
    public void startOfThread() {
        new Thread(() -> written = 6).start();
    }

    /**
     * Main performs a step inside an initialiser that is run in every run, before it starts
     * the two threads.
     *
     * @throws AssertionError with the text "both read 0" if both threads read 0
     */
    public void insideInMainAlone(Runnable step) {
        begin("example.Initialised");
        step.run();
        end();
        twoThreads(() -> {}, () -> {});
    }

    /**
     * The first of the two threads performs a step inside an initialiser that is run in every
     * run.
     *
     * @throws AssertionError with the text "both read 0" if both threads read 0
     */
    public void insideInThread(Runnable step) {
        twoThreads(
                () -> {
                    begin("example.Initialised");
                    step.run();
                    end();
                },
                () -> {});
    }

    /**
     * Main performs a step inside an initialiser that is run in every run, after the two
     * threads have finished.
     *
     * @throws AssertionError with the text "both read 0" if both threads read 0
     */
    public void insideInMainAfterTheThreads(Runnable step) {
        twoThreads(
                () -> {},
                () -> {},
                () -> {
                    begin("example.Initialised");
                    step.run();
                    end();
                });
    }

    /**
     * Main is inside an initialiser when it writes a field, then two threads run, then main
     * begins an initialiser that it does not end.
     *
     * @throws AssertionError with the text "the first read 1" if the first thread read the
     *     value the second wrote; in the first run of a check every read of a field that is
     *     not volatile gets the initial value, so only a later run fails
     */
    public void failureOfLaterRun() {
        begin("example.Initialised");
        written = 5;
        end();
        run(() -> {}, () -> {});
        begin("example.NotEnded");
        if (readByFirst == 1) {
            throw new AssertionError("the first read 1");
        }
    }

    /** Main starts a thread after the end of the inner of two initialisers. */
    public void startOfThreadInsideTheOuter() {
        begin("example.Outer");
        begin("example.Inner");
        end();
        startOfThread();
        end();
        twoThreads(() -> {}, () -> {});
    }

    /** Main raises the beginning of an initialiser of every run that names no class. */
    public void initialiserOfEveryRunWithoutClass() {
        raise(JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT, null, true);
        written = 5;
        end();
        twoThreads(() -> {}, () -> {});
    }

    /** Main raises the beginning of an initialiser that names its class and no more. */
    public void initialiserThatRunsOnce() {
        raise(JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT, "example.Initialised", false);
        written = 5;
        end();
        twoThreads(() -> {}, () -> {});
    }

    private void twoThreads(Runnable inFirst, Runnable inSecond) {
        twoThreads(inFirst, inSecond, () -> {});
    }

    private void twoThreads(Runnable inFirst, Runnable inSecond, Runnable afterTheJoins) {
        run(inFirst, inSecond);
        afterTheJoins.run();
        if (readByFirst == 0 && readBySecond == 0) {
            throw new AssertionError("both read 0");
        }
    }

    private void run(Runnable inFirst, Runnable inSecond) {
        Thread a =
                new Thread(
                        () -> {
                            ofFirst = 1;
                            inFirst.run();
                            readByFirst = ofSecond;
                        });
        Thread b =
                new Thread(
                        () -> {
                            ofSecond = 1;
                            inSecond.run();
                            readBySecond = ofFirst;
                        });
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Main is inside {@code depth} initialisers that are run in every run when it writes a
     * field; after their ends two threads run.
     *
     * @throws AssertionError with the text "both read 0" if both threads read 0, and with the
     *     text "written" if main does not read the value it wrote between the events
     */
    public void initialiserThatNamesItsClass(int depth) {
        for (int i = 0; i < depth; i++) {
            begin("example.Initialised" + i);
        }
        written = 5;
        for (int i = 0; i < depth; i++) {
            end();
        }
        if (written != 5) {
            throw new AssertionError("written: " + written);
        }
        twoThreads(() -> {}, () -> {});
    }

    /** Main raises the beginning of an initialiser that names no class. */
    public void initialiserThatNamesNoClass() {
        raise(JmcRuntimeEvent.Type.START_STATIC_INIT_EVENT, null, false);
        written = 5;
        end();
        twoThreads(() -> {}, () -> {});
    }

    /** Main raises the end of an initialiser that has not begun. */
    public void endWithoutBeginning() {
        end();
        twoThreads(() -> {}, () -> {});
    }

    /** Main raises one beginning and two ends. */
    public void oneEndTooMany() {
        begin("example.Initialised");
        end();
        end();
        twoThreads(() -> {}, () -> {});
    }
}
