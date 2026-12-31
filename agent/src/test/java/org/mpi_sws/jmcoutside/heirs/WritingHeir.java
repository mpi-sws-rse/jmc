package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Stateless;
import org.mpi_sws.jmcagentfixtures.heirs.Written;

/** Its initializer writes the state of a class inside; the class above it has no state. */
public class WritingHeir extends Stateless {
    private static int own = 3;

    static {
        Written.set(1);
    }

    /**
     * Reads the static field.
     *
     * @return three
     */
    public static int own() {
        return own;
    }
}
