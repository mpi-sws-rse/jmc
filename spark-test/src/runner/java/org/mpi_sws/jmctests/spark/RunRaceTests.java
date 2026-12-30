package org.mpi_sws.jmctests.spark;

import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.engine.support.descriptor.MethodSource;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.TestPlan;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * Runs the tests of Spark's BlockInfoManager and compares each result with the expected one. It ends with
 * the exit code 0 only if every test that JUnit finds has run once with each of its strategies, which are
 * random, pct and trust unless the list names others, and
 *
 * <ul>
 *   <li>with the published class, the tests of the list have failed, each with one of its texts, and the
 *       others have passed;
 *   <li>with the repaired class, all have passed.
 * </ul>
 *
 * <p>Each test method runs in a JVM of its own, with the agent and in a directory of its own, where its
 * output is in {@code output.log}. That JVM runs this class too, with the argument {@code one}.
 */
public final class RunRaceTests {

    private static final Set<String> STRATEGIES = Set.of("random", "pct", "trust");
    private static final String CLASS = "org.apache.spark.storage.BlockInfoManager";
    private static final Pattern ANONYMOUS = Pattern.compile("\\$\\d");
    private static final long SECONDS_PER_TEST = 300;
    private static final String FAILED = TestExecutionResult.Status.FAILED.name();
    private static final String PASSED = TestExecutionResult.Status.SUCCESSFUL.name();

    /** A line of the list: the texts of which a failure has to contain one, and the strategies of the test. */
    private record Expected(List<String> texts, Set<String> strategies) {}

    /** The end of one case: its status and, if there is one, the exception as text. */
    private record Case(String strategy, String status, String trace) {}

    private RunRaceTests() {}

    /**
     * Runs all tests, or one of them.
     *
     * @param args the variant ({@code published} or {@code repaired}), the file or directory that has to
     *     contain the class, the list of the expected failures, a directory for the output, the directory
     *     of the compiled tests, and the options of the JVMs; or {@code one}, JUnit's id of a test method
     *     and the file for its results
     */
    public static void main(String[] args) throws Exception {
        if (args[0].equals("one")) {
            runOne(args[1], Path.of(args[2]));
            // Threads of a stopped execution must not keep the JVM alive.
            System.exit(0);
        }
        List<String> problems =
                runAll(
                        args[0],
                        Path.of(args[1]).toRealPath(),
                        Path.of(args[2]),
                        Path.of(args[3]),
                        Path.of(args[4]),
                        Arrays.asList(args).subList(5, args.length));
        if (!problems.isEmpty()) {
            System.out.println("Not as expected with the " + args[0] + " class:");
            problems.forEach(problem -> System.out.println("  - " + problem));
            System.exit(1);
        }
        System.out.println("All results are as expected with the " + args[0] + " class.");
        System.exit(0);
    }

    private static List<String> runAll(
            String variant, Path origin, Path list, Path out, Path tests, List<String> options)
            throws Exception {
        boolean published = variant.equals("published");
        if (!published && !variant.equals("repaired")) {
            throw new IllegalArgumentException("unknown variant: " + variant);
        }
        Map<String, Expected> failures = readList(list);
        Map<String, String> found = find(tests);
        List<String> problems = new ArrayList<>();
        for (String method : failures.keySet()) {
            if (!found.containsKey(method)) {
                problems.add(method + ": in the list of the expected failures, but JUnit finds no such test");
            }
        }
        int cpus = Runtime.getRuntime().availableProcessors();
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, Math.min(4, cpus / 2)));
        Map<String, Future<List<String>>> runs = new LinkedHashMap<>();
        found.forEach(
                (method, id) -> {
                    Expected line = failures.get(method);
                    List<String> texts = published && line != null ? line.texts() : null;
                    Set<String> strategies = line != null ? line.strategies() : STRATEGIES;
                    runs.put(
                            method,
                            pool.submit(
                                    () ->
                                            check(
                                                    method,
                                                    id,
                                                    texts,
                                                    strategies,
                                                    origin,
                                                    out.resolve(method),
                                                    options)));
                });
        pool.shutdown();
        for (Map.Entry<String, Future<List<String>>> run : runs.entrySet()) {
            List<String> wrong = run.getValue().get();
            System.out.println((wrong.isEmpty() ? "as expected: " : "NOT AS EXPECTED: ") + run.getKey());
            problems.addAll(wrong);
        }
        return problems;
    }

    /**
     * The expected failures: a method, a tab, and texts separated by " | ". A second tab and strategies
     * separated by commas can follow, if the test does not run with all of them.
     */
    private static Map<String, Expected> readList(Path list) throws IOException {
        Map<String, Expected> failures = new TreeMap<>();
        for (String line : Files.readAllLines(list)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] parts = line.split("\t", -1);
            if (parts.length != 2 && parts.length != 3) {
                throw new IllegalStateException("a wrong line in " + list + ": " + line);
            }
            List<String> texts = Arrays.asList(parts[1].split(" \\| ", -1));
            List<String> names =
                    parts.length == 3 ? Arrays.asList(parts[2].split(",", -1)) : List.copyOf(STRATEGIES);
            Set<String> strategies = new TreeSet<>(names);
            if (texts.stream().anyMatch(String::isBlank)
                    || !STRATEGIES.containsAll(strategies)
                    || strategies.size() != names.size()
                    || failures.put(parts[0], new Expected(texts, strategies)) != null) {
                throw new IllegalStateException("a wrong line in " + list + ": " + line);
            }
        }
        if (failures.isEmpty()) {
            throw new IllegalStateException("no test in " + list);
        }
        return failures;
    }

    /** The test methods that JUnit finds in all classes, whatever their names, with JUnit's ids. */
    private static Map<String, String> find(Path tests) throws IOException {
        List<String> classes;
        try (Stream<Path> files = Files.walk(tests)) {
            classes =
                    files.map(file -> tests.relativize(file).toString())
                            .filter(file -> file.endsWith(".class") && !ANONYMOUS.matcher(file).find())
                            .map(file -> file.substring(0, file.length() - ".class".length()))
                            .map(file -> file.replace('/', '.').replace('\\', '.'))
                            .sorted()
                            .toList();
        }
        TestPlan plan =
                LauncherFactory.create()
                        .discover(
                                LauncherDiscoveryRequestBuilder.request()
                                        .selectors(
                                                classes.stream()
                                                        .map(DiscoverySelectors::selectClass)
                                                        .toList())
                                        .build());
        Map<String, String> found = new TreeMap<>();
        for (TestIdentifier root : plan.getRoots()) {
            for (TestIdentifier test : plan.getDescendants(root)) {
                if (test.getSource().orElse(null) instanceof MethodSource source
                        && found.put(source.getMethodName(), test.getUniqueId()) != null) {
                    throw new IllegalStateException("two tests are called " + source.getMethodName());
                }
            }
        }
        if (found.isEmpty()) {
            throw new IllegalStateException("JUnit finds no test in " + tests);
        }
        return found;
    }

    /**
     * Runs one test method in a new JVM.
     *
     * @param texts the texts of which each failure has to contain one, or null if the test has to pass
     * @param strategies the strategies with each of which the test has to run once
     * @return what is not as expected
     */
    private static List<String> check(
            String method,
            String id,
            List<String> texts,
            Set<String> strategies,
            Path origin,
            Path directory,
            List<String> options)
            throws IOException, InterruptedException {
        Files.createDirectories(directory);
        Path results = directory.resolve("results.tsv");
        Path log = directory.resolve("output.log");
        // Those of an earlier run would count otherwise.
        Files.deleteIfExists(results);

        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.add("-Xmx2g");
        command.add("-XX:ActiveProcessorCount=2");
        command.addAll(options);
        command.add("-cp");
        command.add(absolute(System.getProperty("java.class.path")));
        command.add(RunRaceTests.class.getName());
        command.add("one");
        command.add(id);
        command.add(results.toAbsolutePath().toString());
        Process process =
                new ProcessBuilder(command)
                        .directory(directory.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(log.toFile())
                        .start();
        process.getOutputStream().close();
        if (!process.waitFor(SECONDS_PER_TEST, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
            return List.of(method + ": did not end in " + SECONDS_PER_TEST + " s, see " + log);
        }
        if (process.exitValue() != 0 || !Files.exists(results)) {
            return List.of(
                    method + ": no results, exit code " + process.exitValue() + ", see " + log);
        }

        List<String> problems = new ArrayList<>();
        List<String> lines = Files.readAllLines(results);
        Path loaded = Path.of(URI.create(lines.get(0))).toRealPath();
        if (!loaded.equals(origin)) {
            problems.add(method + ": " + CLASS + " is from " + loaded + ", not from " + origin);
        }
        Map<String, Integer> ran = new TreeMap<>();
        for (String line : lines.subList(1, lines.size())) {
            String[] parts = line.split("\t", -1);
            Case result =
                    new Case(
                            parts[0],
                            parts[1],
                            new String(Base64.getDecoder().decode(parts[2]), StandardCharsets.UTF_8));
            ran.merge(result.strategy(), 1, Integer::sum);
            String wrong = compare(result, texts);
            if (wrong != null) {
                problems.add(method + " " + result.strategy() + ": " + wrong + ", see " + log);
            }
        }
        if (!ran.keySet().equals(strategies) || Collections.max(ran.values()) > 1) {
            problems.add(
                    method + ": ran with " + ran + ", not once with each of " + new TreeSet<>(strategies));
        }
        return problems;
    }

    /** What is wrong with the result, or null. */
    private static String compare(Case result, List<String> texts) {
        String trace = result.trace().lines().limit(30).collect(Collectors.joining("\n        "));
        if (texts == null) {
            return result.status().equals(PASSED)
                    ? null
                    : "has to pass, but is " + result.status() + ": " + trace;
        }
        if (!result.status().equals(FAILED)) {
            return "has to fail with " + texts + ", but is " + result.status();
        }
        return texts.stream().anyMatch(result.trace()::contains)
                ? null
                : "failed without a text of " + texts + ": " + trace;
    }

    /** The class path for a JVM in another directory. */
    private static String absolute(String classPath) {
        return Stream.of(classPath.split(File.pathSeparator))
                .filter(entry -> !entry.isEmpty())
                .map(entry -> Path.of(entry).toAbsolutePath().toString())
                .collect(Collectors.joining(File.pathSeparator));
    }

    /** Runs a test method and writes where the class was loaded from, and a line for each case. */
    private static void runOne(String id, Path results) throws Exception {
        List<String> lines = Collections.synchronizedList(new ArrayList<>());
        LauncherFactory.create()
                .execute(
                        LauncherDiscoveryRequestBuilder.request()
                                .selectors(DiscoverySelectors.selectUniqueId(id))
                                .build(),
                        new TestExecutionListener() {
                            @Override
                            public void executionSkipped(TestIdentifier test, String reason) {
                                lines.add(line(test, "SKIPPED", reason));
                            }

                            @Override
                            public void executionFinished(TestIdentifier test, TestExecutionResult result) {
                                // A container that fails, such as the class, hides its tests.
                                if (test.isTest() || !result.getStatus().name().equals(PASSED)) {
                                    lines.add(
                                            line(
                                                    test,
                                                    result.getStatus().name(),
                                                    result.getThrowable().map(RunRaceTests::trace).orElse("")));
                                }
                            }
                        });
        // After the tests, so that this does not change when the class is loaded.
        Class<?> type = Class.forName(CLASS, false, RunRaceTests.class.getClassLoader());
        lines.add(0, type.getProtectionDomain().getCodeSource().getLocation().toURI().toString());
        Files.write(results, lines);
    }

    /** The strategy is the last word of the name of a case. */
    private static String line(TestIdentifier test, String status, String text) {
        String name = test.getDisplayName().strip();
        String strategy = name.substring(name.lastIndexOf(' ') + 1);
        String encoded = Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
        System.out.println(name + ": " + status + "\n" + text);
        return strategy + "\t" + status + "\t" + encoded;
    }

    private static String trace(Throwable thrown) {
        StringWriter text = new StringWriter();
        thrown.printStackTrace(new PrintWriter(text, true));
        return text.toString();
    }
}
