package org.mpi_sws.jmc.solver;

import java.util.EnumMap;
import java.util.Map;
import org.mpi_sws.jmc.solver.incremental.IncrementalSolver;

/**
 * Holds the process-wide solvers, one per backend, and the current one.
 *
 * <p>Creating a JavaSMT solver context is expensive, so JMC keeps one {@link IncrementalSolver} per
 * backend and uses it for all checks. A check must not see what an earlier one has left: the checker
 * calls {@link #startCheck()} at the start of every check, whatever its strategy, and a strategy with
 * a solver then makes it the current one with {@link #useSolver}. Accessed through {@link
 * SolverUtil}.
 */
public class SymbolicSolverSingletonFactory {

    /** The solvers created so far, by backend. */
    private static final Map<SMTSolverTypes, IncrementalSolver> solvers =
            new EnumMap<>(SMTSolverTypes.class);

    /** The solver of the check that started last, or {@code null} if it has none. */
    private static IncrementalSolver current;

    /**
     * Returns the solver of the given backend, creating it on first use. It does not become the
     * current solver: see {@link #useSolver}.
     *
     * @param solverType the SMT backend.
     * @return the solver.
     * @throws IllegalStateException if {@code solverType} is {@code null}.
     */
    public static synchronized SymbolicSolver getSolver(SMTSolverTypes solverType) {
        return getIncrementalSolver(solverType);
    }

    /**
     * As {@link #getSolver(SMTSolverTypes)}, returning an {@link IncrementalSolver}.
     *
     * @param solverType the SMT backend.
     * @return the incremental solver.
     * @throws IllegalStateException if {@code solverType} is {@code null}.
     */
    public static synchronized IncrementalSolver getIncrementalSolver(SMTSolverTypes solverType) {
        if (solverType == null) {
            throw new IllegalStateException("Solver type must be provided when creating a new IncrementalSolver");
        }
        IncrementalSolver solver = solvers.get(solverType);
        if (solver == null) {
            solver = new IncrementalSolver(solverType);
            solvers.put(solverType, solver);
        }
        return solver;
    }

    /** Starts a check: empties all solvers created so far, and leaves no current one. */
    public static synchronized void startCheck() {
        current = null;
        for (IncrementalSolver solver : solvers.values()) {
            solver.reset();
        }
    }

    /**
     * Makes the given solver the current one.
     *
     * @param solver the solver of the running check, or {@code null} if it has none.
     */
    public static synchronized void useSolver(IncrementalSolver solver) {
        current = solver;
    }

    /**
     * Returns the solver of the check that started last, or {@code null} if it has none.
     *
     * @return the solver, or {@code null}.
     */
    public static synchronized SymbolicSolver getSolver() {
        return current;
    }

    /**
     * As {@link #getSolver()}, returning an {@link IncrementalSolver}.
     *
     * @return the incremental solver, or {@code null}.
     */
    public static synchronized IncrementalSolver getIncrementalSolver() {
        return current;
    }
}
