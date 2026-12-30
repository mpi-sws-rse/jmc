package org.mpi_sws.jmc.strategies;

/**
 * What a strategy needs when each execution initializes a class at its first use, in the task that uses it first (the
 * agent option {@code jmcManagedStatics}).
 */
public enum StaticInitRules {

    /** The strategy is not known to handle it: such an initialization is refused. */
    NONE,

    /**
     * The strategy runs one execution after the other and compares none of them. An initialization is part of the task
     * that uses the class first, whichever it is; the other uses come later in the same execution.
     */
    ORDERED,

    /**
     * The strategy derives executions from others, so what a task does must not depend on the other tasks in a way that
     * no event shows. A class that is first used while there are several tasks belongs to the task that has used it: a
     * use by another one is refused.
     */
    SAME_EVENTS
}
