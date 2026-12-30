package org.mpi_sws.jmctests;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.annotations.JmcCheck;

/**
 * What {@link ListTests} writes for two tests of one name.
 *
 * <p>The sample classes are source text that is compiled into a temporary directory, so no run of the
 * tests of the build finds them. {@link ListTests} runs in a JVM of its own with this directory on the
 * class path, as in the Gradle task.
 */
class ListTestsTest {

    private static final String TEST = "@JmcCheckConfiguration(numIterations = 1) ";
    private static final String DISABLED = "@org.junit.jupiter.api.Disabled ";

    @TempDir Path dir;

    /** The exit status of the program, its output, and the lines of the list, if there is one. */
    private record Outcome(int status, String output, List<String> list) {}

    @Test
    void twoTestsOfOneSignatureInAHierarchy_areOneLine() throws Exception {
        assertList(
                List.of("enabled\ta.BaseTest#same", "enabled\tb.SubTest#same"),
                list(TEST + "void same() {}", TEST + "void same() {}"));
    }

    @Test
    void twoDisabledTestsOfOneSignatureInAHierarchy_areOneLine() throws Exception {
        assertList(
                List.of("disabled\ta.BaseTest#same", "disabled\tb.SubTest#same"),
                list(TEST + DISABLED + "void same() {}", TEST + DISABLED + "void same() {}"));
    }

    @Test
    void ifOnlyTheTestOfTheSuperclassIsDisabled_itStops() throws Exception {
        assertStops("@Disabled", list(TEST + DISABLED + "void same() {}", TEST + "void same() {}"));
    }

    @Test
    void ifOnlyTheTestOfTheSubclassIsDisabled_itStops() throws Exception {
        assertStops("@Disabled", list(TEST + "void same() {}", TEST + DISABLED + "void same() {}"));
    }

    @Test
    void atOverloadedTests_itStops() throws Exception {
        Outcome outcome = list("", TEST + "void same() {} " + TEST + "void same(int x) {}");
        assertStops("one name for two tests", outcome);
        assertFalse(outcome.output.contains("@Disabled"), outcome.output);
    }

    private static void assertList(List<String> expected, Outcome outcome) {
        assertEquals(0, outcome.status, outcome.output);
        assertEquals(expected, outcome.list, outcome.output);
    }

    private static void assertStops(String reason, Outcome outcome) {
        assertNotEquals(0, outcome.status, "list: " + outcome.list);
        assertTrue(outcome.output.contains(reason), outcome.output);
        assertTrue(outcome.output.contains("b.SubTest"), outcome.output);
        assertFalse(outcome.output.contains("ClassNotFoundException"), outcome.output);
        assertEquals(List.of(), outcome.list);
    }

    /** Runs the program for {@code a.BaseTest} and its subclass {@code b.SubTest}. */
    private Outcome list(String inBase, String inSub) throws Exception {
        Path classes = Files.createDirectory(dir.resolve("classes"));
        String imports = "import org.mpi_sws.jmc.annotations.*;\n";
        Path base = dir.resolve("BaseTest.java");
        Files.writeString(
                base, "package a;\n" + imports + "public class BaseTest { " + inBase + " }\n");
        Path sub = dir.resolve("SubTest.java");
        Files.writeString(
                sub,
                "package b;\n"
                        + imports
                        + "public class SubTest extends a.BaseTest { "
                        + inSub
                        + " }\n");
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertNotNull(javac, "the tests need a JDK");
        int exit =
                javac.run(
                        null,
                        null,
                        null,
                        "-proc:none",
                        "-classpath",
                        placeOf(JmcCheck.class) + File.pathSeparator + placeOf(Disabled.class),
                        "-d",
                        classes.toString(),
                        base.toString(),
                        sub.toString());
        assertEquals(0, exit, "javac of the samples");

        Path list = dir.resolve("list.tsv");
        Path output = dir.resolve("output");
        Process process =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path") + File.pathSeparator + classes,
                                ListTests.class.getName(),
                                list.toString(),
                                classes.toString())
                        .redirectErrorStream(true)
                        .redirectOutput(output.toFile())
                        .start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS), "the program does not end");
        } finally {
            process.destroyForcibly().waitFor();
        }
        return new Outcome(
                process.exitValue(),
                Files.readString(output),
                Files.exists(list) ? Files.readAllLines(list) : List.of());
    }

    private static Path placeOf(Class<?> c) throws Exception {
        return Path.of(c.getProtectionDomain().getCodeSource().getLocation().toURI());
    }
}
