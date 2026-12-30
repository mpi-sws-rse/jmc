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
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/**
 * A parallel stream is refused also if the common pool has no threads and the caller does all the work.
 * Each check runs in a new JVM: the size of the pool is set when the JVM starts, and an earlier test can
 * have left threads in it.
 */
class DividedWorkRefusalTest {

    /** The program of the new JVM. */
    static final class Child {
        private Child() {}

        public static void main(String[] args) throws Exception {
            String result =
                    args[0].equals("other")
                            ? new ForkJoinPool(1).submit(Child::check).get()
                            : check();
            System.out.println("RESULT " + result);
            System.exit(0);
        }

        private static String check() throws Exception {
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
                return e.getMessage();
            }
            return "completed";
        }
    }

    @Test
    @Timeout(60)
    void aPoolWithoutThreads() throws Exception {
        assertRefused("0", "main");
    }

    /** The parts go to the pool of the thread that runs the check. */
    @Test
    @Timeout(60)
    void aCheckOnAThreadOfAnotherPool() throws Exception {
        assertRefused("3", "other");
    }

    private static void assertRefused(String parallelism, String pool) throws Exception {
        File out = Files.createTempFile("divided-work", ".log").toFile();
        out.deleteOnExit();
        Process child =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-Djava.util.concurrent.ForkJoinPool.common.parallelism=" + parallelism,
                                "-cp",
                                System.getProperty("java.class.path"),
                                Child.class.getName(),
                                pool)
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
