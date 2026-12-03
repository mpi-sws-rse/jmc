package org.mpi_sws.jmc.api.util.statements;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpThread;

/**
 * A failed {@link JmcAssert#check(boolean, String)} outside a message-passing run must throw its own
 * {@link AssertionError} even when {@link MpThread#VIRTUAL_THREADS_PROPERTY} is set on a JDK without virtual threads,
 * where loading {@link MpThread} fails by design. Run in a child JVM of the same JDK, since the property is read when
 * {@code MpThread} loads; skipped on a JDK that has virtual threads.
 */
class JmcAssertVirtualFlagTest {

    @Test
    void failedCheck_throwsItsAssertion_withTheVirtualFlagOnAJdkWithout() throws Exception {
        Assumptions.assumeTrue(Runtime.version().feature() < 21, "this JDK has virtual threads");
        String javaBin = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Path log = Files.createTempFile("jmc-assert-flag", ".out");
        Process child = new ProcessBuilder(javaBin, "-D" + MpThread.VIRTUAL_THREADS_PROPERTY + "=true", "-cp",
                System.getProperty("java.class.path"), FailACheck.class.getName())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            child.getOutputStream().close();
            assertTrue(child.waitFor(60, TimeUnit.SECONDS), "the child JVM must end within 60 s");
        } finally {
            child.destroyForcibly();
        }
        String out = Files.readString(log, StandardCharsets.UTF_8);
        List<String> result = out.lines().filter(l -> l.startsWith("thrown: ")).toList();
        assertEquals(List.of("thrown: java.lang.AssertionError: the check failed"), result, out);
    }

    /** The child JVM: fails one check, with no JMC runtime set up, and prints what it threw. */
    static final class FailACheck {
        public static void main(String[] args) {
            try {
                JmcAssert.check(false, "the check failed");
                System.out.println("thrown: nothing");
            } catch (Throwable t) {
                System.out.println("thrown: " + t);
            }
        }
    }
}
