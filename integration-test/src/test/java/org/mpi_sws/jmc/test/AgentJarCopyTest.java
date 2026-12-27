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

    /** Runs in a JVM of its own; its exit code is the number of copies while it runs. */
    @JmcIgnoreInstrumentation
    public static final class Main {
        public static void main(String[] args) {
            System.exit(copies(new File(System.getProperty("java.io.tmpdir"))));
        }
    }

    private static int copies(File directory) {
        return directory.list((d, name) -> name.startsWith("jmc-runtime")).length;
    }

    @Test
    void theCopyIsDeletedWhenTheJvmEnds(@TempDir Path directory) throws Exception {
        String agent = ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
                .filter(a -> a.startsWith("-javaagent:") && a.contains("jmcRuntimeJarPath")).findFirst().orElseThrow();
        Process jvm = new ProcessBuilder(
                        System.getProperty("java.home") + "/bin/java", agent, "-Djava.io.tmpdir=" + directory,
                        "-cp", System.getProperty("java.class.path"), Main.class.getName())
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(jvm.waitFor(120, TimeUnit.SECONDS), "the JVM ends");
            assertEquals(1, jvm.exitValue(), "one copy while the JVM runs");
            assertEquals(0, copies(directory.toFile()), "copies after its end");
        } finally {
            jvm.destroyForcibly();
        }
    }
}
