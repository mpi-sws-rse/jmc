package org.mpi_sws.jmcagentfixtures.statics;

/** Assertions in nested and anonymous classes; javac loads the outermost class in their prologue. */
public class Outer {
    /** State. */
    public static int x = 3;

    /** A nested class with an assertion and state. */
    public static class Inner {
        /** State. */
        public static Object o = new Object();

        /**
         * Checks.
         *
         * @param a a value
         */
        public void check(int a) {
            assert a > 0;
        }
    }

    /** An anonymous class with an assertion. */
    public static final Runnable R =
            new Runnable() {
                @Override
                public void run() {
                    assert x > 0;
                }
            };
}
