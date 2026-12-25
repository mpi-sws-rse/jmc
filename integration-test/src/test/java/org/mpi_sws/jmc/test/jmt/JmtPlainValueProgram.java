package org.mpi_sws.jmc.test.jmt;

import java.math.BigInteger;

/** Programs that write numbers to fields that are not boxed primitives. */
public class JmtPlainValueProgram {
    volatile int z;
    volatile Object box;
    // Fields that are not volatile: a read of one can read a write that is not ordered with it.
    int px;
    BigInteger py;
    BigInteger pa;
    Object pbox;

    /** A number of a class of the program whose text and equality read a volatile field. */
    static final class Fraction extends Number {
        private final transient JmtPlainValueProgram program;

        Fraction(JmtPlainValueProgram program) {
            this.program = program;
        }

        @Override
        public int intValue() {
            return 1;
        }

        @Override
        public long longValue() {
            return 1;
        }

        @Override
        public float floatValue() {
            return 1;
        }

        @Override
        public double doubleValue() {
            return 1;
        }

        @Override
        public String toString() {
            return "1/" + program.z;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Fraction && program.z >= 0;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    /** No failure: a thread writes a {@link Fraction} to a field, the main thread reads it. */
    public void writesANumberOfTheProgram() {
        Thread t = new Thread(() -> box = new Fraction(this));
        t.start();
        Object read = box;
        join(t);
        z = read == null ? 1 : 2;
    }

    /** As {@link #writesANumberOfTheProgram()} with a field that is not volatile. */
    public void writesANumberOfTheProgramToAPlainField() {
        Thread t = new Thread(() -> pbox = new Fraction(this));
        t.start();
        Object read = pbox;
        join(t);
        z = read == null ? 1 : 2;
    }

    /**
     * The first thread writes one of two different numbers to {@code py}, by what it reads from
     * {@code px}; the second writes 1 to {@code px} if it reads a number from {@code py}. For
     * the first to read 1, the second must have read the number written after a read of 0,
     * which is {@code one}. No execution has the first read 1 and the second read {@code two}.
     */
    public void writesANumberThatDependsOnARead() {
        BigInteger one = new BigInteger("1");
        BigInteger two = new BigInteger("2");
        int[] r1 = new int[1];
        Object[] r2 = new Object[1];
        Thread t =
                new Thread(
                        () -> {
                            r1[0] = px;
                            py = r1[0] == 0 ? one : two;
                        });
        Thread u =
                new Thread(
                        () -> {
                            r2[0] = py;
                            px = r2[0] != null ? 1 : 0;
                        });
        t.start();
        u.start();
        join(t);
        join(u);
        if (r1[0] == 1 && r2[0] == two) {
            throw new AssertionError("read 1 and the second number");
        }
    }

    /**
     * The first thread writes the same number to {@code py} whatever it reads from {@code px},
     * after a write of another number to {@code pa} in one of the two cases. The execution in
     * which it reads 1 exists: the second thread reads the number from {@code py}.
     */
    public void writesTheSameNumberAfterAnotherWrite() {
        BigInteger c = new BigInteger("3");
        BigInteger d = new BigInteger("4");
        int[] r1 = new int[1];
        Thread t =
                new Thread(
                        () -> {
                            r1[0] = px;
                            if (r1[0] == 0) {
                                pa = c;
                            }
                            py = d;
                        });
        Thread u =
                new Thread(
                        () -> {
                            BigInteger r2 = py;
                            px = r2 != null ? 1 : 0;
                        });
        t.start();
        u.start();
        join(t);
        join(u);
        if (r1[0] == 1) {
            throw new AssertionError("read 1 from px");
        }
    }

    /**
     * As {@link #writesTheSameNumberAfterAnotherWrite()} with an object that is not a number as
     * the value written in both cases, after the write of a number in one of them.
     */
    public void writesTheSameObjectAfterANumber() {
        BigInteger c = new BigInteger("3");
        Object d = new Object();
        int[] r1 = new int[1];
        Thread t =
                new Thread(
                        () -> {
                            r1[0] = px;
                            if (r1[0] == 0) {
                                pa = c;
                            }
                            pbox = d;
                        });
        Thread u =
                new Thread(
                        () -> {
                            Object r2 = pbox;
                            px = r2 != null ? 1 : 0;
                        });
        t.start();
        u.start();
        join(t);
        join(u);
        if (r1[0] == 1) {
            throw new AssertionError("read 1 from px");
        }
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
