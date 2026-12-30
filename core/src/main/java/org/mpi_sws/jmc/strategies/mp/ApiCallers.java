package org.mpi_sws.jmc.strategies.mp;

/**
 * Tells the control of a cutoff run about calls of JMC's API that raise no event, so that a call by a thread that is no
 * process is seen all the same. Without a cutoff run in this JVM, {@link #note} reads one field and does nothing; it
 * initialises no other class of JMC.
 *
 * <p>Public because the callers are in other packages; it is not for programs.
 */
public final class ApiCallers {

    /** The control of the one cutoff run of this JVM; never cleared. */
    private static volatile TrustedFailures run;

    private ApiCallers() {}

    /**
     * From now on calls are told to this strategy.
     *
     * @param strategy the control of the run that begins
     */
    public static void watch(TrustedFailures strategy) {
        run = strategy;
    }

    /** The calling thread calls JMC. Never throws for a reason of the program, and changes nothing for a process. */
    public static void note() {
        TrustedFailures s = run;
        if (s != null) {
            s.noteCaller();
        }
    }

    /**
     * JMC refuses an operation of the program in the running check, whichever thread calls. To be called before the
     * program can go on, and before another thread can see that something was refused. Reads one field without a
     * cutoff run, never throws, and does not ask the runtime for the current task.
     *
     * <p>The field is read once: the refusal goes to the run that watched at that moment, also if its check ends
     * meanwhile. For one that comes after the result of that run see {@code RunControl.noteRefusal}.
     *
     * @param refusal the text of the refusal
     */
    public static void noteRefusal(String refusal) {
        TrustedFailures s = run;
        if (s != null) {
            s.noteRefusal(refusal);
        }
    }

    /** A call of JMC found that no task has control. If that is inside a guard, equals or hashCode, the run is told. */
    public static void noteEvaluation() {
        TrustedFailures s = run;
        if (s != null) {
            s.refuseCallInEvaluation();
        }
    }
}
