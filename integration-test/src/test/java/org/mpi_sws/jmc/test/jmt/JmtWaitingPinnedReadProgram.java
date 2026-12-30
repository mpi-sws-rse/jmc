package org.mpi_sws.jmc.test.jmt;

/**
 * Programs in which a read of a field that is not volatile races with a write of another
 * thread, and an access of a volatile field follows the read or precedes the write. Each has an
 * outcome that the Java memory model allows and that needs the racy read to take the value of
 * the write although the volatile accesses are in the order that puts the read's thread first.
 */
public class JmtWaitingPinnedReadProgram {
    Object object;
    int number;
    volatile int v;

    private static void join(Thread a, Thread b) {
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
     * One thread reads the field and then the volatile field; the other writes the volatile
     * field and then the field. Allowed: the first reads the written value of the field and 0
     * in the volatile field, as a read of a volatile field before its write orders nothing.
     *
     * @param reference whether the field is the one of reference type
     */
    public void readThenVolatileRead(boolean reference) {
        boolean[] seen = new boolean[1];
        int[] a = new int[1];
        Thread first =
                new Thread(
                        () -> {
                            seen[0] = reference ? object != null : number != 0;
                            a[0] = v;
                        });
        Thread second =
                new Thread(
                        () -> {
                            v = 1;
                            if (reference) {
                                object = new Object();
                            } else {
                                number = 1;
                            }
                        });
        join(first, second);
        if (seen[0] && a[0] == 0) {
            throw new AssertionError("the read took the write, and the volatile read 0");
        }
    }

    /**
     * One thread reads the field and then writes 1 to the volatile field; the other writes 2 to
     * the volatile field and then writes the field. Allowed: the first reads the written value
     * of the field and the volatile field ends as 2, as two writes of a volatile field order
     * nothing.
     *
     * @param reference whether the field is the one of reference type
     */
    public void readThenVolatileWrite(boolean reference) {
        boolean[] seen = new boolean[1];
        Thread first =
                new Thread(
                        () -> {
                            seen[0] = reference ? object != null : number != 0;
                            v = 1;
                        });
        Thread second =
                new Thread(
                        () -> {
                            v = 2;
                            if (reference) {
                                object = new Object();
                            } else {
                                number = 1;
                            }
                        });
        join(first, second);
        if (seen[0] && v == 2) {
            throw new AssertionError("the read took the write, and the volatile field is 2");
        }
    }

    /**
     * One thread reads the field and the other writes it; no field is volatile and there is no
     * lock. The program has no failure.
     *
     * @param reference whether the field is the one of reference type
     */
    public void readAndWrite(boolean reference) {
        boolean[] seen = new boolean[1];
        Thread first = new Thread(() -> seen[0] = reference ? object != null : number != 0);
        Thread second =
                new Thread(
                        () -> {
                            if (reference) {
                                object = new Object();
                            } else {
                                number = 1;
                            }
                        });
        join(first, second);
    }
}
