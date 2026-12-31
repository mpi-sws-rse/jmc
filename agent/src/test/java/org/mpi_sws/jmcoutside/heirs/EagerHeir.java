package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Base;
import org.mpi_sws.jmcagentfixtures.heirs.Written;

/** Has no static state; its constructor reads a value before it calls the one above. */
public class EagerHeir extends Base {
    private final int read;

    /** Reads what the initializer of the superclass has written: one. */
    public EagerHeir() {
        this(Written.get());
    }

    private EagerHeir(int read) {
        super();
        this.read = read;
    }

    /**
     * What the constructor has read.
     *
     * @return the value
     */
    public int read() {
        return read;
    }
}
