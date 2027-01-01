package org.mpi_sws.jmc.mp.cutoff;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Runs lifecycle cases, each in a JVM of its own, and compares with the expected results (DESIGN-A.md 10.3). */
public final class LifecycleJvm {

    /** The one line of the child: tab-separated fields after this word. */
    static final String RESULT = "CUTOFF-RESULT";
    /** Property of the test JVM: the children run process bodies on virtual threads. */
    static final String VIRTUAL = "jmc.mp.virtualThreads";
    /** The JVM must be gone this long after its output ended: it halts, whatever its threads do. */
    private static final long EXIT_MS = 10_000;

    private LifecycleJvm() {}

    /** A child's end: its exit code (or -1 if it was destroyed), its output, and whether it had to be destroyed. */
    record Child(int exit, String out, boolean destroyed) {
        List<String> results() {
            return out.lines().filter(x -> x.startsWith(RESULT + "\t")).toList();
        }
    }

    /** The exit code of a child for a verdict. */
    static int exitCode(LifecycleCase.V v) {
        return 40 + v.ordinal();
    }

    /** Starts a JVM on this JVM's class path. */
    static Child start(List<String> jvmArgs, Class<?> main, List<String> args, long limitMillis) throws IOException,
            InterruptedException {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                // a wait for a delivery in progress must not hide the limits under test
                "-Djmc.reset.deliveryWaitMillis=300"));
        if (Boolean.getBoolean(VIRTUAL)) {
            command.add("-D" + VIRTUAL + "=true");
        }
        command.addAll(jvmArgs);
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), main.getName()));
        command.addAll(args);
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
            boolean ended = p.waitFor(limitMillis, TimeUnit.MILLISECONDS);
            if (!ended) {
                p.destroyForcibly();
                p.waitFor(EXIT_MS, TimeUnit.MILLISECONDS);
            }
            String text = new String(out.get(EXIT_MS, TimeUnit.MILLISECONDS), StandardCharsets.UTF_8);
            return new Child(ended ? p.exitValue() : -1, text, !ended);
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw new IOException("no output of the child", e);
        } finally {
            p.destroyForcibly();
        }
    }

    /** Runs the named cases one after the other, and fails with all differences. For tests of other packages. */
    public static void expectNamed(List<String> names) throws Exception {
        List<LifecycleCase> cases = new ArrayList<>();
        for (String n : names) {
            cases.add(LifecycleCases.byName(n));
        }
        expect(cases);
    }

    /** The names of all cases that start with the prefix. */
    public static List<String> names(String prefix) {
        return LifecycleCases.all().stream().map(c -> c.name).filter(n -> n.startsWith(prefix)).toList();
    }

    /** Runs the cases one after the other, each in a new JVM, and fails with all differences. */
    static void expect(List<LifecycleCase> cases) throws Exception {
        assertTrue(!cases.isEmpty(), "no case");
        List<String> wrong = new ArrayList<>();
        for (LifecycleCase c : cases) {
            long limit = c.maxMs + c.limits.setup() + 60_000;
            Child child = start(c.jvmArgs, c.linkage ? LifecycleLinkageMain.class : LifecycleChildMain.class,
                    List.of(c.name), limit);
            List<String> differences = compare(c, child);
            System.out.println("LIFECYCLE " + c.name + " " + child.results() + " exit " + child.exit()
                    + (differences.isEmpty() ? " ok" : " WRONG " + differences));
            if (c.bound > 0 && child.results().size() == 1) {
                measured(c.name, child.results().get(0).split("\t", -1)[4], c.bound);
            }
            if (!differences.isEmpty()) {
                wrong.add(c.name + ": " + differences + "\n" + tail(child.out()));
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " of " + cases.size() + " cases differ:\n"
                + String.join("\n", wrong));
    }

    /**
     * Prints one line on a measured time and the bound of 4.2 for it. The time is that of the whole call, so with the
     * iterations before the one that stalls.
     */
    static void measured(String name, String millis, long bound) {
        System.out.println("MEASURED " + name + " " + millis + " bound " + bound);
    }

    static String tail(String out) {
        List<String> lines = out.lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - 25), lines.size()));
    }

    /** The differences between the child's line and the expected result. */
    static List<String> compare(LifecycleCase c, Child child) {
        List<String> d = new ArrayList<>();
        if (child.destroyed()) {
            d.add("the JVM did not end and was destroyed");
        }
        if (child.results().size() != 1) {
            d.add(child.results().size() + " result lines instead of 1");
            return d;
        }
        // word, verdict, reason, failure class, ms, process threads, alive ones, observations, complete, blocked,
        // missing, detail
        String[] f = child.results().get(0).split("\t", -1);
        if (f.length != 12) {
            d.add("a truncated result line");
            return d;
        }
        LifecycleCase.V v;
        try {
            v = LifecycleCase.V.valueOf(f[1]);
        } catch (IllegalArgumentException e) {
            d.add("no verdict: " + f[1]);
            return d;
        }
        if (!c.verdicts.contains(v)) {
            d.add("verdict " + v + ", expected " + c.verdicts);
        }
        if (!child.destroyed() && child.exit() != exitCode(v)) {
            d.add("exit code " + child.exit() + " for " + v);
        }
        if (v == LifecycleCase.V.UNKNOWN && !c.reasons.isEmpty() && !c.reasons.contains(f[2])) {
            d.add("reason " + f[2] + ", expected one of " + c.reasons);
        }
        if (c.detail != null && !f[11].startsWith(c.detail)) {
            d.add("detail " + f[11] + ", expected " + c.detail + "..");
        }
        if (c.detailEnd != null && !f[11].endsWith(c.detailEnd)) {
            d.add("detail " + f[11] + ", expected .." + c.detailEnd);
        }
        if (c.failureClass != null && !c.failureClass.equals(f[3])) {
            d.add("failure class " + f[3] + ", expected " + c.failureClass);
        }
        long ms = Long.parseLong(f[4]);
        if (ms < c.minMs || ms > c.maxMs) {
            d.add("took " + ms + " ms, expected " + c.minMs + " to " + c.maxMs);
        }
        if (v == LifecycleCase.V.SAFE && !"0".equals(f[6])) {
            d.add(f[6] + " of " + f[5] + " process threads alive at the verdict SAFE");
        }
        if (v == LifecycleCase.V.SAFE) {
            String counts = f[8] + " complete, " + f[9] + " blocked";
            String expected = (c.stuck ? 0 : c.iterations) + " complete, " + (c.stuck ? c.iterations : 0) + " blocked";
            if (!counts.equals(expected)) {
                d.add(counts + ", expected " + expected);
            }
            if (!f[10].isEmpty()) {
                d.add("SAFE without " + f[10]);
            }
        }
        List<String> missing = f[10].isEmpty() ? List.of() : Arrays.asList(f[10].split(","));
        if (!missing.containsAll(c.missing) || c.missingExactly && missing.size() != c.missing.size()) {
            d.add("the certificate misses " + missing + ", expected " + c.missing);
        }
        List<String> seen = f[7].isEmpty() ? List.of() : Arrays.asList(f[7].split(","));
        seen.stream().filter(s -> s.startsWith(LifecycleObs.BAD)).distinct().forEach(s -> d.add("observed " + s));
        if (v == LifecycleCase.V.SAFE || v == LifecycleCase.V.UNSAFE) {
            seen.stream().filter(s -> s.startsWith(LifecycleObs.TOUCHED)).distinct()
                    .forEach(s -> d.add("verdict " + v + " although " + s));
        }
        if (c.unknownIfSeen != null) {
            LifecycleCase.V due = seen.contains(c.unknownIfSeen) ? LifecycleCase.V.UNKNOWN : LifecycleCase.V.SAFE;
            if (v != due) {
                d.add("verdict " + v + ", expected " + due + " after " + seen);
            }
            if (due == LifecycleCase.V.SAFE && Collections.frequency(seen, c.elseSeen) != c.iterations) {
                d.add("not observed once in each iteration: " + c.elseSeen);
            }
        }
        for (String r : c.required) {
            if (Collections.frequency(seen, r) < Collections.frequency(c.required, r)) {
                d.add("not observed often enough: " + r);
            }
        }
        return d;
    }
}
