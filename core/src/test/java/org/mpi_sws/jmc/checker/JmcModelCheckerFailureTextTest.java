package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;

/**
 * Tests of {@link JmcModelChecker#check} on an assertion failure whose text is code of the
 * program. The checker asks for the text while the run is live, and a strategy can halt the
 * text, for example if it waits for a monitor that no thread gives back. The check then still
 * ends with the failure of the program.
 *
 * <p>The tests run a target without concurrency with the strategy {@code random}. Nothing
 * halts the text there: the failure throws the halt itself. No agent is needed.
 */
class JmcModelCheckerFailureTextTest {

    /** An assertion failure whose text is halted as long as the check runs. */
    private static final class HaltedText extends AssertionError {
        private final transient RuntimeException halt;
        transient volatile boolean live = true;
        transient volatile int asked;

        HaltedText(RuntimeException halt) {
            this.halt = halt;
        }

        @Override
        public String getMessage() {
            if (live) {
                asked++;
                throw halt;
            }
            return "text after the check";
        }
    }

    /** An assertion failure whose text returns: another string each time, or always null. */
    private static final class CountedText extends AssertionError {
        private final transient boolean empty;
        transient volatile boolean live = true;
        transient volatile int asked;

        CountedText(boolean empty) {
            this.empty = empty;
        }

        @Override
        public String getMessage() {
            if (!live) {
                return "text after the check";
            }
            asked++;
            return empty ? null : "text " + asked;
        }
    }

    private static JmcCheckerConfiguration config() throws Exception {
        return new JmcCheckerConfiguration.Builder()
                .strategyType("random")
                .seed(1L)
                .numIterations(3)
                .build();
    }

    /** Runs a check of a target that fails with the given failure in its first run. */
    private static JmcCheckerException checkOf(AssertionError failure) throws Exception {
        try {
            new JmcModelChecker(config())
                    .check(
                            new JmcFunctionalTestTarget(
                                    "failure-text",
                                    () -> {
                                        throw failure;
                                    }));
            return null;
        } catch (JmcCheckerException e) {
            return e;
        } finally {
            if (failure instanceof HaltedText) {
                ((HaltedText) failure).live = false;
            }
            if (failure instanceof CountedText) {
                ((CountedText) failure).live = false;
            }
        }
    }

    private static void reportsTheFailureByItsClass(RuntimeException halt) throws Exception {
        HaltedText failure = new HaltedText(halt);
        JmcCheckerException thrown = checkOf(failure);
        assertTrue(thrown != null, "the check reported no failure");
        assertSame(
                failure,
                thrown.getCause(),
                "reported in place of the failure of the program: " + thrown.getMessage());
        assertEquals(
                "Assertion error in iteration 0: " + HaltedText.class.getName(),
                thrown.getMessage());
        assertEquals(1, failure.asked, "times the text was asked for");
    }

    /** The run is ended while the text of the failure waits: the failure is reported. */
    @Test
    void failureWhoseTextIsHaltedWithTheRunIsReported() throws Exception {
        reportsTheFailureByItsClass(HaltExecutionException.reexecutionNeeded());
    }

    /** The task is halted while the text of the failure waits: the failure is reported. */
    @Test
    void failureWhoseTextIsHaltedWithItsTaskIsReported() throws Exception {
        reportsTheFailureByItsClass(HaltTaskException.blocked(0L));
    }

    /** A failure whose text returns is reported with that text, as before. */
    @Test
    void failureWithATextThatReturnsIsReportedWithItsText() throws Exception {
        AssertionError failure = new AssertionError("plain text");
        JmcCheckerException thrown = checkOf(failure);
        assertTrue(thrown != null, "the check reported no failure");
        assertSame(failure, thrown.getCause());
        assertEquals("Assertion error in iteration 0: plain text", thrown.getMessage());
    }

    /**
     * A text that returns is asked for once, and the check reports what that call returned. If
     * the text were asked for again, the messages of one failure could differ from each other.
     */
    @Test
    void textThatReturnsIsAskedForOnce() throws Exception {
        CountedText failure = new CountedText(false);
        JmcCheckerException thrown = checkOf(failure);
        assertTrue(thrown != null, "the check reported no failure");
        assertSame(failure, thrown.getCause());
        assertEquals("Assertion error in iteration 0: text 1", thrown.getMessage());
        assertEquals(1, failure.asked, "times the text was asked for");
    }

    /** A failure without a text is reported as before, not by its class. */
    @Test
    void failureWithoutATextIsReportedWithoutOne() throws Exception {
        CountedText failure = new CountedText(true);
        JmcCheckerException thrown = checkOf(failure);
        assertTrue(thrown != null, "the check reported no failure");
        assertSame(failure, thrown.getCause());
        assertEquals("Assertion error in iteration 0: null", thrown.getMessage());
    }
}
