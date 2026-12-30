package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A JVM of its own in which JMC finds the heap nearly full after the first execution ({@link
 * JmcModelChecker#HEAP_PROPERTY}).
 *
 * <p>The property alone does this; nothing fills the heap. The limit is 1 % of 256 MB, less than what JMC's own classes
 * and objects take, and with a limit of up to 10 % it does not matter what a collection frees. {@code -Xmx} is given
 * because the limit is a part of the greatest heap, which otherwise depends on the memory of the machine.
 */
public final class HeapStopJvm {

    /** JMC stops each check after its first execution. */
    public static final String STOPPED = "1";
    /** JMC does not look at the heap. */
    public static final String OFF = "0";

    /** Begins JMC's warning. */
    private static final String WARNING = "The heap is nearly full after ";

    private HeapStopJvm() {}

    /**
     * Runs a class and checks how often JMC has stopped a check.
     *
     * @param main the class
     * @param percent {@link #STOPPED} or {@link #OFF}
     * @param directory for the output and the reports
     * @param args the arguments of the class
     * @return the output
     * @throws Exception if the JVM cannot be started
     */
    public static String run(Class<?> main, String percent, Path directory, String... args) throws Exception {
        Path out = directory.resolve("out-" + percent);
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea", "-Xmx256m",
                "-D" + JmcModelChecker.HEAP_PROPERTY + "=" + percent, "-cp", System.getProperty("java.class.path"),
                main.getName(), directory.resolve("report-" + percent).toString()));
        command.addAll(List.of(args));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(10, TimeUnit.MINUTES), "the child does not end");
        } finally {
            p.destroyForcibly().waitFor();
        }
        String text = Files.readString(out).replace(System.lineSeparator(), "\n");
        System.out.println("HEAP-STOP " + main.getName() + " " + percent + " " + List.of(args) + "\n" + text);
        List<String> warnings = text.lines().filter(l -> l.contains(WARNING)).toList();
        assertEquals(percent.equals(OFF) ? 0 : 1, warnings.size(), text);
        assertTrue(warnings.stream().allMatch(l -> l.contains(" WARN ") && l.contains(WARNING + "1 iterations ")),
                text);
        return text;
    }

    /**
     * The one line of the output that begins so.
     *
     * @param text the output
     * @param begin the first word
     * @return the line
     */
    public static String line(String text, String begin) {
        List<String> lines = text.lines().filter(l -> l.startsWith(begin)).toList();
        assertEquals(1, lines.size(), text);
        return lines.get(0);
    }
}
