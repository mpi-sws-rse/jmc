package org.mpi_sws.jmc.api.symbolic.integer;

import org.sosy_lab.java_smt.api.NumeralFormula;


/**
 * A symbolic integer variable known to the solver: a JavaSMT integer formula paired with a concrete
 * value.
 *
 * <p>These live in a prover context's variable map. The solver gives the variable a first concrete
 * value, which follows the seed of the check, and later overwrites it by that of its model (see
 * {@code IncrementalSolver.updateModel}), so every symbolic integer has a concrete witness for
 * concolic evaluation. Not to be confused with {@code SymbolicInteger}, the user-facing value type.
 */
public class SymIntVariable {

    /**
     * The symbolic variable representing an integer
     */
    private NumeralFormula.IntegerFormula var;

    /**
     * The concrete value assigned to the symbolic integer variable
     */
    public int value;

    /**
     * Constructor to create a symbolic integer variable with a given symbolic formula.
     *
     * @param var the symbolic integer formula
     * @param value the first concrete value
     */
    public SymIntVariable(NumeralFormula.IntegerFormula var, int value) {
        this.var = var;
        this.value = value;
    }

    /**
     * Gets the symbolic integer formula.
     *
     * @return the symbolic integer formula
     */
    public NumeralFormula.IntegerFormula getVar() {
        return var;
    }

    /**
     * Sets the symbolic integer formula.
     *
     * @param var the symbolic integer formula to set
     */
    public void setVar(NumeralFormula.IntegerFormula var) {
        this.var = var;
    }

    /**
     * Sets the concrete value assigned to the symbolic integer variable.
     *
     * @param value the concrete value to set
     */
    public void setValue(int value) {
        this.value = value;
    }

    /**
     * Gets the concrete value assigned to the symbolic integer variable.
     *
     * @return the concrete value
     */
    public int getValue() {
        return value;
    }

    /**
     * Creates a deep copy of the SymIntVariable.
     *
     * @return a deep copy of the SymIntVariable
     */
    public SymIntVariable clone() {
        return new SymIntVariable(this.var, this.value);
    }
}
