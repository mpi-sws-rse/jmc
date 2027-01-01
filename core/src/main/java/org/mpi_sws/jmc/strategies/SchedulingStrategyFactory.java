package org.mpi_sws.jmc.strategies;

import org.mpi_sws.jmc.strategies.estimation.dag.DagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.dag.absDag.AbsDagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.dag.fjDag.FjDagEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.TrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.testor.TestorStrategy;
import org.mpi_sws.jmc.strategies.estimation.trust.wgTrust.WgTrustEstimationStrategy;
import org.mpi_sws.jmc.strategies.jmt.JmtStrategy;
import org.mpi_sws.jmc.strategies.pct.FairPCTSchedulingStrategy;
import org.mpi_sws.jmc.strategies.pct.PCTSchedulingStrategy;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.HashSet;
import java.util.Set;

/**
 * Factory class for creating scheduling strategies.
 */
public class SchedulingStrategyFactory {

    /** Set of recognized strategy names accepted by {@link #createSchedulingStrategy}. */
    private static final Set<String> validStrategies = new HashSet<>();

    static {
        validStrategies.add("random");
        validStrategies.add("mp-random");
        validStrategies.add("must");
        validStrategies.add("mp-state");
        validStrategies.add("pct");
        validStrategies.add("fair-pct");
        validStrategies.add("trust");
        validStrategies.add("pestor");
        validStrategies.add("abs-dag-estimation");
        validStrategies.add("fj-pestor");
        validStrategies.add("trust-estimation");
        validStrategies.add("wg-trust-estimation");
        validStrategies.add("testor");
        validStrategies.add("jmt");
        validStrategies.add("jmt-well-behaved");
        validStrategies.add("jmt-blocked");
    }

    /**
     * Creates a new scheduling strategy.
     *
     * @param name   the name of the strategy
     * @param config the configuration for the strategy
     * @return the scheduling strategy
     * @throws JmcInvalidStrategyException if {@code name} is not a recognized strategy
     */
    public static SchedulingStrategy createSchedulingStrategy(
            String name, SchedulingStrategyConfiguration config)
            throws JmcInvalidStrategyException {
        if (!isValidStrategy(name)) {
            throw new JmcInvalidStrategyException("Invalid strategy: " + name);
        }
        if (name.equals("random")) {
            return new RandomSchedulingStrategy(config.getSeed(), config.getReportPath());
        } else if (name.equals("mp-random")) {
            return new org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy(
                    config.getSeed(), config.getReportPath());
        } else if (name.equals("mp-state")) {
            return new org.mpi_sws.jmc.strategies.state.StateStrategy(config.getSeed(), config.getReportPath());
        } else if (name.equals("must")) {
            return org.mpi_sws.jmc.strategies.must.MustStrategy.create(
                    config.getSeed(), config.getReportPath(), config.getSolver());
        } else if (name.equals("pct")) {
            return new PCTSchedulingStrategy(
                    config.getSeed(), config.getReportPath(), config.getBugDepth());
        } else if (name.equals("fair-pct")) {
            return new FairPCTSchedulingStrategy(
                    config.getSeed(),
                    config.getReportPath(),
                    config.getBugDepth(),
                    config.getPctFairBound());
        } else if (name.equals("trust")) {
            return new TrustStrategy(
                    config.getSeed(),
                    config.getTrustSchedulingPolicy(),
                    config.getDebug(),
                    config.getReportPath(),
                    config.getSolver());
        } else if (name.equals("jmt")) {
            return new JmtStrategy(false);
        } else if (name.equals("jmt-well-behaved")) {
            return new JmtStrategy(true);
        } else if (name.equals("jmt-blocked")) {
            // As jmt; a valid execution in which tasks wait without end is counted, not an error.
            return new JmtStrategy(false, false);
        } else if (name.equals("pestor")) {
            return new DagEstimationStrategy(config.getSeed());
        } else if (name.equals("abs-dag-estimation")) {
            return new AbsDagEstimationStrategy(config.getSeed());
        } else if (name.equals("fj-pestor")) {
            return new FjDagEstimationStrategy(config.getSeed());
        } else if (name.equals("trust-estimation")) {
            return new TrustEstimationStrategy(
                    config.getSeed(),
                    config.getTrustSchedulingPolicy(),
                    config.getDebug(),
                    config.getReportPath());
        } else if (name.equals("wg-trust-estimation")) {
            return new WgTrustEstimationStrategy(
                    config.getSeed(),
                    config.getTrustSchedulingPolicy(),
                    config.getDebug(),
                    config.getReportPath()
            );
        } else if (name.equals("testor")) {
            return new TestorStrategy(
                    config.getSeed(),
                    config.getTrustSchedulingPolicy(),
                    config.getDebug(),
                    config.getReportPath(),
                    config.getBudget()
            );
        }
        return null;
    }

    /**
     * Checks if a strategy is valid.
     *
     * @param name the name of the strategy
     * @return true if the strategy is valid, false otherwise
     */
    public static boolean isValidStrategy(String name) {
        return validStrategies.contains(name);
    }
}
