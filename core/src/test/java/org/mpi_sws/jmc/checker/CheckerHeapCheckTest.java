package org.mpi_sws.jmc.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.SchedulingStrategyConfiguration;
import org.mpi_sws.jmc.strategies.SchedulingStrategyFactory;
import org.mpi_sws.jmc.strategies.state.StateStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategy;
import org.mpi_sws.jmc.strategies.trust.MeasureGraphCoverageStrategyConfig;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The checker ends a check when the heap of the JVM is nearly full, between two iterations, and the report says that
 * the check is incomplete and why. Each check runs in a JVM of its own with a heap of 128 MB, under {@code must},
 * which does not watch the heap itself.
 *
 * <p>The programs make 12 or 8 choices with two answers, which gives 4,096 or 256 executions. What fills the heap is
 * memory that the program holds on to, one megabyte per execution: the checker looks at the whole heap and does not
 * tell whose objects fill it. How many executions fit is not fixed: a block of one megabyte takes more than a
 * megabyte of a heap that is divided into regions, so the rows ask only for a number between 16 and 128.
 */
class CheckerHeapCheckTest {

    private static String probe(String... arguments) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add(System.getProperty("java.home") + File.separator + "bin" + File.separator + "java");
        cmd.add("-Xmx128m");
        for (String a : arguments) {
            if (a.startsWith("-D")) {
                cmd.add(a);
            }
        }
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add(HeapCheckProbe.class.getName());
        for (String a : arguments) {
            if (!a.startsWith("-D")) {
                cmd.add(a);
            }
        }
        Path log = Files.createTempFile(Path.of(System.getProperty("java.io.tmpdir")), "heap-check-", ".txt");
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        boolean done = p.waitFor(300, TimeUnit.SECONDS);
        if (!done) {
            p.destroyForcibly();
        }
        String text = Files.readString(log, StandardCharsets.UTF_8);
        Files.deleteIfExists(log);
        System.out.println("HEAPCHECK " + String.join(" ", arguments) + " rc=" + (done ? p.exitValue() : "timeout"));
        text.lines().filter(l -> l.matches("^(maxMemory|TOTAL|ERROR|INCOMPLETE|THROWN|MILLIS|DONE).*"))
                .forEach(l -> System.out.println("HEAPCHECK   " + l));
        assertTrue(done, "the check ended");
        // No line is asked for at the end: a JVM whose heap is full may not get as far as printing one.
        assertTrue(text.contains("maxMemory 128 MB"), text);
        return text;
    }

    private static int total(String text) {
        Matcher m = Pattern.compile("TOTAL=(\\d+)").matcher(text);
        assertTrue(m.find(), text);
        return Integer.parseInt(m.group(1));
    }

    /** One megabyte kept per execution, 4,096 executions, 128 MB: the check ends early, incomplete, with the reason. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void heapFilledUnderMust_endsTheCheckAsIncomplete() throws Exception {
        String text = probe("must", "12", "kept", "1");
        assertFalse(text.contains("OutOfMemoryError"), text);
        assertFalse(text.contains("THROWN="), text);
        assertTrue(text.contains("ERROR=null"), text);
        assertTrue(text.contains("INCOMPLETE=") && text.contains(JmcModelChecker.ENDED_BY_THE_HEAP), text);
        int total = total(text);
        assertTrue(total >= 16 && total <= 128, "executions before the heap of 128 MB was nearly full: " + total);
        assertTrue(text.contains(JmcModelChecker.ENDED_BY_THE_HEAP + ": after " + total + " executions"), text);
    }

    /**
     * A strategy that samples and never claims to have explored everything ({@code mp-random}), asked for 4,096
     * executions: it ran fewer, and the report says how many of how many.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void heapFilledUnderASamplingStrategy_isNotedToo() throws Exception {
        String text = probe("mp-random", "12", "kept", "1", "pass", "4096");
        assertFalse(text.contains("OutOfMemoryError"), text);
        assertTrue(text.contains("ERROR=null"), text);
        int total = total(text);
        assertTrue(total >= 16 && total <= 128, "executions before the heap of 128 MB was nearly full: " + total);
        assertTrue(text.contains(JmcModelChecker.ENDED_BY_THE_HEAP + ": after " + total + " of 4096 executions"),
                text);
    }

    /**
     * A strategy that samples, with a time limit and no bound on iterations: it has no end of its own, so the end
     * at the full heap is noted as incomplete too.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void heapFilledUnderASamplingStrategyWithoutABound_isNoted() throws Exception {
        String text = probe("mp-random", "12", "kept", "1");
        assertFalse(text.contains("OutOfMemoryError"), text);
        assertTrue(text.contains("ERROR=null"), text);
        int total = total(text);
        assertTrue(total >= 16 && total <= 128, "executions before the heap of 128 MB was nearly full: " + total);
        assertTrue(text.contains(JmcModelChecker.ENDED_BY_THE_HEAP + ": after " + total + " executions"), text);
    }

    /**
     * A limit of one hundredth of the heap is reached at once, whatever a collection frees, so the heap counts as
     * full after the first iteration. Without a failure the check ends there as incomplete. With a failure in that
     * same iteration the failure is what the check reports, and nothing says incomplete.
     */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void failureInTheIterationAfterWhichTheHeapIsFull_isReportedAsTheFailure() throws Exception {
        String limit = "-D" + JmcModelChecker.HEAP_PROPERTY + "=1";
        String passes = probe(limit, "must", "4", "garbage", "1");
        assertEquals(1, total(passes));
        assertTrue(passes.contains(JmcModelChecker.ENDED_BY_THE_HEAP + ": after 1 executions"), passes);
        String fails = probe(limit, "must", "4", "garbage", "1", "fail");
        assertTrue(fails.contains("bug of the program"), fails);
        assertFalse(fails.contains(JmcModelChecker.ENDED_BY_THE_HEAP), fails);
    }

    /** Four megabytes of garbage per execution, a gigabyte in all, nothing kept: the check runs to its end. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void muchGarbageAndLittleKept_isNotStopped() throws Exception {
        String text = probe("must", "8", "garbage", "4");
        assertFalse(text.contains("THROWN="), text);
        assertTrue(text.contains("ERROR=null") && text.contains("INCOMPLETE=null"), text);
        assertEquals(256, total(text));
    }

    /** With the property at 0 the checker does not look at the heap: the same program runs into the JVM's error. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void checkTurnedOff_theHeapRunsFull() throws Exception {
        String text = probe("-D" + JmcModelChecker.HEAP_PROPERTY + "=0", "must", "12", "kept", "1");
        assertFalse(text.contains(JmcModelChecker.ENDED_BY_THE_HEAP), text);
        assertTrue(text.contains("OutOfMemoryError"), text);
    }

    /** mp-state watches the heap itself, with its own property and message; the checker leaves the heap to it. */
    @Test
    @SuppressWarnings("checkstyle:MethodName")
    void strategyThatWatchesTheHeap_isLeftAlone() {
        assertTrue(new StateStrategy(StateStrategy.Options.DEFAULT).watchesTheHeap());
    }

    /** The end at the full heap is noted for each strategy that does not explore every execution. */
    @Test
    void strategiesThatExploreEveryExecution() throws Exception {
        for (String name : new String[] {"random", "pct", "fair-pct", "mp-random", "trust", "must",
                "jmt", "pestor", "trust-estimation", "testor"}) {
            boolean expected = List.of("trust", "must", "jmt").contains(name);
            assertEquals(expected, JmcModelChecker.exploresEveryExecution(strategy(name)), name);
        }
        assertFalse(JmcModelChecker.exploresEveryExecution(
                new MeasureGraphCoverageStrategy(
                strategy("random"), MeasureGraphCoverageStrategyConfig.builder()
                        .recordPath("build/test-results/heap").recordPerIteration().build())));
    }

    private static SchedulingStrategy strategy(String name) throws Exception {
        return SchedulingStrategyFactory.createSchedulingStrategy(name,
                new SchedulingStrategyConfiguration.Builder().seed(1L).reportPath("build/test-results/heap").build());
    }
}
