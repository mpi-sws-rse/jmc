package org.mpi_sws.jmcagentfixtures.heirs;

import org.mpi_sws.jmcoutside.heirs.Heir;

import java.util.function.IntSupplier;

/** The program of the checks, inside the packages; it has no second task. */
public class HeirPrograms {

    private HeirPrograms() {}

    /**
     * Uses a class for the first time and then reads what the initializer of {@link Base} writes.
     *
     * @param use the first use, which gives a number
     * @return the number times ten, plus the value of {@link Written}
     */
    public static int after(IntSupplier use) {
        int number = use.getAsInt();
        return number * 10 + Written.get();
    }

    /**
     * Makes an object of the outside subclass in instrumented code.
     *
     * @return the value of its static field
     */
    public static int create() {
        return new Heir().ownOfObject();
    }
}
