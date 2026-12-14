package org.mpi_sws.jmc.agent.test.test_programs;

/** Reads of instance and static fields of every kind of type; input of {@code ReadValuesTest}. */
public class FieldReads {
    boolean z;
    char c;
    byte b;
    short s;
    int i;
    float f;
    long j;
    double d;
    String ref;
    int[] array;
    volatile int vol;
    static long staticLong;
    static Object staticRef;
    static double[][] staticArray;

    /** Seventeen instrumented field reads (four reference fields are read twice). */
    public double readAll() {
        double sum = (z ? 1 : 0) + c + b + s + i + f + j + d + vol + staticLong;
        return sum + (ref == null ? 0 : ref.length()) + (array == null ? 0 : array.length)
                + (staticRef == null ? 0 : 1) + (staticArray == null ? 0 : staticArray.length);
    }

    /** One instrumented field write followed by one instrumented field read. */
    public long writeThenRead(long v) {
        j = v;
        return j;
    }
}
