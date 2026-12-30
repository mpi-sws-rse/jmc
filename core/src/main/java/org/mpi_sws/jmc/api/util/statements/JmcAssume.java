package org.mpi_sws.jmc.api.util.statements;

import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

/**
 * Assumption statement for use in JMC tests.
 *
 * <p>Unlike an assertion, a failed assumption is not a bug: {@link #assume(boolean)} reports an
 * {@code ASSUME_EVENT} and yields, and when the condition is false it throws {@code
 * HaltTaskException.blocked(...)} to block the current task. It lets a test restrict exploration to
 * schedules that satisfy a precondition.
 *
 * <p>The rule: a failed assumption stops the task there for good, and its clean-up counts for nothing.
 * What the task did before, and what the other tasks do, counts. At present the {@code finally} blocks
 * of the task still run and the other tasks see their effects, so a check can report a failure that
 * exists only because of them.
 */
public class JmcAssume {

    /**
     * Assumes that the given condition is true. If the condition is false, it throws a
     * HaltTaskException, halting the current task.
     *
     * @param condition the condition to assume
     * @throws HaltTaskException if the condition is false
     */
    public static void assume(boolean condition) {
        if (!condition && MpThread.stopsAtAssumptions()) {
            // Between processes, the assumption is a receive that nothing matches.
            MpProcess.assume(false);
            return;
        }
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.ASSUME_EVENT)
                        .taskId(JmcRuntime.currentTask())
                        .param("result", condition)
                        .build();
        JmcRuntime.updateEventAndYield(event);

        if (!condition) {
            JmcRuntime.noteFailedAssumption();
            throw HaltTaskException.blocked(JmcRuntime.currentTask());
        }
    }
}
