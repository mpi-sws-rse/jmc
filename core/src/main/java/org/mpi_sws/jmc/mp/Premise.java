package org.mpi_sws.jmc.mp;

/**
 * What a strategy for message passing takes for granted about the memory of the processes. Every result of such a
 * strategy states it, also that of a check that fails or is stopped.
 */
public final class Premise {

    /** For a strategy that explores no order of memory accesses, and does not notice that there are several. */
    public static final String NOTHING_SHARED =
            "processes are assumed to share nothing outside the API; this is not checked";

    /** For a check that refuses such an access if the agent reports it. */
    public static final String NOTHING_SHARED_UNREPORTED =
            "processes are assumed to share nothing outside the API; this is checked only for the fields of"
                    + " instrumented classes";

    /** For a search in which the accesses that the agent reports are events. */
    public static final String REPORTED_MEMORY_SHARED =
            "processes are assumed to share nothing outside the API but the fields and array elements of instrumented"
                    + " classes; this is not checked";

    private Premise() {}
}
