package org.mpi_sws.jmc.test.outsidemain;

/** Programs in which a library calls a function of the program on a thread of its own. */
final class LatePlainPrograms {

    private static int written = 0;

    private LatePlainPrograms() {}

    static void run(long delay, boolean before) {
        if (!before) {
            LateLibrary.callLater(delay, LatePlainPrograms::write);
        }
        written = 0;
    }

    static void write() {
        written = 1;
        LateLibrary.returned();
    }
}
