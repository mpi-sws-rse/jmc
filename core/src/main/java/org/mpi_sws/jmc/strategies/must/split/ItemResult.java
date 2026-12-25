package org.mpi_sws.jmc.strategies.must.split;

import org.mpi_sws.jmc.mp.summary.Summary;

import java.util.List;
import java.util.Map;
import java.util.SortedSet;

/**
 * The result of one segment of a split run: the root (index -1) or one item.
 *
 * @param index the item index in the snapshot, -1 for the root
 * @param iterations iterations that ran
 * @param blockedIterations of those, iterations whose graph is blocked, or that ended at a collision ({@link
 *     org.mpi_sws.jmc.strategies.must.MustStrategy#collisions()})
 * @param outcomes the outcome of each iteration that did not end at a collision, in the order the iterations ran
 * @param summaries summaries with multiplicities in first-occurrence order; {@code null} without
 *     export
 * @param names the process names met, {@code "m"} included
 * @param address the segment's address: empty for the root, {@code [index]} for an item, longer below a
 *     re-split item
 */
public record ItemResult(int index, int iterations, int blockedIterations, List<Outcome> outcomes,
                         Map<Summary, Integer> summaries, SortedSet<String> names, List<Integer> address) {

    /**
     * A depth-1 segment: the address is {@code []} for the root, {@code [index]} for an item.
     *
     * @param index the item index in the snapshot, -1 for the root
     * @param iterations iterations that ran
     * @param blockedIterations of those, iterations whose graph is blocked, or that ended at a collision
     * @param outcomes the outcome of each iteration that did not end at a collision, in order
     * @param summaries summaries with multiplicities; {@code null} without export
     * @param names the process names met
     */
    public ItemResult(int index, int iterations, int blockedIterations, List<Outcome> outcomes,
                      Map<Summary, Integer> summaries, SortedSet<String> names) {
        this(index, iterations, blockedIterations, outcomes, summaries, names,
                index < 0 ? List.of() : List.of(index));
    }

    /**
     * The outcome of one iteration that did not end at a collision.
     *
     * @param blocked whether its graph is blocked
     * @param digest the hex SHA-256 of the graph's outcome encoding ({@link TypedGraphEncoding#outcome})
     */
    public record Outcome(boolean blocked, String digest) {}
}
