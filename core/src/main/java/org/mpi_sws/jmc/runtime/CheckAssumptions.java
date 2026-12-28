package org.mpi_sws.jmc.runtime;

import java.util.Set;
import java.util.TreeSet;

/**
 * What the result of the current check assumes. A replacement of a JDK class notes this when the program
 * uses it in a way for which a check without a failure means less than in Java. The checker states it in
 * the line that gives the result, and in its report. A failure that is found needs no assumption.
 *
 * <p>Executions that run in other JVMs, as those of a split check, note their assumptions there; these do
 * not reach the report.
 */
public final class CheckAssumptions {

    /** Sorted, so that the text does not depend on the schedule. */
    private static final Set<String> NOTED = new TreeSet<>();

    private CheckAssumptions() {}

    /** Forgets the notes of the check before. Called by the checker when a check starts. */
    public static synchronized void begin() {
        NOTED.clear();
    }

    /**
     * Notes an assumption. What a task does after it was told to stop is no part of an execution, so it
     * notes nothing, and neither does a thread left over from an earlier iteration.
     *
     * @param assumption a clause that can follow "completed, assuming"
     */
    public static void note(String assumption) {
        // This can ask the strategy, so not under the lock.
        if (JmcRuntime.isToldToStop()) {
            return;
        }
        synchronized (CheckAssumptions.class) {
            // Under the lock: the next check calls begin() after the generation has moved on.
            if (!Generation.isLeftover()) {
                NOTED.add(assumption);
            }
        }
    }

    /**
     * Returns what has been noted since the check started.
     *
     * @return the clauses in alphabetical order, joined by "and", or {@code null} if there is none
     */
    public static synchronized String noted() {
        return NOTED.isEmpty() ? null : String.join(" and ", NOTED);
    }
}
