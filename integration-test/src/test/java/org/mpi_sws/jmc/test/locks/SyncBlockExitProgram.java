package org.mpi_sws.jmc.test.locks;

/**
 * The programs of {@link SyncBlockExitTest} (instrumented: their {@code synchronized} blocks
 * and threads are rewritten by the agent). What a program observes goes to arrays of the
 * (uninstrumented) driver. No {@code static} member.
 */
public class SyncBlockExitProgram {

    /** A field the blocks write, so that the blocks have events of their own. */
    private int x;

    /**
     * Main and a thread each run two nested blocks, on {@code a} then {@code b}. Every execution
     * ends with both increments done.
     *
     * @param result {@code result[0]} receives the final value of the field
     */
    public void nested(int[] result) {
        Object a = new Object();
        Object b = new Object();
        Thread t =
                new Thread(
                        () -> {
                            synchronized (a) {
                                synchronized (b) {
                                    x = x + 1;
                                }
                            }
                        });
        t.start();
        synchronized (a) {
            synchronized (b) {
                x = x + 1;
            }
        }
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        result[0] = x;
    }

    /**
     * Main throws inside a block and catches the exception outside it; then a thread takes the same
     * monitor, which it can only do if main's block released it.
     *
     * @param seen {@code seen[0]} receives what main caught, {@code seen[1]} a marker set by the
     *     thread inside its block
     */
    public void exceptionInsideBlock(Object[] seen) {
        Object m = new Object();
        try {
            synchronized (m) {
                x = 1;
                if (x == 1) {
                    throw new IllegalStateException("thrown inside the block");
                }
            }
        } catch (IllegalStateException e) {
            seen[0] = e;
        }
        Thread t =
                new Thread(
                        () -> {
                            synchronized (m) {
                                x = 2;
                                seen[1] = "taken";
                            }
                        });
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * As {@link #exceptionInsideBlock}, with a catch-all of the program around the block.
     *
     * @param seen as in {@link #exceptionInsideBlock}
     */
    public void catchAllAroundBlock(Object[] seen) {
        Object m = new Object();
        try {
            synchronized (m) {
                x = 1;
                if (x == 1) {
                    throw new IllegalStateException("thrown inside the block");
                }
            }
        } catch (Throwable e) {
            seen[0] = e;
        }
        Thread t =
                new Thread(
                        () -> {
                            synchronized (m) {
                                x = 2;
                                seen[1] = "taken";
                            }
                        });
        t.start();
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
