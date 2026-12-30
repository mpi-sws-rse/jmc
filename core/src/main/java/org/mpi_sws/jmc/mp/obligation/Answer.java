package org.mpi_sws.jmc.mp.obligation;

/** The answer of {@link ObligationRunner} for one obligation and for all together. Only one of them is a success. */
public enum Answer {
    /** Every execution of the bounded program was explored and checked, and every check succeeded. */
    PROVED_UNDER_THE_ASSUMPTIONS,
    /**
     * An execution from an instance of the template ends with a failed assertion or outside all templates. No bug of
     * the program: the instance may be unreachable.
     */
    FAILED,
    /** The solver did not decide a question or failed, or a limit was reached. */
    UNKNOWN,
    /** The program or a template is outside the supported fragment, or the engine refused a step. */
    UNSUPPORTED,
    /** The constraint of the template has no solution: there was nothing to check. Probably a mistake. */
    EMPTY_TEMPLATE,
    /** A cross-check of the tool failed. The result says nothing about the program or the templates. */
    INTERNAL_ERROR;

    /** What {@link #PROVED_UNDER_THE_ASSUMPTIONS} assumes and nothing checks; part of its text. */
    public static final String ASSUMPTION =
            "assuming that the code of every process is a deterministic function of its arguments and does not"
            + " branch on the structure of a term (checked: the code of the program can only call what is on"
            + " JMC's list of functions of the JDK and of JMC, and the runs showed no event, refused call, new"
            + " thread or different result; not checked: JMC's own code, the structure of a term compared through"
            + " a collection or a type that does not show it, as in List.contains, Objects.equals or the equals"
            + " of a record, state in a field or a mutable object, such as an array in a final field, objects"
            + " that other code puts into a static field, work given to an older thread, a class loader that"
            + " gives a wrong class file with the right names, the limits of stack, memory and the size of"
            + " numbers, and a result that differs only between calls with a different state, answer or outcome)";

    /** The name; for {@link #PROVED_UNDER_THE_ASSUMPTIONS} "PROVED, " and the {@link #ASSUMPTION}. */
    @Override
    public String toString() {
        return this == PROVED_UNDER_THE_ASSUMPTIONS ? "PROVED, " + ASSUMPTION : name();
    }
}
