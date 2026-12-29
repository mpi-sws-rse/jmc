package org.mpi_sws.jmc.strategies.must;

/** Gives tests of the obligation layer the test seam of the strategy's solver. */
public final class C5SolverSeam {

    private C5SolverSeam() {}

    /** The question number {@code skip} (from 0; 0 is the base constraint) of the strategy's check is "unknown". */
    public static void injectUnknown(MustStrategy s, int skip) {
        s.newSolver = () -> {
            PathSolver p = new PathSolver();
            p.injectUnknown(skip);
            return p;
        };
    }
}
