package org.mpi_sws.jmc.runtime;

/**
 * Test access to the package-private {@link Generation#advance()}, for tests outside this package
 * (the scheduler's tests). Test sources only.
 */
public final class GenerationTestBridge {

    private GenerationTestBridge() {}

    /** Moves the generation on: every carrier of the current generation becomes left over. */
    public static void advance() {
        Generation.advance();
    }
}
