package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Runs cases by name, each in a JVM of its own, and fails with all differences. If the only differences are unmet
 * preconditions of cases ({@link C5Case.Check#reached}), it fails with {@link NotReached}: the test then needs another
 * program, and the failure is no evidence of a defect, nor that a mutant was killed.
 */
final class C5Jvm {

    /** No verdict or result differs, but some case did not meet the situation it is about. */
    static final class NotReached extends AssertionError {
        private static final long serialVersionUID = 1L;

        NotReached(String message) {
            super(message);
        }
    }

    /** Added to the bound of 4.2: the start of the check, the iterations before the last, and the machine. */
    static final long SLACK = 5_000;
    /** For the start of the JVM and the oracle. */
    private static final long START = 60_000;

    private C5Jvm() {}

    /** Runs the cases; returns the places of program code of the last one. */
    static String expect(List<String> names) throws Exception {
        assertFalse(names.isEmpty(), "no case");
        List<String> wrong = new ArrayList<>();
        List<String> notReached = new ArrayList<>();
        String sites = "";
        for (String name : names) {
            C5Case c = C5Cases.byName(name);
            long limit = START + c.iterationMillis + 2 * c.drainMillis;
            List<String> d = new ArrayList<>();
            String out = run(name, c, limit, d);
            List<String> results = out.lines().filter(l -> l.startsWith(C5Child.RESULT + "\t")).toList();
            String shown = "";
            if (results.size() != 1) {
                d.add(results.size() + " result lines instead of 1");
            } else {
                String[] f = results.get(0).split("\t", -1);
                shown = f[1] + " in " + f[2] + " ms";
                if (!f[3].isEmpty()) {
                    d.addAll(List.of(f[3].split(" ;; ")));
                }
                sites = f[4];
                if (c.bound > 0) {
                    System.out.println("MEASURED " + name + " " + f[2] + " ms bound " + c.bound);
                    if (Long.parseLong(f[2]) > c.bound + SLACK) {
                        d.add("took " + f[2] + " ms, bound " + c.bound + " and slack " + SLACK);
                    }
                }
            }
            boolean missed = !d.isEmpty() && d.stream().allMatch(x -> x.startsWith(C5Case.NOT_REACHED));
            System.out.println("C5 " + name + ": " + shown + (d.isEmpty() ? " ok" : missed ? " " + d : " WRONG " + d));
            if (missed) {
                notReached.add(name + ": " + shown + " " + d);
            } else if (!d.isEmpty()) {
                wrong.add(name + ": " + shown + " " + d + "\n" + tail(out));
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " of " + names.size() + " cases differ:\n"
                + String.join("\n", wrong) + (notReached.isEmpty() ? "" : "\nand no evidence from:\n"
                + String.join("\n", notReached)));
        if (!notReached.isEmpty()) {
            throw new NotReached("CASE NOT REACHED, no evidence and no kill of a mutant:\n"
                    + String.join("\n", notReached));
        }
        return sites;
    }

    /** The same cases without the debug checks. */
    static String expectOff(List<String> names) throws Exception {
        return expect(names.stream().map(n -> n + C5Cases.OFF).toList());
    }

    static String expect(String... names) throws Exception {
        return expect(List.of(names));
    }

    private static String run(String name, C5Case c, long limit, List<String> d)
            throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea", "-Xmx1g",
                "-Djmc.reset.deliveryWaitMillis=300"));
        if (c.debug) {
            command.add(C5Adapter.DEBUG_CHECKS);
        }
        if (c.debug && c.prefixChecks) {
            command.add("-Djmc.must.checkPrefixes=true");
        }
        command.addAll(c.jvmArgs);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), C5Child.class.getName(), name));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            p.getOutputStream().close();
            CompletableFuture<byte[]> out = new CompletableFuture<>();
            Thread reader = new Thread(() -> {
                try {
                    out.complete(p.getInputStream().readAllBytes());
                } catch (IOException e) {
                    out.completeExceptionally(e);
                }
            }, "child-output");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(limit, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                p.waitFor(10, TimeUnit.SECONDS);
                d.add("the JVM did not end and was destroyed");
            }
            return new String(out.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8);
        } finally {
            p.destroyForcibly();
        }
    }

    private static String tail(String out) {
        List<String> lines = out.lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - 25), lines.size()));
    }
}
