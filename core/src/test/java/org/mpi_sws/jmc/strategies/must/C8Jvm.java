package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;

/** Runs the cases of {@link C8Child}, each in a JVM of its own, which is destroyed at a hard deadline. */
final class C8Jvm {

    private static final long DEADLINE = 120_000;
    private static final int PARALLEL = 4;
    /** For {@link #expectInTime}: how many times the bound of 4.2 a run may take, with all that is done before it. */
    private static final int GENEROUS = 10;
    private static final String OFF = "@off";
    /** With a Java agent. */
    private static final String AGENT = "@agent";

    private C8Jvm() {}

    /** All cases of the program: both models, both key modes, each B from 1 to two past the threshold. */
    static List<String> all(String program) {
        List<String> names = new ArrayList<>();
        for (CommunicationModel m : List.of(CommunicationModel.ASYN, CommunicationModel.P2P)) {
            for (C6Oracle.Mode k : C6Oracle.Mode.values()) {
                for (int b = 1; b <= C8Programs.ALL.get(program).last(m); b++) {
                    names.add(name(program, m, k, b));
                }
            }
        }
        return names;
    }

    /** Fewer cases, for large groups with a threshold of at most 2: each model with one key mode, and B from 1 to 4. */
    static List<String> some(List<String> programs) {
        List<String> names = new ArrayList<>();
        for (String p : programs) {
            for (int b = 1; b <= 4; b++) {
                names.add(name(p, CommunicationModel.ASYN, C6Oracle.Mode.DECLARED, b));
                names.add(name(p, CommunicationModel.P2P, C6Oracle.Mode.RAW, b));
            }
        }
        return names;
    }

    /** Random programs, each with one bound; the key modes alternate. */
    static List<String> random(CommunicationModel m, int count) {
        List<String> names = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            names.add(name("random/" + i, m, C6Oracle.Mode.values()[i / 8 % 2], C8Programs.randomBound(i)));
        }
        return names;
    }

    private static String name(String program, CommunicationModel m, C6Oracle.Mode k, int b) {
        return String.join("@", program, m.name(), k.name(), Integer.toString(b));
    }

    static void expectOff(List<String> names) throws Exception {
        expect(names.stream().map(n -> n + OFF).toList());
    }

    static void expectAgent(List<String> names) throws Exception {
        expect(names.stream().map(n -> n + AGENT).toList());
    }

    /** What the case shows; fails if something differs. */
    static String shown(String name) throws Exception {
        expect(List.of(name));
        List<String> d = new ArrayList<>();
        return run(name, d).out().lines().filter(l -> l.startsWith(C8Child.RESULT + "\t")).findFirst().orElseThrow()
                .split("\t", -1)[1];
    }

    /** The lines of the text of a case with this beginning; fails if something differs. */
    static List<String> lines(String name, String start) throws Exception {
        expect(List.of(name));
        return run(name, new ArrayList<>()).out().lines().map(String::strip).filter(l -> l.startsWith(start)
                && !l.startsWith(C8Child.RESULT)).toList();
    }

    /** The JVM is ended by the tool: with this code, and with this as its last line. */
    static List<String> halts(String name, int code, String lastLine) throws Exception {
        List<String> d = new ArrayList<>();
        Ended e = run(name, d);
        List<String> lines = e.out().lines().filter(l -> !l.isBlank()).toList();
        if (e.code() != code) {
            d.add("exit code " + e.code() + ", expected " + code);
        }
        if (lines.isEmpty() || !lines.get(lines.size() - 1).startsWith(lastLine)) {
            d.add("the last line does not begin with " + lastLine);
        }
        if (e.out().contains(C8Child.NOT_HALTED) || e.out().contains(C8Child.RESULT)) {
            d.add("the process went on after the report");
        }
        System.out.println("C8 " + name + ": exit code " + e.code() + ", " + lastLine + (d.isEmpty() ? " ok" : " WRONG "
                + d));
        assertTrue(d.isEmpty(), () -> name + ": " + d + "\n" + e.out());
        return lines;
    }

    /** Fails with all differences of all cases. */
    static void expect(List<String> names) throws Exception {
        assertFalse(names.isEmpty(), "no case");
        ExecutorService pool = Executors.newFixedThreadPool(PARALLEL);
        List<String> wrong = new ArrayList<>();
        try {
            List<Future<String>> all = names.stream().map(n -> pool.submit(() -> one(n))).toList();
            for (Future<String> f : all) {
                String w = f.get();
                if (w != null) {
                    wrong.add(w);
                }
            }
        } finally {
            pool.shutdownNow();
        }
        assertTrue(wrong.isEmpty(), () -> wrong.size() + " of " + names.size() + " cases differ:\n"
                + String.join("\n", wrong));
    }

    /** Each case ends by a time limit, and soon after it. One after another; the only comparison with a clock. */
    static void expectInTime(List<String> names) throws Exception {
        List<String> wrong = new ArrayList<>();
        for (String name : names) {
            String w = one(name, GENEROUS);
            if (w != null) {
                wrong.add(w);
            }
        }
        assertTrue(wrong.isEmpty(), () -> String.join("\n", wrong));
    }

    private static String one(String name) throws Exception {
        return one(name, 0);
    }

    /**
     * The time is that of the whole child: JMC's classes are loaded in it, and executions come before the limit. So it
     * is compared only if {@code factor} is not 0; else the case demands the reason TIME, and that the JVM ends.
     */
    private static String one(String name, int factor) throws Exception {
        List<String> d = new ArrayList<>();
        Ended ended = run(name, d);
        String out = ended.out();
        List<String> results = out.lines().filter(l -> l.startsWith(C8Child.RESULT + "\t")).toList();
        String shown = "";
        if (results.size() != 1) {
            d.add(results.size() + " result lines instead of 1");
        } else {
            String[] f = results.get(0).split("\t", -1);
            shown = f[1] + " in " + f[2] + " ms";
            if (!f[3].isEmpty()) {
                d.add(f[3]);
            }
            if (ended.code() != (f[3].isEmpty() ? 0 : 1)) {
                d.add("the exit code " + ended.code() + " does not fit the result line");
            }
            if (name.endsWith(AGENT) && !out.contains("C8-AGENT")) {
                d.add("the agent did not run");
            }
            C8Programs.Prog p = C8Programs.ALL.get(name.split("@")[0]);
            boolean total = name.startsWith("jvm/total-limit");
            if (p != null && "TIME".equals(p.instead()) || name.contains("/LOOP/") || total) {
                long bound = (total ? C8Child.TOTAL : C8Child.ITERATION) + 50 + 2 * C8Child.DRAIN;
                System.out.println("MEASURED " + name + " " + f[2] + " ms bound " + bound);
                if (factor > 0 && Long.parseLong(f[2]) > factor * bound) {
                    d.add("took " + f[2] + " ms, more than " + factor + " times the bound " + bound);
                }
            }
        }
        System.out.println("C8 " + name + ": " + shown + (d.isEmpty() ? " ok" : " WRONG " + d));
        List<String> lines = out.lines().toList();
        return d.isEmpty() ? null : name + ": " + shown + " " + d + "\n"
                + String.join("\n", lines.subList(Math.max(0, lines.size() - 25), lines.size()));
    }

    private record Ended(String out, int code) {}

    /** A jar with nothing but the name of the agent, whose class is on the class path. */
    private static Path agent() throws IOException {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().put(new Attributes.Name("Premain-Class"), C8Agent.class.getName());
        Path jar = Files.createTempFile("c8-agent", ".jar");
        jar.toFile().deleteOnExit();
        new JarOutputStream(Files.newOutputStream(jar), manifest).close();
        return jar;
    }

    private static Ended run(String name, List<String> d) throws Exception {
        boolean off = name.endsWith(OFF);
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java")
                .toString(), "-ea", "-Xmx1g", "-Djmc.reset.deliveryWaitMillis=300"));
        if (!off) {
            command.addAll(List.of(C5Adapter.DEBUG_CHECKS, "-Djmc.must.checkPrefixes=true"));
        }
        if (name.endsWith(AGENT)) {
            command.addAll(List.of("-javaagent:" + agent(), "-D" + C8Child.AGENT + "=true"));
        }
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), C8Child.class.getName(),
                name.replace(OFF, "").replace(AGENT, "")));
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
            if (!p.waitFor(DEADLINE, TimeUnit.MILLISECONDS)) {
                p.destroyForcibly();
                p.waitFor(10, TimeUnit.SECONDS);
                d.add("the JVM did not end and was destroyed");
            }
            return new Ended(new String(out.get(10, TimeUnit.SECONDS), StandardCharsets.UTF_8), p.exitValue());
        } finally {
            p.destroyForcibly();
        }
    }
}
