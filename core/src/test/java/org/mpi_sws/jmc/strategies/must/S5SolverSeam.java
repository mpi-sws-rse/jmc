package org.mpi_sws.jmc.strategies.must;

/** Lets the tests of the obligation layer, in another package, make a path solver that gives no answer. */
public final class S5SolverSeam {

    private S5SolverSeam() {}

    /** A solver whose question number {@code skip}, from 0, is undecided. */
    public static PathSolver unknownAt(int skip) {
        PathSolver s = new PathSolver();
        s.injectUnknown(skip);
        return s;
    }

    /** The question number {@code skip}, from 0, of each check of this strategy is undecided; 0 is the base. */
    public static void unknownAt(MustStrategy s, int skip) {
        s.newSolver = () -> unknownAt(skip);
    }
}
