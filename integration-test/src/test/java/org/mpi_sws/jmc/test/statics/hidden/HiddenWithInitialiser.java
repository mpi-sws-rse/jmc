package org.mpi_sws.jmc.test.statics.hidden;

/** Has static state and an initialiser block, and is not accessible outside its package. */
class HiddenWithInitialiser {
    static int n;

    static {
        n = 5;
    }
}
