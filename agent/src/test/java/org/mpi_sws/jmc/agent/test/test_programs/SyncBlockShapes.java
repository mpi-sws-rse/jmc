package org.mpi_sws.jmc.agent.test.test_programs;

/**
 * Synchronized blocks as javac compiles them, read as class bytes by {@code
 * SyncBlockExitRangeTest}. Never run.
 */
public class SyncBlockShapes {

    private int x;

    /** One block. */
    public void single(Object m) {
        synchronized (m) {
            x = 1;
        }
    }

    /** A block inside a block. */
    public void nested(Object a, Object b) {
        synchronized (a) {
            x = 1;
            synchronized (b) {
                x = 2;
            }
            x = 3;
        }
    }

    /** A block left by a return and by a break as well as at its end. */
    public int severalExits(Object m, int n) {
        for (int i = 0; i < n; i++) {
            synchronized (m) {
                if (i == 3) {
                    return i;
                }
                if (i == 5) {
                    break;
                }
                x = i;
            }
        }
        return -1;
    }

    /** A block inside a catch-all of the program. */
    public boolean catchAllAround(Object m) {
        try {
            synchronized (m) {
                x = 1;
                throw new IllegalStateException();
            }
        } catch (Throwable t) {
            return true;
        }
    }

    /** A block inside the release handler of another block (its finally path). */
    public void blockInsideFinally(Object a, Object b) {
        try {
            synchronized (a) {
                x = 1;
            }
        } finally {
            synchronized (b) {
                x = 2;
            }
        }
    }

    /** Return from the inner of two nested blocks: two exits in a row, on different monitors. */
    public int returnFromNested(Object a, Object b, int n) {
        synchronized (a) {
            x = 1;
            synchronized (b) {
                if (n > 0) {
                    return n;
                }
                x = 2;
            }
            x = 3;
        }
        return 0;
    }

    /** Return through a finally inside a block. */
    public int returnThroughFinallyInsideBlock(Object m, int n) {
        synchronized (m) {
            try {
                if (n > 0) {
                    return n;
                }
                x = 1;
            } finally {
                x = 2;
            }
        }
        return 0;
    }

    /** A block left by continue. */
    public void continueInLoop(Object m, int n) {
        for (int i = 0; i < n; i++) {
            synchronized (m) {
                if (i % 2 == 0) {
                    continue;
                }
                x = i;
            }
        }
    }

    /** A block inside a synchronized method (the method is renamed and wrapped by the agent). */
    @Deprecated
    public synchronized void blockInsideSynchronizedMethod(Object m) {
        synchronized (m) {
            x = 1;
        }
    }
}
