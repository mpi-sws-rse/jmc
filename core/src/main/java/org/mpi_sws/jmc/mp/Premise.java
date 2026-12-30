package org.mpi_sws.jmc.mp;

/**
 * What a strategy for message passing takes for granted about the memory of the processes. Every result of such a
 * strategy states it, also that of a check that fails or is stopped.
 */
public final class Premise {

    /** For a strategy that explores no order of memory accesses, and does not notice that there are several. */
    public static final String NOTHING_SHARED =
            "processes are assumed to share nothing outside the API; this is not checked";

    /** For a check that refuses it if the agent reports the second access. */
    public static final String NOTHING_SHARED_UNREPORTED =
            "processes are assumed to share nothing outside the API; this is checked only for the fields,"
                    + " atomics and locks that the agent reports";

    /** For a search that explores the accesses that the agent reports, or refuses them: static fields and locks. */
    public static final String REPORTED_MEMORY_SHARED =
            "processes are assumed to share no memory that the agent does not report, such as a collection of the JDK"
                    + " or an object of a class that is not instrumented; this is not checked";

    private Premise() {}
}
