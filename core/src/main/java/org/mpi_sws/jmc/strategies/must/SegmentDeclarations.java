package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.HashMap;
import java.util.Map;

/**
 * The declarations made in the running local segments of one iteration, until each segment ends and its result is
 * written to the graph: to the process's last event ({@link Graph.Node#after}), or to {@link Graph#initial} for the
 * segment before its first event. A segment ends when the process raises its next request or finishes.
 */
final class SegmentDeclarations {

    /** Per process, the last declaration of its running segment; no entry while there is none. */
    private final Map<Long, Declaration> current = new HashMap<>();

    /**
     * Records a declaration of a process; the last one of a segment counts. If the state has no key, the
     * segment's result stays unknown unless a later declaration replaces it.
     *
     * @param task the process
     * @param state the declared state; may be {@code null}
     * @throws RuntimeException whatever making the key of the state throws
     */
    void declare(long task, Object state) {
        current.put(task, Declaration.UNKNOWN);
        current.put(task, Declaration.of(ValueKey.of(state)));
    }

    /**
     * Ends the running segment of a process, complete, and writes its result to the graph. The recorded declaration is
     * removed, so that it does not count for a later segment.
     *
     * @param g the graph
     * @param task the process
     * @param produced how many of its events in {@code g} the process has produced in this iteration; in a replay
     *     fewer than {@code g} holds
     * @return {@code false} if the graph already holds another result for this segment (replay drift)
     */
    boolean complete(Graph g, long task, int produced) {
        Declaration d = current.remove(task);
        if (d == null) {
            d = Declaration.NONE;
        }
        if (d == Declaration.UNKNOWN) {
            return true;
        }
        if (produced == 0) {
            return g.setInitial(task, d);
        }
        EventKey last = new EventKey(task, produced - 1);
        if (g.node(last).label instanceof MpLabel.Block) {
            // The process was ended by the strategy: its cleanup code is not a segment.
            return true;
        }
        return g.setAfter(last, d);
    }

    /**
     * Records a declaration whose key was computed before; calls no program code. In the cutoff mode this and {@link
     * #running}, {@link #end} stand for {@link #declare} and {@link #complete}, so that the test of the verdict comes
     * between a computation or comparison and the change (DESIGN-A 4.8 (9), helper 3).
     */
    void declared(long task, Declaration d) {
        current.put(task, d);
    }

    /** The result that the running segment of a process has if it ends now; it is not removed. */
    Declaration running(long task) {
        return current.getOrDefault(task, Declaration.NONE);
    }

    /** Ends the running segment of a process, whose result was taken by {@link #running}. */
    void end(long task) {
        current.remove(task);
    }

    /** Ends the running segment of a process by a failure: its result stays unknown. */
    void fail(long task) {
        current.remove(task);
    }

    /** Forgets all running segments (a new iteration). */
    void clear() {
        current.clear();
    }
}
