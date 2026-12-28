package org.mpi_sws.jmc.test.statics.hidden;

/** Gives every package access to the static field that it inherits. */
public class OpenWithInitialiser extends HiddenWithInitialiser {

    /** Returns the static field. */
    public static int get() {
        return n;
    }

    /** Changes the static field. */
    public static void set(int value) {
        n = value;
    }
}
