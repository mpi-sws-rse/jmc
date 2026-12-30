package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.util.List;
import java.util.Map;

/** Is told of each explored execution of a {@code must} check ({@link MustStrategy#setIterationListener}). */
@FunctionalInterface
public interface IterationListener {

    /**
     * An execution that has ended and was validated: no error, no fault, no process left waiting for an answer.
     *
     * @param iteration the number of the iteration, from 0
     * @param graph its graph, with the stable ids of the tasks (main is 1)
     * @param blocked whether it is counted as a blocked execution
     * @param path the symbolic conditions of the graph with their outcomes, in the order they were added; without the
     *     base constraint
     * @param roles the role that each created task was given, by stable id; the empty string for none
     */
    record Finished(int iteration, ExecutionGraph graph, boolean blocked, List<MpLabel.Constraint> path,
                    Map<Long, String> roles) {}

    /**
     * Called on the thread of the check, once for each validated iteration, complete or blocked, and not for one that
     * ended with an error. It must not throw: a throwable ends the check with an error.
     *
     * @param finished the execution
     * @return whether the check goes on; {@code false} ends it before the next iteration, without an error
     */
    boolean iterationEnded(Finished finished);

    /**
     * Tells of an event of the runtime, on the thread that raises it, before the strategy looks at it. Also events that
     * the strategy ignores or refuses are told. It must not throw.
     *
     * @param event the event
     */
    default void eventRaised(JmcRuntimeEvent event) {}

    /**
     * Tells of the end of the check, however it ended, on the thread of the check. What JMC records for a running check
     * can still be read. It must not throw.
     */
    default void checkEnded() {}
}
