package org.mpi_sws.jmc.runtime;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The limits under which the result of the current check holds. A replacement of a JDK class that
 * does not show every behaviour of the original notes this when the program uses it. The checker
 * puts the notes into its report, so that a check that completes says what it has not covered.
 *
 * <p>Executions that run in other JVMs, as those of a split check, note their limits there; the
 * result of the split check names them too, but not the report of a check in this JVM.
 */
public final class CheckLimits {

    private static final Logger LOGGER = LogManager.getLogger(CheckLimits.class);

    private static final Set<String> NOTED = new LinkedHashSet<>();

    private CheckLimits() {}

    /** Forgets the notes of the check before. Called by the checker when a check starts. */
    public static synchronized void begin() {
        NOTED.clear();
    }

    /**
     * Notes a limit. The first note of it in a check is also logged as a warning. A thread left over
     * from an earlier iteration notes nothing.
     *
     * @param limit what the check does not cover, as a sentence
     */
    public static synchronized void note(String limit) {
        if (!Generation.isOfAnEarlierOne() && NOTED.add(limit)) {
            LOGGER.warn("{}", limit);
        }
    }

    /**
     * Returns the limits noted since the check started.
     *
     * @return the limits, in the order of their first notes
     */
    public static synchronized List<String> noted() {
        return new ArrayList<>(NOTED);
    }
}
