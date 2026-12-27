package org.mpi_sws.jmc.test.jmt;

/** A program with a lazily created object in a field that is not volatile. */
public class JmtAbandonedRunProgram {
    Object made;

    private Object get() {
        Object seen = made;
        if (seen == null) {
            seen = new Object();
            made = seen;
        }
        return seen;
    }

    /**
     * Two threads call {@code get()} of one program object. Each reads the field once, and
     * writes a new object only if it has read null. The program has no failure.
     */
    public void twoThreadsCreateLazily() {
        Object[] out = new Object[2];
        Thread a = new Thread(() -> out[0] = get());
        Thread b = new Thread(() -> out[1] = get());
        a.start();
        b.start();
        try {
            a.join();
            b.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (out[0] == null || out[1] == null) {
            throw new AssertionError("get() returned null");
        }
    }
}
