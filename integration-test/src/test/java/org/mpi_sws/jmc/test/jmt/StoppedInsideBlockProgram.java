package org.mpi_sws.jmc.test.jmt;

/**
 * The program of {@link StoppedInsideBlockTest} (instrumented). No {@code static} member.
 */
public class StoppedInsideBlockProgram {

    /** Main waits on a monitor that nobody notifies; no other thread exists. */
    public void waitWithoutNotification() {
        Object m = new Object();
        synchronized (m) {
            try {
                m.wait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }
    }
}
