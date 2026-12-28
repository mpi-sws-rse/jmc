package org.mpi_sws.jmc.agent;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Starts a scenario {@code main} in a separate JVM and collects the facts it prints.
 *
 * <p>The record of a class that could not be instrumented lasts for the life of the JVM and refuses
 * every later check in it, so a test that makes the transformer fail does not do so in the JVM that
 * runs the test suite. The child uses this JVM's {@code java} executable
 * and class path (optionally extended), plus the options the caller passes. Its output goes to a
 * file; every line {@code KEY=value} with an upper-case key is a fact. The child is killed when it
 * exceeds its bound.
 */
final class ChildJvm {

    /** Shape of a fact line. */
    private static final Pattern FACT = Pattern.compile("^([A-Z][A-Z0-9_]*)=(.*)$");

    /** Not instantiable. */
    private ChildJvm() {}

    /** What a child run produced. */
    static final class Result {
        /** Exit code of the child, or {@code -1} if it was killed. */
        final int exitCode;

        /** Whether the child exceeded its bound and was killed. */
        final boolean timedOut;

        /** Facts; a repeated key keeps its last value. */
        final Map<String, String> facts;

        /** The child's whole output. */
        final String output;

        /**
         * Creates a result.
         *
         * @param exitCode the exit code
         * @param timedOut whether the bound was exceeded
         * @param facts the parsed facts
         * @param output the raw output
         */
        Result(int exitCode, boolean timedOut, Map<String, String> facts, String output) {
            this.exitCode = exitCode;
            this.timedOut = timedOut;
            this.facts = Collections.unmodifiableMap(facts);
            this.output = output;
        }

        /**
         * Returns a fact.
         *
         * @param key the key
         * @return its value, or {@code null} if absent
         */
        String get(String key) {
            return facts.get(key);
        }

        /**
         * Describes the run for an assertion message.
         *
         * @return exit code, facts and the end of the output
         */
        String describe() {
            int from = Math.max(0, output.length() - 6000);
            return "exit=" + exitCode + " timedOut=" + timedOut + " facts=" + facts
                    + "\n--- child output (tail) ---\n" + output.substring(from);
        }
    }

    /**
     * Runs a child JVM to completion or to its bound.
     *
     * @param jvmOptions options placed before {@code -cp}
     * @param extraClassPath entries appended to this JVM's class path (may be empty)
     * @param mainClass the binary name of the scenario class
     * @param args the scenario's arguments
     * @param boundSeconds the time after which the child is killed
     * @return what the child produced
     * @throws IOException if the child cannot be started or its output read
     * @throws InterruptedException if interrupted while waiting
     */
    static Result run(
            List<String> jvmOptions,
            List<String> extraClassPath,
            String mainClass,
            List<String> args,
            long boundSeconds)
            throws IOException, InterruptedException {
        StringBuilder classPath = new StringBuilder(System.getProperty("java.class.path"));
        for (String entry : extraClassPath) {
            classPath.append(File.pathSeparator).append(entry);
        }
        List<String> command = new ArrayList<>();
        command.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(jvmOptions);
        command.add("-cp");
        command.add(classPath.toString());
        command.add(mainClass);
        command.addAll(args);
        Path out = Files.createTempFile("jmc-child-", ".out");
        Process process =
                new ProcessBuilder(command)
                        .redirectErrorStream(true)
                        .redirectOutput(out.toFile())
                        .start();
        boolean finished = process.waitFor(boundSeconds, TimeUnit.SECONDS);
        if (!finished) {
            process.destroyForcibly();
            process.waitFor(30, TimeUnit.SECONDS);
        }
        String text = new String(Files.readAllBytes(out), StandardCharsets.UTF_8);
        Files.deleteIfExists(out);
        Map<String, String> facts = new LinkedHashMap<>();
        for (String line : text.split("\\R")) {
            Matcher m = FACT.matcher(line);
            if (m.matches()) {
                facts.put(m.group(1), m.group(2));
            }
        }
        return new Result(finished ? process.exitValue() : -1, !finished, facts, text);
    }
}
