package org.mpi_sws.jmc.test.jmt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * The strategy {@code jmt} on programs whose failing execution needs a racy read to take a
 * write while the accesses of a volatile field are in the other order.
 *
 * <p>For a field of type int the strategy finds the failure. For a field of reference type it
 * does not: the read has to wait until the object exists in the run, and the wait excludes the
 * failing order. This is a limit of the strategy, and these tests state it: such a check finds
 * no failure and its report says that it is incomplete, with the reason.
 */
@JmcIgnoreInstrumentation
public class JmtWaitingPinnedReadTest {
    private static final String WAITED =
            "the strategy jmt made a read wait for an object that the run had not yet written,"
                    + " so executions may be missing";

    private static JmcModelCheckerReport check(
            String strategy, JmcFunctionalTestTarget.Target program) throws Exception {
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(10000)
                        .seed(1L)
                        .build();
        return new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("waiting-read", program));
    }

    private static void fails(String strategy, JmcFunctionalTestTarget.Target program) {
        assertThrows(JmcCheckerException.class, () -> check(strategy, program), strategy);
    }

    private static void incomplete(String strategy, JmcFunctionalTestTarget.Target program)
            throws Exception {
        JmcModelCheckerReport report = check(strategy, program);
        assertNull(report.getErrorMessage(), strategy);
        assertEquals(WAITED, report.getIncomplete(), strategy);
    }

    @Test
    public void anIntReadBeforeAVolatileReadTakesTheWrite() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            fails(strategy, () -> new JmtWaitingPinnedReadProgram().readThenVolatileRead(false));
        }
    }

    @Test
    public void anIntReadBeforeAVolatileWriteTakesTheWrite() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            fails(strategy, () -> new JmtWaitingPinnedReadProgram().readThenVolatileWrite(false));
        }
    }

    /** The limit: the failing execution is not found, and the report says incomplete. */
    @Test
    public void anObjectReadBeforeAVolatileReadIsReportedAsIncomplete() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            incomplete(
                    strategy, () -> new JmtWaitingPinnedReadProgram().readThenVolatileRead(true));
        }
    }

    /** The limit: the failing execution is not found, and the report says incomplete. */
    @Test
    public void anObjectReadBeforeAVolatileWriteIsReportedAsIncomplete() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            incomplete(
                    strategy, () -> new JmtWaitingPinnedReadProgram().readThenVolatileWrite(true));
        }
    }

    /** The variant that performs one run per execution takes no such value and waits for none. */
    @Test
    public void theVariantWithoutSuchReadsIsNotIncomplete() throws Exception {
        JmcModelCheckerReport report =
                check(
                        "jmt-well-behaved",
                        () -> new JmtWaitingPinnedReadProgram().readThenVolatileRead(true));
        assertNull(report.getErrorMessage());
        assertNull(report.getIncomplete());
    }

    /**
     * Without an access of a volatile field and without a lock the wait excludes no execution,
     * but the strategy does not tell these checks apart: a racy read of an object that has to
     * wait makes the check incomplete here too. With a field of type int it is complete.
     */
    @Test
    public void aRacyObjectReadWithoutVolatileAccessesIsIncompleteToo() throws Exception {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            JmcModelCheckerReport number =
                    check(strategy, () -> new JmtWaitingPinnedReadProgram().readAndWrite(false));
            assertNull(number.getErrorMessage(), strategy);
            assertNull(number.getIncomplete(), strategy);
            incomplete(strategy, () -> new JmtWaitingPinnedReadProgram().readAndWrite(true));
        }
    }

    /** The reason of one check does not stay for the next check of the same virtual machine. */
    @Test
    public void aCheckAfterAnIncompleteOneIsNotIncomplete() throws Exception {
        incomplete("jmt", () -> new JmtWaitingPinnedReadProgram().readAndWrite(true));
        JmcModelCheckerReport next =
                check("jmt", () -> new JmtWaitingPinnedReadProgram().readAndWrite(false));
        assertNull(next.getErrorMessage());
        assertNull(next.getIncomplete());
    }

    /**
     * A failure that the strategy finds in a run in which a read has waited for an object ends
     * the check as a failure: that the check may have missed other executions does not hide it.
     */
    @Test
    public void aFailureFoundThroughAReadThatWaitedIsReported() {
        for (String strategy : new String[] {"jmt", "jmt-blocked"}) {
            fails(
                    strategy,
                    () -> new JmtWaitingPinnedReadProgram().eachReadsTheLaterWriteOfTheOther());
        }
    }
}
