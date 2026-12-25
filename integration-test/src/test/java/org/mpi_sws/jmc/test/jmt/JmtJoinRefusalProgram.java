package org.mpi_sws.jmc.test.jmt;

/** The program of {@link JmtJoinRefusalTest} (instrumented). */
public class JmtJoinRefusalProgram {

    private volatile int v;

    /** The main thread joins a thread that is never started. */
    public void joinOfAThreadThatIsNotStarted() {
        Thread never = new Thread(() -> v = 1);
        try {
            never.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        v = 2;
    }
}
