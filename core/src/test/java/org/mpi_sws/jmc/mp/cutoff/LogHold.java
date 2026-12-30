package org.mpi_sws.jmc.mp.cutoff;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.filter.AbstractFilter;

/**
 * Holds for ever the thread that reaches one log statement of the runtime, and notes that it did. As in {@link
 * LifecycleOrder}, a filter of log4j is asked on the logging thread, and nothing of the runtime is changed. Only for a
 * text without parameters: log4j asks for it by the method with a {@code Throwable}, here null. If the text changes, no
 * thread is held and the observation is missing; a case must require it.
 */
final class LogHold extends AbstractFilter {

    private final String text;
    private final String observation;

    private LogHold(String text, String observation) {
        this.text = text;
        this.observation = observation;
    }

    /** Installs the filter; to be called before the statement is reached. */
    static void install(String text, String observation) {
        ((LoggerContext) LogManager.getContext(false)).getConfiguration().addFilter(new LogHold(text, observation));
    }

    @Override
    public Filter.Result filter(Logger logger, Level level, Marker marker, Object msg, Throwable t) {
        if (text.equals(msg)) {
            LifecycleObs.obs(observation);
            while (true) {
                LifecycleObs.sleep(1_000);
            }
        }
        return Filter.Result.NEUTRAL;
    }
}
