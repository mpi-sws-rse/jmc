package org.mpi_sws.jmc.solver;

import org.mpi_sws.jmc.api.symbolic.bool.SymBoolVariable;
import org.mpi_sws.jmc.api.symbolic.integer.SymIntVariable;
import org.mpi_sws.jmc.solver.incremental.IncrementalSolver;
import org.sosy_lab.java_smt.api.BitvectorFormulaManager;
import org.sosy_lab.java_smt.api.BooleanFormulaManager;

/**
 * Static access to the current symbolic solver and its JavaSMT managers/variables.
 *
 * <p>There is one solver per backend in the process (see {@link SymbolicSolverSingletonFactory}).
 * The current one is that of the check that started last; there is none if that check has no solver.
 * The symbolic API and the formula builders reach it through these helpers rather than threading a
 * solver reference everywhere. The helpers for managers and variables fail if there is no current
 * solver.
 *
 * <p>Symbolic variables, formulas and formula builders belong to the check that created them: a
 * check starts with an empty solver, which does not know those of an earlier check. Two checks at
 * the same time in one JVM are not supported.
 */
public class SolverUtil {
    private SolverUtil() {
    }

    /**
     * Creates (or returns the existing) symbolic solver of the given type. It does not become
     * the current solver: see {@link #useSolver}.
     *
     * @param solverType the SMT backend to use.
     * @return the symbolic solver.
     */
    public static SymbolicSolver createSymbolicSolver(SMTSolverTypes solverType) {
        return SymbolicSolverSingletonFactory.getSolver(solverType);
    }

    /**
     * Creates (or returns the existing) incremental solver of the given type. It does not become
     * the current solver: see {@link #useSolver}.
     *
     * @param solverType the SMT backend to use.
     * @return the incremental solver.
     */
    public static IncrementalSolver createIncrementalSolver(SMTSolverTypes solverType) {
        return SymbolicSolverSingletonFactory.getIncrementalSolver(solverType);
    }

    /**
     * Starts a check: empties all solvers created so far, and leaves no current one. The checker
     * calls this at the start of every check and replay.
     */
    public static void startCheck() {
        SymbolicSolverSingletonFactory.startCheck();
    }

    /**
     * Makes the given solver the current one.
     *
     * @param solver the solver of the running check, or {@code null} if it has none.
     */
    public static void useSolver(IncrementalSolver solver) {
        SymbolicSolverSingletonFactory.useSolver(solver);
    }

    /**
     * Returns the current solver, or {@code null} if there is none.
     *
     * @return the symbolic solver, or {@code null}.
     */
    public static SymbolicSolver getSolver() {
        return SymbolicSolverSingletonFactory.getSolver();
    }

    /**
     * Returns the current incremental solver, or {@code null} if there is none.
     *
     * @return the incremental solver, or {@code null}.
     */
    public static IncrementalSolver getIncrementalSolver() {
        return SymbolicSolverSingletonFactory.getIncrementalSolver();
    }

    /**
     * Returns the JavaSMT boolean formula manager of the current solver.
     *
     * @return the boolean formula manager.
     * @throws IllegalStateException if there is no current solver.
     */
    public static BooleanFormulaManager getBmgr() {
        SymbolicSolver solver = getSolver();
        if (solver == null) {
            throw new IllegalStateException("There is no current symbolic solver. Configure"
                    + " the trust strategy with a solver" +
                    " before accessing the BooleanFormulaManager.");
        }
        return solver.getBmgr();
    }

    /**
     * Returns the JavaSMT bit-vector formula manager of the current solver, which represents
     * the symbolic integers (see {@link SymbolicSolver#INT_BITS}).
     *
     * @return the bit-vector formula manager.
     * @throws IllegalStateException if there is no current solver.
     */
    public static BitvectorFormulaManager getBvmgr() {
        SymbolicSolver solver = getSolver();
        if (solver == null) {
            throw new IllegalStateException("There is no current symbolic solver. Configure"
                    + " the trust strategy with a solver" +
                    " before accessing the BitvectorFormulaManager.");
        }
        return solver.getBvmgr();
    }

    /**
     * Returns (creating if needed) the symbolic boolean variable with the given name.
     *
     * @param name the variable name.
     * @return the symbolic boolean variable.
     * @throws IllegalStateException if there is no current solver.
     */
    public static SymBoolVariable getSymBoolVariable(String name) {
        SymbolicSolver solver = getSolver();
        if (solver == null) {
            throw new IllegalStateException("There is no current symbolic solver. Configure"
                    + " the trust strategy with a solver" +
                    " before accessing symbolic variables.");
        }
        return solver.getSymBoolVariable(name);
    }

    /**
     * Returns (creating if needed) the symbolic integer variable with the given name.
     *
     * @param name the variable name.
     * @return the symbolic integer variable.
     * @throws IllegalStateException if there is no current solver.
     */
    public static SymIntVariable getSymIntVariable(String name) {
        SymbolicSolver solver = getSolver();
        if (solver == null) {
            throw new IllegalStateException("There is no current symbolic solver. Configure"
                    + " the trust strategy with a solver" +
                    " before accessing symbolic variables.");
        }
        return solver.getSymIntVariable(name);
    }

    /**
     * Returns the current concrete value of the named symbolic integer variable.
     *
     * @param name the variable name.
     * @return the concrete integer value.
     * @throws IllegalStateException if there is no current solver.
     */
    public static int getSymIntVarValue(String name) {
        SymbolicSolver solver = getSolver();
        if (solver == null) {
            throw new IllegalStateException("There is no current symbolic solver. Configure"
                    + " the trust strategy with a solver" +
                    " before accessing symbolic variable values.");
        }
        return solver.getSymIntVarValue(name);
    }

    /**
     * Returns the current concrete value of the named symbolic boolean variable.
     *
     * @param name the variable name.
     * @return the concrete boolean value.
     * @throws IllegalStateException if there is no current solver.
     */
    public static boolean getSymBoolVarValue(String name) {
        SymbolicSolver solver = getSolver();
        if (solver == null) {
            throw new IllegalStateException("There is no current symbolic solver. Configure"
                    + " the trust strategy with a solver" +
                    " before accessing symbolic variable values.");
        }
        return solver.getSymBoolVarValue(name);
    }
}
