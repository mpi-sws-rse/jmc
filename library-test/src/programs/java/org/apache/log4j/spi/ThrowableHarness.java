package org.apache.log4j.spi;

import org.mpi_sws.jmctests.libraries.Program;

/** JaConTeBe log4j 44032: two threads ask for the lines of one stack trace. */
public final class ThrowableHarness {
    private ThrowableHarness() {}

    public static final class Lines implements Program {
        @Override
        public void run() throws Throwable {
            Throwable logged = new Throwable("logged");
            logged.setStackTrace(new StackTraceElement[] {new StackTraceElement("C", "m", "C.java", 1)});
            ThrowableInformation information = new ThrowableInformation(logged);
            boolean[] missing = new boolean[2];
            Thread[] threads = new Thread[2];
            for (int i = 0; i < 2; i++) {
                int n = i;
                threads[i] =
                        new Thread(
                                () -> {
                                    // Checked at once, as in the original: the other thread can still fill the array.
                                    for (String line : information.getThrowableStrRep()) {
                                        missing[n] |= line == null;
                                    }
                                });
                threads[i].start();
            }
            for (Thread t : threads) {
                t.join();
            }
            if (missing[0] || missing[1]) {
                throw new AssertionError("a thread got lines that are not there yet");
            }
        }
    }
}
