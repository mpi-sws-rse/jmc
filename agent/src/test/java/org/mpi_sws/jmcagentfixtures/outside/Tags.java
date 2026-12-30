package org.mpi_sws.jmcagentfixtures.outside;

import java.util.ArrayList;
import java.util.List;

/** An interface with a field that the JVM sets once, and a constant. */
public interface Tags {
    /** Is empty when the interface is initialized. */
    List<String> USED = new ArrayList<>();

    /** A compile-time constant. */
    int LIMIT = 4;
}
