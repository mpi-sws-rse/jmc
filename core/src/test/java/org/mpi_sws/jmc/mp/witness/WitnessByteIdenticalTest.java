package org.mpi_sws.jmc.mp.witness;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.witness.WitnessSupport.Out;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.appender.WriterAppender;
import org.apache.logging.log4j.core.layout.PatternLayout;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.scheduling.Scheduler;
import org.mpi_sws.jmc.runtime.scheduling.SchedulingChoice;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * WITNESS item 4, test 2 (tester): without {@code --witness} the launcher's report is byte-identical to
 * that of the base build (main 648e9c83), except for wall-time, identity and RSS values.
 *
 * <p>The golden files (resources {@code golden/<case>.stdout}, {@code .stderr}, {@code .export}) are
 * the stdout, stderr and export file of MpLauncher <em>built from 648e9c83</em> (a detached worktree of
 * that commit, since removed), run outside JUnit with the classpath laid out as Gradle's test runtime
 * (test classes, test resources, so that {@code log4j2-test.xml} configures logging as here, then main
 * classes and resources, then the dependencies), the same arguments and the same working-directory
 * layout and no JVM-option variable in the environment (the child here also runs without
 * {@code JAVA_TOOL_OPTIONS}, {@code JDK_JAVA_OPTIONS} and {@code _JAVA_OPTIONS}, which CI sets and
 * which make the JVM print {@code Picked up …} on stderr), then passed through {@link #stdout},
 * {@link #stderr} and {@link #export} (the capture
 * program calls these methods). Both sides go through the same functions, and every byte that is not
 * listed below is compared, newlines (including the final one) included.
 *
 * <p>The goldens were later regenerated from the build that added the header's {@code minor} and {@code roles}
 * and the per-summary measurement counters. Against the original goldens only these changed: each export's header
 * line (those two keys), the values of {@code max_graph_events} and {@code mean_graph_events} (now the event lines
 * of the graph's witness), the five per-summary counters, printed empty in counting mode, and on stderr the warning
 * that a specification without {@code roles} was read without comparing them. Every summary line is unchanged.
 *
 * <p>When the scheduler stopped running on a thread of its own, the goldens' {@code [Thread-0]} section (the
 * scheduler thread's three INFO lines: started, shutting down, finished) was deleted by hand; no other line of the
 * goldens changed.
 *
 * <p>When every result of {@code must} began to state its premise, two lines were added by hand to each stdout golden: the
 * launcher's {@code premise:} and the checker's {@code Premise of this result:}; no other line changed.
 *
 * <p>Masked values, and nothing else:
 * <ul>
 *   <li>wall time: the values of {@code rate:}, {@code elapsed:}, {@code wall_ms}, {@code explore_ms},
 *       {@code summarise_ms}, {@code index_ms}, {@code lookup_ms}, {@code export_ms},
 *       {@code first_miss_wall_ms} (measurement block and export header), the ms of
 *       {@code first miss: iteration I, T ms} and of {@code earliest T ms (wall)}, and the timestamp
 *       prefix of every log4j line (stdout {@code yyyy-MM-dd HH:mm:ss,SSS}, stderr ISO instant);</li>
 *   <li>identity: the identity hash in {@code observed: …@h} and the split run directory's UUID;</li>
 *   <li>RSS value: the value of {@code peak_rss_kb} (the key is kept, and on both sides the value is
 *       asserted to be a positive integer, exactly one such line per must run).</li>
 * </ul>
 *
 * <p>One removed line, and nothing else: the scheduler's INFO line {@code Scheduler shut-down waited N ms for a
 * scheduling step.} (see {@link #SHUTDOWN_WAIT}). It is printed only when the checker's tear-down waits more than
 * 100 ms for a scheduling step still in flight, which depends on the machine's load, not on the build. Only a log4j
 * line whose whole text after the thread name is that INFO message is removed;
 * {@link #onlyTheShutDownWaitLineIsRemoved} shows that a change in any other line still fails.
 *
 * <p>One structural allowance, cross-thread interleaving only: stdout is written by the main thread (the
 * report lines and the {@code [main]} log4j lines) and by the checker's other threads (their log4j lines, if
 * any), and lines of different threads interleave in no fixed order (observed
 * between two runs of the same build). Each thread's lines are therefore compared as that thread's
 * sequence, in order: the main thread's report and log lines together in one sequence (their order is
 * the main thread's program order), and each other thread's log4j lines in their own section. Only the
 * interleaving between threads is not compared. stderr is compared in order.
 */
class WitnessByteIdenticalTest {

    private static final Pattern LOG4J = Pattern.compile("^\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d,\\d{3} (\\[([^\\]]*)\\].*)$");
    private static final Pattern ISO = Pattern.compile("^\\d{4}-\\d\\d-\\d\\dT\\d\\d:\\d\\d:\\d\\d\\.\\d+Z (.*)$");
    /** The text after the thread name of the one log4j line that is removed (see the class comment). */
    static final Pattern SHUTDOWN_WAIT = Pattern.compile(
            "^ +INFO o\\.m\\.j\\.r\\.s\\.Scheduler - Scheduler shut-down waited \\d+ ms for a scheduling step\\.$");
    private static final Pattern RSS = Pattern.compile("(?m)^peak_rss_kb: (.*)$");
    private static final String[] TIME_KEYS = {"wall_ms", "explore_ms", "summarise_ms", "index_ms", "lookup_ms",
        "export_ms", "first_miss_wall_ms"};

    /**
     * The stdout, normalised: the main thread's lines (report lines and {@code [main]} log4j lines) in order,
     * then each other thread's log4j lines in order, threads by name (see the class comment).
     */
    static String stdout(String raw) {
        Matcher m = RSS.matcher(raw);
        int rss = 0;
        while (m.find()) {
            assertTrue(m.group(1).matches("[1-9][0-9]*"), "peak_rss_kb is a positive integer: " + m.group(1));
            rss++;
        }
        // A must run prints one measurement block with one peak_rss_kb line; an mp-random run none.
        assertEquals(raw.contains("\n--- measurements\n") ? 1 : 0, rss, "peak_rss_kb lines");
        List<String> report = new ArrayList<>();
        java.util.TreeMap<String, List<String>> others = new java.util.TreeMap<>();
        for (String line : raw.split("\n", -1)) {
            Matcher l = LOG4J.matcher(line);
            if (l.matches()) {
                if (SHUTDOWN_WAIT.matcher(l.group(1).substring(l.group(2).length() + 2)).matches()) {
                    continue;
                }
                if (l.group(2).equals("main")) {
                    report.add("TS " + l.group(1));
                } else {
                    others.computeIfAbsent(l.group(2), t -> new ArrayList<>()).add("TS " + l.group(1));
                }
                continue;
            }
            line = line.replaceAll("^(rate:\\s+).*$", "$1X").replaceAll("^(elapsed:\\s+).*$", "$1X")
                    .replaceAll("^(observed:\\s+.*@)[0-9a-f]+$", "$1HASH")
                    .replaceAll("split-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "split-UUID")
                    .replaceAll("^(first miss: iteration \\d+, )\\d+ ms$", "$1T ms")
                    .replaceAll("earliest \\d+ ms \\(wall\\)", "earliest T ms (wall)")
                    .replaceAll("^(peak_rss_kb: )[1-9][0-9]*$", "$1RSS");
            for (String k : TIME_KEYS) {
                line = line.replaceAll("^(" + k + ": ).*$", "$1X");
            }
            report.add(line);
        }
        // The split keeps the final empty element of a text ending in a newline, so the join restores it.
        StringBuilder sb = new StringBuilder("== thread main: report and log4j lines, in order\n");
        sb.append(String.join("\n", report));
        for (var e : others.entrySet()) {
            sb.append("\n== thread ").append(e.getKey()).append(": log4j lines, in order\n")
                    .append(String.join("\n", e.getValue()));
        }
        return sb.append("\n== end\n").toString();
    }

    /** The stderr, normalised: ISO timestamps masked, in order. */
    static String stderr(String raw) {
        List<String> out = new ArrayList<>();
        for (String line : raw.split("\n", -1)) {
            Matcher m = ISO.matcher(line);
            out.add(m.matches() ? "TS " + m.group(1) : line);
        }
        return String.join("\n", out);
    }

    /** The export file, normalised: only first_miss_wall_ms masked. */
    static String export(String raw) {
        return raw.replaceAll("\"first_miss_wall_ms\":\\d+", "\"first_miss_wall_ms\":X");
    }

    /**
     * Keeps a normalised output beside the test results ({@code build/test-results/golden-actual/<name>}), so that a
     * mismatch with its golden can be read in full.
     */
    static void actual(String name, String text) throws IOException {
        Path d = Path.of("build/test-results/golden-actual");
        Files.createDirectories(d);
        Files.writeString(d.resolve(name), text, StandardCharsets.UTF_8);
    }

    static String resource(String name) throws IOException {
        try (InputStream in = WitnessByteIdenticalTest.class.getResourceAsStream("golden/" + name)) {
            if (in == null) {
                throw new IOException("missing golden resource " + name);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Runs {@code args} in a fresh directory holding spec2.jsonl and spec3.jsonl; compares with the goldens. */
    static void same(String name, boolean export, String... args) throws Exception {
        Path dir = WitnessSupport.fresh("golden-" + name);
        for (String s : List.of("spec2.jsonl", "spec3.jsonl")) {
            Files.writeString(dir.resolve(s), resource(s), StandardCharsets.UTF_8);
        }
        Out o = WitnessSupport.launch(dir, true, args);
        assertEquals(0, o.exit(), o.text());
        assertFalse(o.stdout().contains("witnesses:"), "no witness line without --witness");
        String out1 = stdout(o.stdout());
        String err1 = stderr(o.stderr());
        actual(name + ".stdout", out1);
        actual(name + ".stderr", err1);
        assertEquals(resource(name + ".stdout"), out1, "stdout of " + name);
        assertEquals(resource(name + ".stderr"), err1, "stderr of " + name);
        Path out = dir.resolve("out.jsonl");
        assertEquals(export, Files.exists(out));
        if (export) {
            String ex = export(Files.readString(out, StandardCharsets.UTF_8));
            actual(name + ".export", ex);
            assertEquals(resource(name + ".export"), ex, "export of " + name);
        }
    }

    /** The six goldens' names. */
    private static final String[] GOLDENS = {"online-full", "bugfinder", "export-must", "counting", "split-export",
        "split-online"};

    private static final String SHUTDOWN_LINE =
            "2026-01-01 00:00:00,000 [main]  INFO o.m.j.r.s.Scheduler - Scheduler shut-down waited 250 ms for a "
                    + "scheduling step.";

    /**
     * The lines of a raw stdout that {@link #stdout} maps to {@code golden}: the golden's main-thread block with the
     * masks undone (a log4j line gets a timestamp back, {@code peak_rss_kb} a positive value). Every other masked
     * value is a fixed point of its mask. The goldens hold no other thread's section.
     */
    private static List<String> rawOf(String golden) {
        String[] g = golden.split("\n", -1);
        assertEquals("== thread main: report and log4j lines, in order", g[0]);
        assertEquals("== end", g[g.length - 2]);
        assertEquals("", g[g.length - 1]);
        List<String> raw = new ArrayList<>();
        for (int i = 1; i < g.length - 2; i++) {
            assertFalse(g[i].startsWith("== "), "a golden with one section: " + g[i]);
            raw.add(g[i].startsWith("TS ") ? "2026-01-01 00:00:00,000 " + g[i].substring(3)
                    : g[i].replace("peak_rss_kb: RSS", "peak_rss_kb: 1234"));
        }
        return raw;
    }

    /** {@link #stdout} of the lines, or {@code null} if it rejects them (its own checks of peak_rss_kb fail). */
    private static String normalised(List<String> lines) {
        try {
            return stdout(String.join("\n", lines));
        } catch (AssertionError e) {
            return null;
        }
    }

    /**
     * The one removed line: inserted anywhere into the raw stdout of every golden, the shut-down wait line leaves the
     * normalised stdout equal to the golden; a change in any other line (an {@code x} put before it) makes it differ or
     * makes {@link #stdout} reject it; so do the line's near variants (another level, another logger, other text,
     * trailing text, the same text as a report line without a log4j prefix).
     */
    @Test
    void onlyTheShutDownWaitLineIsRemoved() throws Exception {
        for (String name : GOLDENS) {
            String golden = resource(name + ".stdout");
            List<String> raw = rawOf(golden);
            assertEquals(golden, stdout(String.join("\n", raw)), "round trip of " + name);
            for (int at : new int[] {0, raw.size() / 2, raw.size() - 1}) {
                List<String> with = new ArrayList<>(raw);
                with.add(at, SHUTDOWN_LINE);
                assertEquals(golden, normalised(with), name + ": shut-down line at " + at);
                with.set(at, SHUTDOWN_LINE.replace("[main]", "[Thread-3]"));
                assertEquals(golden, normalised(with), name + ": other thread at " + at);
                for (String variant : new String[] {
                    SHUTDOWN_LINE.replace(" INFO", " WARN"),
                    SHUTDOWN_LINE.replace("o.m.j.r.s.Scheduler", "o.m.j.r.s.Other"),
                    SHUTDOWN_LINE.replace("250 ms", "250 s"),
                    SHUTDOWN_LINE + " ",
                    SHUTDOWN_LINE.substring("2026-01-01 00:00:00,000 ".length())}) {
                    with.set(at, variant);
                    assertNotEquals(golden, normalised(with), name + ": kept variant " + variant);
                }
            }
            for (int i = 0; i < raw.size(); i++) {
                List<String> changed = new ArrayList<>(raw);
                changed.set(i, "x" + raw.get(i));
                assertNotEquals(golden, normalised(changed), name + ": changed line " + i);
            }
        }
    }

    /**
     * The filter is tied to the real line: {@code Scheduler.shutdown}, with a clock that makes it wait 250 ms, logs
     * through the console pattern of the log4j configurations a launched checker reads; that line is a log4j line of
     * {@link #stdout} whose text after the thread name matches {@link #SHUTDOWN_WAIT}, and {@link #stdout} removes it
     * from every golden. A reworded message makes this test fail.
     */
    @Test
    void shutDownWaitPattern_matchesTheSchedulersOwnLine() throws Exception {
        String pattern = consolePattern("log4j2-test.xml");
        assertEquals(pattern, consolePattern("log4j2.xml"), "both configurations print the same console pattern");
        StringWriter captured = new StringWriter();
        org.apache.logging.log4j.core.Logger logger =
                (org.apache.logging.log4j.core.Logger) LogManager.getLogger(Scheduler.class);
        WriterAppender appender = WriterAppender.newBuilder()
                .setName("shut-down-wait-capture")
                .setLayout(PatternLayout.newBuilder().withPattern(pattern).build())
                .setTarget(captured)
                .build();
        appender.start();
        logger.addAppender(appender);
        try {
            Class<?> sleeper = Class.forName(Scheduler.class.getName() + "$Sleeper");
            Constructor<Scheduler> make = Scheduler.class.getDeclaredConstructor(
                    SchedulingStrategy.class, int.class, long.class, sleeper, LongSupplier.class);
            make.setAccessible(true);
            AtomicLong clock = new AtomicLong();
            Scheduler scheduler = make.newInstance(new SchedulingStrategy() {
                @Override
                public void initIteration(int iteration, JmcModelCheckerReport report) {}

                @Override
                public void updateEvent(JmcRuntimeEvent event) {}

                @Override
                public SchedulingChoice<?> nextTask() {
                    return null;
                }

                @Override
                public void resetIteration(int iteration) {}

                @Override
                public void teardown(JmcModelCheckerReport report) {}
            }, 1, 1L, null, (LongSupplier) () -> clock.getAndAdd(250_000_000L));
            scheduler.shutdown(null);
        } finally {
            logger.removeAppender(appender);
            appender.stop();
        }
        List<String> lines = new ArrayList<>();
        for (String line : captured.toString().split("\n")) {
            if (line.contains("shut-down waited")) {
                lines.add(line);
            }
        }
        assertEquals(1, lines.size(), captured.toString());
        String line = lines.get(0);
        Matcher l = LOG4J.matcher(line);
        assertTrue(l.matches(), line);
        assertTrue(SHUTDOWN_WAIT.matcher(l.group(1).substring(l.group(2).length() + 2)).matches(), line);
        for (String name : GOLDENS) {
            String golden = resource(name + ".stdout");
            List<String> with = rawOf(golden);
            with.add(with.size() / 2, line);
            assertEquals(golden, normalised(with), name + ": the scheduler's own line is removed");
        }
    }

    /** The console {@code PatternLayout} pattern of a log4j configuration on the test class path. */
    private static String consolePattern(String config) throws IOException {
        String xml;
        try (InputStream in = WitnessByteIdenticalTest.class.getClassLoader().getResourceAsStream(config)) {
            if (in == null) {
                throw new IOException("missing resource " + config);
            }
            xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Matcher m = Pattern.compile("<PatternLayout pattern=\"([^\"]*)\"/>").matcher(xml);
        assertTrue(m.find(), config);
        return m.group(1);
    }

    @Test
    void withoutWitness_onlineFull_byteIdenticalToBase() throws Exception {
        same("online-full", false, WitnessSupport.BANK + ":2", "must", "0", "1", "rep", "-", "300", "--spec",
                "spec2.jsonl");
    }

    @Test
    void withoutWitness_bugFinderWithExport_byteIdenticalToBase() throws Exception {
        same("bugfinder", true, "--stop-at-first", WitnessSupport.BANK + ":3", "must", "0", "1", "rep", "out.jsonl",
                "300", "--spec", "spec3.jsonl");
    }

    @Test
    void withoutWitness_exportMode_byteIdenticalToBase() throws Exception {
        same("export-must", true, WitnessSupport.BANK + ":2", "must", "0", "1", "rep", "out.jsonl", "300");
    }

    @Test
    void withoutWitness_countingMode_byteIdenticalToBase() throws Exception {
        same("counting", false, WitnessSupport.BANK + ":3", "must", "0", "1", "rep", "-", "300");
    }

    @Test
    void withoutWitness_splitExport_byteIdenticalToBase() throws Exception {
        same("split-export", true, WitnessSupport.BANK + ":3", "must", "0", "1", "rep", "out.jsonl", "300",
                "--split", "2", "--k", "2");
    }

    @Test
    void withoutWitness_splitOnline_byteIdenticalToBase() throws Exception {
        same("split-online", true, WitnessSupport.BANK + ":3", "must", "0", "1", "rep", "out.jsonl", "300",
                "--split", "2", "--k", "2", "--spec", "spec3.jsonl");
    }
}
