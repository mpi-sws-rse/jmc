package org.mpi_sws.jmc.strategies.must;

/**
 * A launcher fixture: one of the shared-memory witness programs of {@link SharedMemoryWitnessTest}, by name (the
 * launcher's program argument, e.g. {@code SharedMemoryProgram:K4}). The search needs
 * {@code -Djmc.must.memory=true} in the launcher's JVM (the split coordinator passes it to its workers).
 */
public final class SharedMemoryProgram implements Runnable {

    private final Runnable body;

    /**
     * The program named by the first argument.
     *
     * @param args the program's name
     */
    public SharedMemoryProgram(String... args) {
        Runnable b = SharedMemoryWitnessTest.PROGRAMS.get(args[0].trim());
        if (b == null) {
            throw new IllegalArgumentException("no shared-memory program " + args[0] + "; known: "
                    + SharedMemoryWitnessTest.PROGRAMS.keySet());
        }
        this.body = b;
    }

    @Override
    public void run() {
        body.run();
    }
}
