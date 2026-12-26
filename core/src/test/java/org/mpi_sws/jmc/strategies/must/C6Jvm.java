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

/** As {@link C5Jvm}, for {@link C6Case}: each case in a JVM of its own, which is destroyed at a hard deadline. */
final class C6Jvm {

    /** For the start of the JVM, the choice of a random program, and the oracle. */
    private static final long START = 120_000;
    /** For the iterations before the one that needs its limit. */
    private static final long WORK = 120_000;

    private static final String CODE = "C6-EXIT-CODE ";

    private C6Jvm() {}

    static String expect(String... names) throws Exception {
        return expect(List.of(names));
    }

    /** The same cases without the debug checks. */
    static String expectOff(List<String> names) throws Exception {
        return expect(names.stream().map(n -> n + C5Cases.OFF).toList());
    }

    static void expectBoth(List<String> names) throws Exception {
        expect(names);
        expectOff(names);
    }

    /** Runs the cases; returns the places of program code of the last one. */
    static String expect(List<String> names) throws Exception {
        assertFalse(names.isEmpty(), "no case");
        List<String> wrong = new ArrayList<>();
        List<String> notReached = new ArrayList<>();
        String sites = "";
        for (String name : names) {
            C6Case c = C6Cases.byName(name);
            List<String> d = new ArrayList<>();
            String out = run(name, c, START + WORK + c.iterationMillis + 2 * c.drainMillis, d);
            out.lines().filter(l -> l.startsWith(C6Child.CASE)).forEach(System.out::println);
            List<String> results = out.lines().filter(l -> l.startsWith(C6Child.RESULT + "\t")).toList();
            String shown = "";
            if (results.size() != 1) {
                d.add(results.size() + " result lines instead of 1");
            } else {
                String[] f = results.get(0).split("\t", -1);
                shown = f[1] + " in " + f[2] + " ms";
                if (!f[3].isEmpty()) {
                    d.addAll(List.of(f[3].split(" ;; ")));
                }
                int code = f[3].isEmpty() ? C5Child.OK : C5Child.WRONG;
                if (!out.endsWith("\n" + CODE + code)) {
                    d.add("the exit code does not fit the result line: " + out.substring(out.lastIndexOf('\n') + 1));
                }
                sites = f[4];
                if (c.bound > 0) {
                    System.out.println("MEASURED " + name + " " + f[2] + " ms bound " + c.bound);
                    if (Long.parseLong(f[2]) > c.bound + C5Jvm.SLACK) {
                        d.add("took " + f[2] + " ms, bound " + c.bound + " and slack " + C5Jvm.SLACK);
                    }
                }
            }
            boolean missed = !d.isEmpty() && d.stream().allMatch(x -> x.startsWith(C5Case.NOT_REACHED));
            System.out.println("C6 " + name + ": " + shown + (d.isEmpty() ? " ok" : missed ? " " + d : " WRONG " + d));
            if (missed) {
                notReached.add(name + ": " + shown + " " + d);
            } else if (!d.isEmpty()) {
                wrong.add(name + ": " + shown + " " + d + "\n" + tail(out));
            }
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " of " + names.size() + " cases differ:\n"
                + String.join("\n", wrong));
        if (!notReached.isEmpty()) {
            throw new C5Jvm.NotReached("CASE NOT REACHED, no evidence and no kill of a mutant:\n"
                    + String.join("\n", notReached));
        }
        return sites;
    }

    private static String run(String name, C6Case c, long limit, List<String> d) throws Exception {
        List<String> command = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea", "-Xmx2g",
                "-Djmc.reset.deliveryWaitMillis=300"));
        if (c.debug) {
            command.add(C5Adapter.DEBUG_CHECKS);
        }
        if (c.debug && c.prefixChecks) {
            command.add("-Djmc.must.checkPrefixes=true");
        }
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), C6Child.class.getName(), name));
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
            return new String(out.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8) + "\n" + CODE + p.exitValue();
        } finally {
            p.destroyForcibly();
        }
    }

    private static String tail(String out) {
        List<String> lines = out.lines().toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - 25), lines.size()));
    }
}
