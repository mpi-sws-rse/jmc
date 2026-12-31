package org.mpi_sws.jmc.strategies.estimation.trust.wgTrust;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.strategies.trust.ExecutionGraph;
import org.mpi_sws.jmc.strategies.trust.ExplorationStack;

/** A child is chosen as often as its weight says: 3 for a forward revisit or the continuation, 1 for a backward one. */
class WgTrustEstimatorTest {

    private static ExplorationStack.Item forward() {
        return ExplorationStack.Item.continueCurrent();
    }

    private static ExplorationStack.Item backward() {
        return ExplorationStack.Item.backwardRevisit(null, new ExecutionGraph());
    }

    /** Chooses 10,000 times for each unit of weight; the standard deviation is at most 132. */
    private static void assertWeights(List<ExplorationStack.Item> items, int... weights) {
        int sum = 0;
        for (int weight : weights) {
            sum += weight;
        }
        WgTrustEstimator estimator = new WgTrustEstimator(1L);
        int[] chosen = new int[weights.length];
        for (int i = 0; i < 10_000 * sum; i++) {
            ExplorationStack.Item item = estimator.pickNextOption(items, null, null);
            for (int k = 0; k < chosen.length; k++) {
                chosen[k] += items.get(k) == item ? 1 : 0;
            }
        }
        for (int k = 0; k < chosen.length; k++) {
            assertEquals(10_000 * weights[k], chosen[k], 1_000, "child " + k);
        }
    }

    @Test
    void theContinuationIsLast() {
        assertWeights(List.of(backward(), forward()), 1, 3);
        assertWeights(List.of(forward(), backward(), forward()), 3, 1, 3);
    }

    @Test
    void aBackwardRevisitIsLast() {
        assertWeights(List.of(forward(), forward(), backward()), 3, 3, 1);
    }

    @Test
    void backwardRevisitsOnly() {
        assertWeights(List.of(backward(), backward(), backward()), 1, 1, 1);
    }
}
