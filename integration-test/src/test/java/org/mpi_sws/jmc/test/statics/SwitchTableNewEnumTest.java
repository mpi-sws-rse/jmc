package org.mpi_sws.jmc.test.statics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mpi_sws.jmc.test.statics.StaticChecks.observe;

import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

/**
 * As {@link SwitchTableTest}, for a first switch that also makes the first use of an enum whose
 * constructor makes steps, under trust.
 *
 * <p>The JVM lets no other thread use the enum while its initialiser runs. Trust does not follow
 * the calls that tell of an initialiser, and without managed static initialisation it can give the
 * turn to a thread that then waits for the JVM for ever. A check that hangs still runs after the
 * time limit has failed its test, and the JVM refuses every later one. So the test has a class of
 * its own, and runs only if the system property {@code jmc.test.measureStatics} is {@code true}, in
 * a JVM that has no other test to run after it.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class SwitchTableNewEnumTest {

    /** The check has to end: with the result of Java, or saying that it has none. */
    @Test
    void enumThatWorksUnderTrust() throws Exception {
        assumeTrue(
                Boolean.getBoolean("jmc.test.measureStatics"),
                "the check can hang, and would keep every later one out of this JVM");
        Supplier<Integer> program = SwitchTableTest.program(SwitchTableWorkingEnum.class);
        try {
            List<Integer> seen = observe("trust", 5, program);
            assertEquals(Set.of(12), new TreeSet<>(seen));
        } catch (JmcCheckerException e) {
            String message = String.valueOf(e.getMessage());
            assertTrue(
                    message.startsWith("not supported: ")
                            || message.startsWith("This is no result about the program"),
                    message);
        }
    }
}
