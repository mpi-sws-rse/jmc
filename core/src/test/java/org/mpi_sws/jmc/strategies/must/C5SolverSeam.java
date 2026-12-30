package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.runtime.JmcRefusal;

/** Gives tests of the obligation layer the test seam of the strategy's solver. */
public final class C5SolverSeam {

    private C5SolverSeam() {}

    /** The question number {@code skip} (from 0; 0 is the base constraint) of the strategy's check is "unknown". */
    public static void injectUnknown(MustStrategy s, int skip) {
        injectUnknown(s, skip, () -> {});
    }

    /** As {@link #injectUnknown(MustStrategy, int)}; {@code reached} runs when the question is asked. */
    public static void injectUnknown(MustStrategy s, int skip, Runnable reached) {
        s.newSolver = () -> {
            PathSolver p = new PathSolver(JmcRefusal::ownThread);
            int[] left = {skip};
            p.beforeQuery(() -> {
                if (left[0]-- == 0) {
                    reached.run();
                    throw new IllegalStateException("injected unknown");
                }
            });
            return p;
        };
    }
}
