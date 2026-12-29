package org.mpi_sws.jmc.test.trust;

/** Two threads that each write one field and read the other one: 3 executions, and one inconsistent graph. */
final class TrustBoundEndsTheCheckProgram {

    private int x;
    private int y;

    static void run() {
        TrustBoundEndsTheCheckProgram program = new TrustBoundEndsTheCheckProgram();
        program.x = 0;
        program.y = 0;
        Thread first =
                new Thread(
                        () -> {
                            program.x = 1;
                            seen(program.y);
                        });
        Thread second =
                new Thread(
                        () -> {
                            program.y = 1;
                            seen(program.x);
                        });
        first.start();
        second.start();
        try {
            first.join();
            second.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void seen(int value) {
        // The read is what counts.
    }
}
