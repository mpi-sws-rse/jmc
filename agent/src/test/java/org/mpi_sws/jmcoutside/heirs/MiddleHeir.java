package org.mpi_sws.jmcoutside.heirs;

import org.mpi_sws.jmcagentfixtures.heirs.Base;
import org.mpi_sws.jmcagentfixtures.heirs.Written;

/** Has static state itself and stands above {@link LowPlain}, which has none. */
public class MiddleHeir extends Base {
    /** What the initializer of the superclass has written: one. */
    protected static int own = Written.get();
}
