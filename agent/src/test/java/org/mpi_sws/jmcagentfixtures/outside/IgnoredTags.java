package org.mpi_sws.jmcagentfixtures.outside;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/** An interface that the agent leaves as it is. */
@JmcIgnoreInstrumentation
public interface IgnoredTags {
    /** Not a compile-time constant. */
    String NAME = new String("set");
}
