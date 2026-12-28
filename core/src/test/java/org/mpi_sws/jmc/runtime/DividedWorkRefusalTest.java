package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcAtomicInteger;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/**
 * A parallel stream is refused also in a JVM whose common pool has no threads, where the caller always
 * does all the work. The size of the pool is set when the JVM starts, so the check runs in a new one.
 */
class DividedWorkRefusalTest {

    /** The program of the new JVM. */
    static final class Child {
        private Child() {}

        public static void main(String[] args) throws Exception {
            String result = "completed";
            try {
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .numIterations(5)
                                        .strategyType("trust")
                                        .reportPath("build/test-results/jmc-report")
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "dividedWork",
                                        () -> {
                                            JmcAtomicInteger count = new JmcAtomicInteger(0);
                                            IntStream.range(0, 2)
                                                    .parallel()
                                                    .forEach(i -> count.incrementAndGet());
                                        }));
            } catch (JmcCheckerException e) {
                result = e.getMessage();
            }
            System.out.println("RESULT " + result);
            System.exit(0);
        }
    }

    @Test
    @Timeout(60)
    void aPoolWithoutThreads() throws Exception {
        File out = Files.createTempFile("divided-work", ".log").toFile();
        out.deleteOnExit();
        Process child =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-Djava.util.concurrent.ForkJoinPool.common.parallelism=0",
                                "-cp",
                                System.getProperty("java.class.path"),
                                Child.class.getName())
                        .redirectErrorStream(true)
                        .redirectOutput(out)
                        .start();
        if (!child.waitFor(40, TimeUnit.SECONDS)) {
            child.destroyForcibly();
        }
        List<String> lines = Files.readAllLines(out.toPath());
        assertEquals(
                "RESULT not supported: code of the program in a parallel stream or another ForkJoinTask",
                lines.stream().filter(line -> line.startsWith("RESULT ")).findFirst().orElse(lines.toString()));
    }
}
