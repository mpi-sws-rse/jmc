package org.mpi_sws.jmc.agent.test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.runtime.StaticInit;

/**
 * Runs one program of the directory {@code scala-first-use}, {@code scala-library-calls}, {@code
 * scala-symbols}, {@code scala-console} or {@code scala-streams}, or the
 * global pool outside a check, in a JVM of its own. The classes are defined as the agent transforms them. Prints one {@code KEY=value}
 * line for each fact, then {@code DONE=1}.
 */
public final class ScalaFirstUseScenario {

    private static final int ITERATIONS = 100;

    /** Trust ends by itself before that. */
    private static final int MOST_EXECUTIONS = 1000;

    /** The text of a failed assertion of the programs. */
    private static final Pattern FAILED = Pattern.compile("\\bexpected \\d");

    private ScalaFirstUseScenario() {}

    /**
     * Runs the scenario.
     *
     * @param args the directory with the class files, the options of the agent, the name of the
     *     program or {@code pool}, and the strategy
     */
    public static void main(String[] args) {
        try {
            ScalaClassFiles library = new ScalaClassFiles(args[1]);
            putAll(library, Path.of(args[0]));
            if (args[2].equals("pool")) {
                pool(library);
            } else {
                check(library, args[2], args[3], Path.of(args[0]));
            }
            fact("DONE", 1);
            System.exit(0);
        } catch (Throwable t) {
            fact("UNCAUGHT", t);
            t.printStackTrace(System.out);
            System.exit(3);
        }
    }

    private static void fact(String key, Object value) {
        System.out.println(key + "=" + String.valueOf(value).replaceAll("\\R", " "));
        System.out.flush();
    }

    private static void putAll(ScalaClassFiles library, Path directory) throws IOException {
        List<Path> files;
        try (Stream<Path> all = Files.walk(directory)) {
            files = all.filter(file -> file.toString().endsWith(".class")).toList();
        }
        for (Path file : files) {
            String name = directory.relativize(file).toString().replace('\\', '/');
            library.put(
                    name.substring(0, name.length() - ".class".length()),
                    Files.readAllBytes(file));
        }
    }

    /** The report goes below the directory of the class files, which the test removes. */
    private static void check(
            ScalaClassFiles library, String name, String strategy, Path directory)
            throws Exception {
        Runnable program = (Runnable) library.make("com/example/Programs$" + name);
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .strategyType(strategy)
                        .numIterations(strategy.equals("trust") ? MOST_EXECUTIONS : ITERATIONS)
                        .seed(1L)
                        .reportPath(Files.createTempDirectory(directory, "report").toString())
                        .build();
        String outcome;
        try {
            JmcModelCheckerReport report =
                    new JmcModelChecker(config)
                            .check(new JmcFunctionalTestTarget(name, program::run));
            fact("INCOMPLETE", report.getIncomplete());
            fact("EXECUTIONS", report.getTotalIterations() - report.getBlockedIterations());
            outcome = "pass";
        } catch (JmcCheckerException e) {
            outcome = outcome(e);
        }
        fact("OUTCOME", outcome);
    }

    /** What ended the check: a refusal, a failed assertion, or anything else. */
    private static String outcome(Throwable thrown) {
        StringBuilder all = new StringBuilder();
        boolean failed = false;
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            if (t instanceof JmcUnsupportedFeatureException) {
                return "refused: " + t.getMessage();
            }
            failed |= t instanceof AssertionError || FAILED.matcher("" + t.getMessage()).find();
            all.append(' ').append(t);
        }
        return (failed ? "fail:" : "error:") + all;
    }

    /**
     * Runs a task on the global pool; no check is running. The object is read as instrumented code
     * reads it, which can be refused.
     */
    private static void pool(ScalaClassFiles library) throws Exception {
        try {
            StaticInit.ensureField(library.type(ScalaClassFiles.CONTEXT), "MODULE$");
        } catch (JmcUnsupportedFeatureException e) {
            fact("REFUSED", e.getMessage());
            return;
        }
        Object contexts = object(library, ScalaClassFiles.CONTEXT);
        Object current = object(library, "scala/concurrent/BlockContext$");
        Executor global =
                (Executor) contexts.getClass().getMethod("global").invoke(contexts);
        CountDownLatch ran = new CountDownLatch(1);
        global.execute(
                () -> {
                    try {
                        fact("THREAD", Thread.currentThread().getName());
                        Object context = current.getClass().getMethod("current").invoke(current);
                        fact("OWN_CONTEXT", context == Thread.currentThread());
                    } catch (ReflectiveOperationException e) {
                        fact("OWN_CONTEXT", e);
                    } finally {
                        ran.countDown();
                    }
                });
        fact("RAN", ran.await(30, TimeUnit.SECONDS));
    }

    private static Object object(ScalaClassFiles library, String name) throws Exception {
        return library.type(name).getField("MODULE$").get(null);
    }
}
