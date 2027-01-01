package org.apache.log4j.helpers;

import org.apache.log4j.AppenderSkeleton;
import org.apache.log4j.spi.LoggingEvent;
import org.mpi_sws.jmctests.libraries.Outcomes;
import org.mpi_sws.jmctests.libraries.Program;

/**
 * JaConTeBe log4j 54325: two threads remove all appenders. AppenderAttachableImpl has no lock of its own. Category and
 * AsyncAppender of log4j 1.2.15 call its removeAllAppenders under one, so the race needs a direct use of the class.
 */
public final class AppenderHarness {
    private AppenderHarness() {}

    static final class Counting extends AppenderSkeleton {
        @Override
        protected void append(LoggingEvent event) {}

        @Override
        public void close() {
            closed = true; // so that the finalizer does not close it again
        }

        @Override
        public boolean requiresLayout() {
            return false;
        }
    }

    /** Both ways in which the race ends in an exception. */
    public static final class RemoveAll implements Program {
        @Override
        public void run() throws Throwable {
            removeAll(false);
        }
    }

    /** Only the exception that the description of the bug names. */
    public static final class RemoveAllIndex implements Program {
        @Override
        public void run() throws Throwable {
            removeAll(true);
        }
    }

    /** Both calls under one lock, as in log4j's own classes: no error. */
    public static final class RemoveAllLocked implements Program {
        @Override
        public void run() throws Throwable {
            AppenderAttachableImpl appenders = new AppenderAttachableImpl();
            appenders.addAppender(new Counting());
            Object lock = new Object();
            Runnable remove =
                    () -> {
                        synchronized (lock) {
                            appenders.removeAllAppenders();
                        }
                    };
            Thread first = new Thread(remove);
            Thread second = new Thread(remove);
            first.start();
            second.start();
            first.join();
            second.join();
            Outcomes.add(appenders.getAllAppenders() == null ? "none" : "some");
        }
    }

    static void removeAll(boolean onlyIndex) throws Throwable {
        AppenderAttachableImpl appenders = new AppenderAttachableImpl();
        appenders.addAppender(new Counting());
        appenders.addAppender(new Counting());
        RuntimeException[] failed = new RuntimeException[2];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int n = i;
            threads[i] =
                    new Thread(
                            () -> {
                                try {
                                    appenders.removeAllAppenders();
                                } catch (ArrayIndexOutOfBoundsException | NullPointerException e) {
                                    failed[n] = e;
                                }
                            });
            threads[i].start();
        }
        for (Thread t : threads) {
            t.join();
        }
        for (RuntimeException e : failed) {
            if (e != null && !(onlyIndex && e instanceof NullPointerException)) {
                throw new AssertionError("removeAllAppenders failed: " + e.getClass().getName());
            }
        }
    }
}
