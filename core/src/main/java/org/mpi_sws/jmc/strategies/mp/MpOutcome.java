package org.mpi_sws.jmc.strategies.mp;

import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;

/**
 * How a message-passing run that did not end normally ended, as the launcher's exit status reports it.
 */
public enum MpOutcome {
    /** The program failed: a failed assertion or an exception in a process or in main, a receive guard that threw. */
    VIOLATION,
    /** The run was refused: a broken rule, an unsupported model or value, a misuse of the API, an unwritable file. */
    REFUSED,
    /** The run did not finish: a timeout, an execution with too many events, an unfinished exploration, lost workers. */
    INCOMPLETE;

    /**
     * The outcome of a run whose check failed.
     *
     * @param kind the strategy's kind of the run's first fault, or {@code null}
     * @param main what main's body threw
     * @param failure what the check threw
     * @return {@link #REFUSED} when the check failed with a refusal, also of a call in a process or in main, whose
     *     code then failed too; else {@link #VIOLATION} when a process failed; {@link #INCOMPLETE} when the
     *     execution was ended for its number of events, whatever main made of that; {@link #VIOLATION} when main's
     *     own code failed; {@link #REFUSED} otherwise (a broken rule, a misuse of the API, or a failure of the
     *     checker itself)
     */
    public static MpOutcome ofFailure(MpFailureKind kind, MainWatch.Seen main, Throwable failure) {
        if (isRefusal(failure)) {
            return REFUSED;
        }
        if (kind != MpFailureKind.PROCESS && JmcRuntime.boundMessage() != null) {
            return INCOMPLETE;
        }
        return kind == MpFailureKind.PROCESS || main == MainWatch.Seen.PROGRAM ? VIOLATION : REFUSED;
    }

    /**
     * Whether the check failed with a refusal. An exception of the program is not asked for its cause: that is
     * code of the program, and one that wraps an older refusal is a failure of the program all the same.
     */
    private static boolean isRefusal(Throwable failure) {
        Throwable t = failure;
        while (t instanceof JmcCheckerException || t instanceof HaltCheckerException
                || t instanceof HaltExecutionException) {
            t = t.getCause();
        }
        return t instanceof JmcUnsupportedFeatureException || t instanceof JmcUnsupportedEventException;
    }
}
