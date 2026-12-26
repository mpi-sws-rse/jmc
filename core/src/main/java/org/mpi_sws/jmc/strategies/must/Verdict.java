package org.mpi_sws.jmc.strategies.must;

/**
 * The verdict of a {@link CutoffRun}. It holds names and numbers only, no object of the program.
 *
 * @param kind the verdict
 * @param reason why it is unknown; {@code null} for the other two
 * @param process the task id of the process concerned, 0 for none
 * @param failureClass the class name of the throwable concerned, or {@code null}
 * @param detail a text for the user, possibly empty
 */
public record Verdict(Kind kind, Reason reason, long process, String failureClass, String detail) {

    /** The three verdicts. */
    public enum Kind { SAFE, UNSAFE, UNKNOWN }

    /** Why a run is inconclusive. */
    public enum Reason {
        /** A limit of the options passed. */
        TIME,
        /** An execution needs more events than the options allow (DESIGN-A 4.5, 4.8 (13)). */
        BUDGET,
        /** Threads of processes did not end after their iteration, or JMC's own did not end after the check. */
        CLEANUP,
        /** A callback was still inside the strategy at the reset of its iteration. */
        LATE_CALLBACK,
        /** Another check runs in this JVM. */
        FOREIGN_CHECK,
        /** An event that the message-passing API does not raise. */
        FOREIGN_EVENT,
        /** An event or a call by a thread that is not the running process. */
        CALLER,
        /** A call of JMC's API failed in a process or in the initialiser, or a body was not entered. */
        TOOL,
        /** A process ended by a control-flow exception of JMC or by an error of the JVM. */
        CONTROL,
        /** A process received an answer that the strategy had not given. */
        DELIVERY,
        /** A scheduling step of the runtime failed during an iteration; the cause is not known here. */
        SCHEDULER,
        /** The process harness failed. */
        HARNESS,
        /** The program used a class of JMC's runtime directly. */
        DIRECT_ENTRY,
        /** A process claimed to be left over from an iteration that was not over. */
        LEFTOVER,
        /** A process ended by a {@code LinkageError}; it may concern a class of JMC, so it is never UNSAFE. */
        LINKAGE,
        /** A process failed by a throwable of no declared kind. */
        UNDECLARED_FAILURE,
        /** The initialiser threw. */
        INIT_FAILED,
        /** The program uses an operation that is not supported. */
        REFUSED,
        /** Program code that the strategy evaluates threw or called JMC. */
        EVALUATION,
        /**
         * A process did not do in a re-execution what it did before, or a guard rejects a message it accepted before:
         * the process is not a function of its answers, or the guard not one of the message.
         */
        DRIFT,
        /** Two states of the program that a cutoff test must take for equal have different next actions. */
        DECLARATION,
        /** The strategy or the checker did something unexpected. */
        ENGINE,
        /** The check ended, but not every condition of {@link CutoffRun.Certificate} holds. */
        INCOMPLETE,
        /** The run had a Java agent, so its failures cannot be attributed. */
        ISOLATION_RUN
    }

    static Verdict safe() {
        return new Verdict(Kind.SAFE, null, 0, null, "");
    }

    static Verdict unsafe(long process, String failureClass) {
        return new Verdict(Kind.UNSAFE, null, process, failureClass, "");
    }

    static Verdict unknown(Reason reason, String detail) {
        return new Verdict(Kind.UNKNOWN, reason, 0, null, detail);
    }

    static Verdict unknown(Reason reason, long process, String failureClass, String detail) {
        return new Verdict(Kind.UNKNOWN, reason, process, failureClass, detail);
    }
}
