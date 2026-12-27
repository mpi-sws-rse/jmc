package org.mpi_sws.jmc.test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;

import java.io.File;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** The agent copies the JMC runtime jar into the temporary directory, and deletes the copy when the JVM ends. */
@JmcIgnoreInstrumentation
public class AgentJarCopyTest {

    /** Runs in a JVM of its own; its exit code is 10 plus the number of copies while it runs. */
    @JmcIgnoreInstrumentation
    public static final class Main {
        public static void main(String[] args) {
            System.exit(10 + copies(new File(System.getProperty("java.io.tmpdir"))));
        }
    }

    private static int copies(File directory) {
        return directory.list((d, name) -> name.startsWith("jmc-runtime")).length;
    }

    /** The launcher ends with 1 if the JVM does not start, so that is no answer. */
    @Test
    void theCopyIsDeletedWhenTheJvmEnds(@TempDir Path directory) throws Exception {
        String agent = ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(a -> a.startsWith("-javaagent:") && a.contains("jmcRuntimeJarPath")).findFirst()
                .orElseThrow(() -> new AssertionError("this test needs a JVM with the agent"));
        Process jvm = new ProcessBuilder(
                        System.getProperty("java.home") + "/bin/java", agent, "-Djava.io.tmpdir=" + directory,
                        "-cp", System.getProperty("java.class.path"), Main.class.getName())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(jvm.waitFor(120, TimeUnit.SECONDS), "the JVM ends");
            assertEquals(11, jvm.exitValue(), "one copy while the JVM runs");
            assertEquals(0, copies(directory.toFile()), "copies after its end");
        } finally {
            jvm.destroyForcibly();
        }
    }
}
