package org.mpi_sws.jmctests.libraries;

import java.util.Set;
import java.util.TreeSet;

/**
 * The outcomes that a program reports, over all executions of a check. The class is not instrumented, so JMC does not
 * reset it between two executions and a call is no step of the program.
 */
public final class Outcomes {
    private static final Set<String> SEEN = new TreeSet<>();

    private Outcomes() {}

    public static synchronized void add(Object outcome) {
        SEEN.add(String.valueOf(outcome));
    }

    /** The outcomes so far. Forgets them, for the next check. */
    public static synchronized Set<String> take() {
        Set<String> seen = new TreeSet<>(SEEN);
        SEEN.clear();
        return seen;
    }
}
