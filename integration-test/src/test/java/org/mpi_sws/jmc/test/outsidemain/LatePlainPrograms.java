package org.mpi_sws.jmc.test.outsidemain;

/** Programs in which a library calls a function of the program on a thread of its own. */
final class LatePlainPrograms {

    private static int written = 0;

    private LatePlainPrograms() {}

    static void run(String how) {
        written = 0;
        LateLibrary.use(how, LatePlainPrograms::write);
        LateLibrary.end();
    }

    static void runWithout() {
        written = 0;
        LateLibrary.end();
    }

    static void write() {
        written = 1;
    }
}
