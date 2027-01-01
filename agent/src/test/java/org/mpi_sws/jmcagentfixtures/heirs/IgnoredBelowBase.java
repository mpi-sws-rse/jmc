package org.mpi_sws.jmcagentfixtures.heirs;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Is left out by the agent, but the class above it is managed. */
@JmcIgnoreInstrumentation
public class IgnoredBelowBase extends Base {
    /** Set to six by the initializer. */
    public static int six = 6;
}
