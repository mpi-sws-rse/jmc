package org.mpi_sws.jmc.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.agent.test.ScalaFirstUseScenario;

/**
 * Programs that reach {@code BlockContext$} in a check. JMC does not instrument it, and it reads the
 * object of the default context. With {@code jmcManagedStatics} on and {@code scala.concurrent.} in the
 * scope that object must be there too, so the JVM has to initialise it. A program gets the right
 * verdict or a refusal by name, never a NullPointerException.
 *
 * <p>There is no Scala library on the class path of these tests: the classes are those of {@code
 * src/test/resources/scala-first-use}, with the names of the library and the same uses of its
 * objects. Each case is a check in a JVM of its own.
 */
class ScalaFirstUseTest {

    private static final String SOURCES = "src/test/resources/scala-first-use";

    /** Time in seconds after which a JVM is killed. */
    private static final long BOUND = 120;

    private static final String ON = ",jmcManagedStatics=on";

    /** A wait for an unfinished future makes a latch, whose superclass is one that JMC refuses. */
    private static final String LATCH =
            "refused: java.util.concurrent.locks.AbstractQueuedSynchronizer";

    /** The second thread uses the object after the first one has initialised it. */
    private static final String TWO_TASKS =
            "refused: not supported: class scala.concurrent.package$"
                    + " is first used after a thread was started, by two tasks";

    /** The second thread uses the object before that; trust does not keep it out. */
    private static final String INITIALISING =
            "refused: not supported: class scala.concurrent.package$"
                    + " is used by a task while another task initializes it";

    @TempDir static Path classes;

    @BeforeAll
    static void compile() throws Exception {
        compile(SOURCES, classes);
    }

    /** Compiles all Java files below a directory. */
    static void compile(String sources, Path classes) throws Exception {
        List<String> arguments =
                new ArrayList<>(
                        List.of("-g", "--release", "17", "-proc:none", "-nowarn", "-d"));
        arguments.add(classes.toString());
        try (Stream<Path> files = Files.walk(Path.of(sources))) {
            files.map(Path::toString)
                    .filter(file -> file.endsWith(".java"))
                    .sorted()
                    .forEach(arguments::add);
        }
        int result =
                ToolProvider.getSystemJavaCompiler()
                        .run(null, null, null, arguments.toArray(new String[0]));
        assertEquals(0, result, "javac");
    }

    private static ChildJvm.Result run(String options, String program, String strategy)
            throws Exception {
        return run(classes, options, program, strategy);
    }

    /** Runs one program of a directory of class files in a JVM of its own. */
    static ChildJvm.Result run(Path classes, String options, String program, String strategy)
            throws Exception {
        ChildJvm.Result result =
                ChildJvm.run(
                        List.of(),
                        List.of(),
                        ScalaFirstUseScenario.class.getName(),
                        List.of(classes.toString(), options, program, strategy),
                        BOUND);
        assertFalse(result.timedOut, result.describe());
        assertEquals("1", result.get("DONE"), result.describe());
        return result;
    }

    /**
     * Whether the outcome is the expected one: with a full message exactly that, else of the same kind
     * and with the text.
     */
    private static boolean is(String expected, String outcome) {
        if (expected.equals("pass") || expected.startsWith("refused: not supported: ")) {
            return outcome.equals(expected);
        }
        int text = expected.indexOf(": ") + 2;
        String start = expected.startsWith("refused") ? "refused: not supported: " : "fail: ";
        return outcome.startsWith(start)
                && outcome.contains(expected.substring(text));
    }

    /**
     * The programs with their outcomes; each has every strategy and both ways to name the scope. Where
     * {@code LATCH} is one of several outcomes it is the usual one: some execution waits before the
     * future is completed. Such a program shows that the wait works, not that a race is found.
     */
    static Stream<Arguments> programs() {
        Map<String, List<String>> outcomes =
                Map.of(
                        "AwaitCompleted", List.of("pass"),
                        "AwaitUnfinished", List.of(LATCH),
                        "ReadyUnfinished", List.of(LATCH),
                        "AwaitOfAThread", List.of("pass", LATCH),
                        "TwoWinners", List.of("fail: expected 1, found 2"),
                        "BlockingInMain", List.of("pass"),
                        "BlockingInTwoThreads", List.of("pass"),
                        "FixedPoolSafe", List.of("pass", LATCH),
                        "FixedPoolRacy", List.of("fail: expected 2, found 1", LATCH));
        return outcomes.keySet().stream()
                .sorted()
                .flatMap(
                        program ->
                                Stream.of("random", "pct", "trust")
                                        .flatMap(
                                                strategy ->
                                                        inScope(
                                                                program,
                                                                strategy,
                                                                outcomes.get(program))));
    }

    private static Stream<Arguments> inScope(
            String program, String strategy, List<String> outcomes) {
        // Under trust an object that two threads use first is refused; the order of the threads
        // decides between the two messages.
        List<String> expected =
                program.equals("BlockingInTwoThreads") && strategy.equals("trust")
                        ? List.of("pass", TWO_TASKS, INITIALISING)
                        : outcomes;
        return Stream.of(
                        "instrumentingPackages=com.example;scala.concurrent." + ON,
                        "instrumentingPackages=com.example,scalaLibrary=true" + ON)
                .map(options -> Arguments.of(program, strategy, options, expected));
    }

    @ParameterizedTest
    @MethodSource("programs")
    void rightOrRefusedByName(
            String program, String strategy, String options, List<String> expected)
            throws Exception {
        ChildJvm.Result result = run(options, program, strategy);
        String outcome = result.get("OUTCOME");
        assertTrue(
                expected.stream().anyMatch(one -> is(one, outcome)),
                expected + ": " + result.describe());
    }

    /** With these settings the object of the default context is not in the scope. */
    static Stream<Arguments> outOfScope() {
        return Stream.of("random", "pct", "trust")
                .flatMap(
                        strategy ->
                                Stream.of(
                                                "",
                                                ";scala.collection.mutable.",
                                                ",scalaLibrary=true,excludedPackages=scala.concurrent.")
                                        .map(more -> Arguments.of(strategy, more)));
    }

    @ParameterizedTest
    @MethodSource("outOfScope")
    void blockingOutOfScope(String strategy, String more) throws Exception {
        ChildJvm.Result result =
                run("instrumentingPackages=com.example" + more + ON, "BlockingInMain", strategy);
        assertEquals("pass", result.get("OUTCOME"), result.describe());
    }

    /** The pool runs a task on its own thread, which is the context of what blocks there. */
    @ParameterizedTest
    @ValueSource(
            strings = {
                "",
                ",jmcManagedStatics=off",
                ON,
                // The pool reads objects of scala.math and scala.runtime, which are in the scope.
                ",scalaLibrary=true,excludedPackages=scala.concurrent." + ON
            })
    void globalPoolOutsideACheck(String more) throws Exception {
        ChildJvm.Result result = run("instrumentingPackages=com.example" + more, "pool", "none");
        assertNull(result.get("REFUSED"), result.describe());
        assertEquals("true", result.get("RAN"), result.describe());
        assertTrue(
                String.valueOf(result.get("THREAD")).startsWith("scala-execution-context-global-"),
                result.describe());
        assertEquals("true", result.get("OWN_CONTEXT"), result.describe());
    }

    /** No execution has initialised the object of the contexts, so the pool is not reached. */
    @Test
    void globalPoolOutsideACheckIfItsObjectIsInScope() throws Exception {
        ChildJvm.Result result =
                run("instrumentingPackages=com.example,scalaLibrary=true" + ON, "pool", "none");
        assertEquals(
                "not supported: class scala.concurrent.ExecutionContext$"
                        + " has a static initializer and is used outside a check",
                result.get("REFUSED"),
                result.describe());
        assertNull(result.get("THREAD"), result.describe());
    }
}
