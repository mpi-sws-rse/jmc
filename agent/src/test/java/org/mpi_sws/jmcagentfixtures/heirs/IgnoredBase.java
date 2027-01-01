package org.mpi_sws.jmcagentfixtures.heirs;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** Is left out by the agent, so the JVM initializes it, once. */
@JmcIgnoreInstrumentation
public class IgnoredBase {
    /** Set to six by the initializer. */
    public static int six = 6;
}
