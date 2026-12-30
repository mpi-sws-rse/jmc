package org.mpi_sws.jmc.strategies.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;

/** The outcome of a failed check, by the exception with which it failed. */
class MpOutcomeTest {

    private static final JmcUnsupportedFeatureException REFUSAL =
            new JmcUnsupportedFeatureException("not supported: a call");

    private static MpOutcome ofAProcess(Throwable cause) {
        return MpOutcome.ofFailure(
                MpFailureKind.PROCESS, MainWatch.Seen.NONE, new JmcCheckerException("failed", cause));
    }

    @Test
    void refusal() {
        assertEquals(MpOutcome.REFUSED, ofAProcess(REFUSAL));
        assertEquals(MpOutcome.REFUSED, MpOutcome.ofFailure(null, MainWatch.Seen.PROGRAM, REFUSAL));
    }

    @Test
    void failureOfTheProgram() {
        assertEquals(MpOutcome.VIOLATION, ofAProcess(new AssertionError("wrong")));
        assertEquals(MpOutcome.VIOLATION, ofAProcess(null));
    }

    /** The program has kept a refusal from before the check, and gives it as the reason of its own failure. */
    @Test
    void failureOfTheProgramThatNamesARefusal() {
        assertEquals(MpOutcome.VIOLATION, ofAProcess(new AssertionError("wrong", REFUSAL)));
    }

    /** The cause of an exception of the program is code of the program. */
    @Test
    void causeIsNotAsked() {
        AssertionError odd = new AssertionError("wrong") {
            @Override
            public synchronized Throwable getCause() {
                throw new IllegalStateException("asked");
            }
        };
        assertEquals(MpOutcome.VIOLATION, ofAProcess(odd));
    }
}
