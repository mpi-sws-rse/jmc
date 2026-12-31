package org.mpi_sws.jmc.runtime;

import org.mpi_sws.jmc.strategies.SchedulingStrategy;

/** What the agent calls before the program gets random numbers of Java that no seed of the program determines. */
public final class JmcRandomNumbers {

    /** What a check of a program with random identifiers does not cover. */
    static final String IDS =
            "The program uses UUID.randomUUID(); the result assumes that the values of random UUIDs do not matter.";

    /** The same as a clause of the line that gives the result. */
    static final String IDS_ASSUMPTION = "the values of random UUIDs do not matter";

    private JmcRandomNumbers() {}

    /**
     * Refuses a call under a strategy that repeats executions. In a static initializer that JMC runs again at the
     * start of an execution, the call is refused only if the execution uses what the initializer has made: the class
     * can be one that only an earlier check or test has used.
     *
     * @param name the name of the call
     */
    public static void beforeUnseeded(String name) {
        // A thread that JMC does not control is refused as such.
        if (repeats() && !JmcRuntime.isUncontrolled()) {
            String refusal =
                    name
                            + ": its random numbers differ in each execution, and the strategy has to repeat"
                            + " executions; use a java.util.Random with a fixed seed";
            if (!StaticInitOrder.randomNumbersAgain(refusal)) {
                JmcRefusal.refuse(refusal);
            }
        }
    }

    /** Notes the assumption about random identifiers under a strategy that repeats executions. */
    public static void beforeRandomId() {
        if (repeats()) {
            CheckLimits.note(IDS);
            CheckAssumptions.note(IDS_ASSUMPTION);
        }
    }

    /** Whether the calling thread is in an execution of a strategy that repeats executions. */
    static boolean repeats() {
        if (!JmcRefusal.inACheck() || JmcRuntime.isBetweenExecutions()) {
            return false;
        }
        SchedulingStrategy strategy = JmcRuntime.strategy();
        return strategy != null && strategy.repeatsExecutions();
    }
}
