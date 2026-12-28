package org.mpi_sws.jmc.test.statics;

/** Has a method with a name that JMC reserves, which reads the static state of the class. */
final class ReservedNameProgram {
    static int n = 5;

    private ReservedNameProgram() {}

    static int get$unsynchronized() {
        return n;
    }
}
