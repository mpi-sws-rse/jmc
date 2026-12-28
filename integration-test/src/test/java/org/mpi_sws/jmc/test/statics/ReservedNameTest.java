package org.mpi_sws.jmc.test.statics;

import static org.mpi_sws.jmc.test.statics.StaticChecks.assertRefused;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

/**
 * A class of the program with a method name that JMC reserves for the code it generates. The agent
 * does not instrument the class, and says so in every later check of the JVM. So this test needs a
 * JVM of its own.
 *
 * <p>The test is skipped if the agent of the JVM does not manage static initialisation.
 */
@JmcIgnoreInstrumentation
@Timeout(value = 60, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
public class ReservedNameTest {

    /** Java returns 5. The check is refused, and does not go on with another value. */
    @Test
    void reservedMethodNameIsRefused() {
        StaticChecks.assumeManagedStatics();
        assertRefused(
                "random",
                ReservedNameProgram::get$unsynchronized,
                "class "
                        + ReservedNameProgram.class.getName()
                        + " could not be instrumented");
    }
}
