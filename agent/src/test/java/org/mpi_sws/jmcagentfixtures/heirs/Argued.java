package org.mpi_sws.jmcagentfixtures.heirs;

/** Its initializer writes one into {@link Written}; the constructor takes a number. */
public class Argued {
    static {
        Written.set(1);
    }

    private final int number;

    /**
     * Keeps the number.
     *
     * @param number the number
     */
    public Argued(int number) {
        this.number = number;
    }

    /**
     * The number that the constructor got.
     *
     * @return the number
     */
    public int number() {
        return number;
    }
}
