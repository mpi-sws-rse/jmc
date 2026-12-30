package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.JmcRandom;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.mp.cli.MpLauncher;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.runtime.HaltCheckerException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * What the launcher prints after {@code must} has refused a send of the model MBOX: a failure, also if the program
 * catches the refusal and then ends the check itself, as if everything had been explored.
 */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CaughtRefusalLauncherTest {

    @TempDir
    Path dir;

    /**
     * A client sends a number to a server; then the client or main sends one with the model MBOX, which is refused. In
     * an export and an online check any send of main is refused, for that reason; the refusal of MBOX is seen there
     * only if the client sends.
     */
    public static final class Program implements MpProgram {

        /**
         * A message.
         *
         * @param n the number
         */
        @Tag("Number")
        public record Number(int n) implements MpMessage {}

        private final boolean byMain;
        private final boolean guard;
        private final boolean random;
        private final boolean lock;
        private final int branch;
        private final boolean miss;
        private final String end;

        /**
         * A program.
         *
         * @param args {@code main} or {@code client}, who sends (or, with {@code random-} before it, asks for a
         *     random number instead; with {@code lock-}, for a lock with a time limit), or {@code guard}: main receives with a guard that throws; and {@code clean}: no refused send; {@code clean-ok}, {@code clean-timeout}: none, and the sender ends the check; {@code alone}: the
         *     sender does not catch the refusal; {@code return}, {@code ok}, {@code timeout}: it catches it and then
         *     ends so; and, if given, the number from 0 to 3 that the client must choose first to make the call; and, if
         *     given, {@code miss}: with another number it sends something else
         */
        public Program(String... args) {
            byMain = args[0].endsWith("main");
            random = args[0].startsWith("random-");
            lock = args[0].startsWith("lock-");
            guard = args[0].equals("guard");
            end = args[1];
            branch = args.length > 2 ? Integer.parseInt(args[2]) : -1;
            miss = args.length > 3;
        }

        /** Main receives with a guard that throws when the message comes. */
        private void receiveWithABrokenGuard() {
            Tid main = MpProcess.self();
            MpProcess.Handle client =
                    MpProcess.spawn("client", () -> Channel.send(CommunicationModel.P2P, main, new Number(1)));
            try {
                Channel.recv(CommunicationModel.P2P, m -> {
                    throw new IllegalStateException("the guard is broken");
                });
            } catch (RuntimeException e) {
                end(e);
                client.await();
                return;
            }
            throw new IllegalStateException("no fault");
        }

        @Override
        public void run() {
            if (guard) {
                receiveWithABrokenGuard();
                return;
            }
            MpProcess.Handle server = MpProcess.spawn("server", () -> Channel.recv(CommunicationModel.P2P));
            MpProcess.Handle client = MpProcess.spawn("client", () -> {
                boolean asks = branch < 0 || Nondet.chooseIndex(4) == branch;
                Channel.send(CommunicationModel.P2P, server.tid(), new Number(miss && !asks ? 9 : 1));
                if (!byMain && asks) {
                    refused(server);
                }
            });
            server.await();
            client.await();
            if (byMain) {
                refused(server);
            }
        }

        private void refused(MpProcess.Handle server) {
            if (end.equals("clean")) {
                return;
            }
            if (end.equals("clean-ok")) {
                throw HaltCheckerException.ok();
            }
            if (end.equals("clean-timeout")) {
                throw HaltCheckerException.timeout();
            }
            try {
                if (random) {
                    new JmcRandom().nextInt(2);
                } else if (lock) {
                    lockWithATimeLimit();
                } else {
                    Channel.send(CommunicationModel.MBOX, server.tid(), new Number(2));
                }
            } catch (RuntimeException e) {
                end(e);
                return;
            }
            throw new IllegalStateException("not refused");
        }

        /** A call that JMC itself refuses, not the strategy. */
        private static void lockWithATimeLimit() {
            try {
                new JmcReentrantLock(new Object()).tryLock(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        }

        private void end(RuntimeException caught) {
            switch (end) {
                case "alone" -> throw caught;
                case "ok" -> throw HaltCheckerException.ok();
                case "timeout" -> throw HaltCheckerException.timeout();
                default -> {
                    // goes on
                }
            }
        }

        @Override
        public String programName() {
            return "mailbox";
        }

        @Override
        public String size() {
            return "1";
        }

        @Override
        public CommunicationModel model() {
            return CommunicationModel.P2P;
        }

        @Override
        public List<String> rolesInSpawnOrder() {
            return List.of("server", "client");
        }
    }

    /** Runs the launcher in a JVM of its own; the status and the lines that say how the run ended. */
    private String launch(String command, String end, String... options) throws Exception {
        Path run = Files.createTempDirectory(dir, "run");
        Path out = run.resolve("out");
        List<String> args = new ArrayList<>(List.of(command, "--program", Program.class.getName() + ":" + end, "--seed",
                "1", "--report-dir", run.resolve("report").toString()));
        args.addAll(List.of(options));
        List<String> cmd = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea", "-cp",
                System.getProperty("java.class.path"), MpLauncher.class.getName()));
        cmd.addAll(args);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(100, TimeUnit.SECONDS), "the child does not end");
        } finally {
            p.destroyForcibly().waitFor();
        }
        StringBuilder s = new StringBuilder("exit " + p.exitValue());
        System.out.println("$ MpLauncher " + String.join(" ", args));
        for (String l : Files.readAllLines(out)) {
            if (l.matches("(graphs|lookups|verdict|incomplete|FAILED|stop_reason): .*")) {
                System.out.println("  " + l);
                if (!l.startsWith("stop_reason")) {
                    s.append("; ").append(l.replaceAll(" +", " "));
                }
            }
        }
        System.out.println("  exit status " + p.exitValue());
        return s.toString();
    }

    private String export(String end) throws Exception {
        Path file = Files.createTempDirectory(dir, "export").resolve("export.jsonl");
        String s = launch("export", end, "--out", file.toString());
        List<String> lines = Files.readAllLines(file);
        System.out.println("  header " + lines.get(0));
        String word = lines.get(0).replaceAll(".*\"enumeration\": *\"([a-z]*)\".*", "$1");
        return s + "; header " + word + ", summaries " + (lines.size() - 1);
    }

    /** The online check against the complete export of the clean program. */
    private String online(String end, String... options) throws Exception {
        Path spec = Files.createTempDirectory(dir, "spec").resolve("spec.jsonl");
        assertEquals("exit 0; graphs: 1 distinct complete, 0 distinct blocked; stack exhausted",
                launch("export", "main,clean", "--out", spec.toString()));
        List<String> all = new ArrayList<>(List.of("--spec", spec.toString()));
        all.addAll(List.of(options));
        return launch("online", end, all.toArray(new String[0]));
    }

    private static final String NOTHING = "; graphs: 0 distinct complete, 0 distinct blocked; stack exhausted";
    private static final String NO_LOOKUP = "; lookups: 0 (0 found, 0 signature misses, 0 not found)";

    private static final String MBOX = "uses model MBOX, which must does not support";

    private static String failed(String s, String why) {
        int i = s.indexOf("; FAILED: ");
        assertTrue(i > 0 && s.substring(i).contains(why), s);
        int end = s.indexOf("; header");
        return s.substring(0, i) + "; FAILED" + (end < 0 ? "" : s.substring(end));
    }

    @Test
    void refusalIsReported() throws Exception {
        for (String end : List.of("client,alone", "client,return", "client,ok", "client,timeout", "main,alone",
                "main,return", "main,ok", "main,timeout")) {
            String why = end.startsWith("client") ? MBOX : "main performs a send";
            // Main, which gets what the client has thrown, ends the check itself with these two.
            String nothing =
                    end.endsWith("ok") || end.endsWith("timeout")
                            ? NOTHING.replace("stack exhausted", "stack not exhausted")
                            : NOTHING;
            assertEquals("exit 2" + nothing + "; FAILED", failed(launch("count", end), MBOX), end);
            assertEquals("exit 2" + nothing + "; FAILED; header aborted, summaries 0", failed(export(end), why), end);
            assertEquals("exit 2" + nothing + NO_LOOKUP + "; verdict: partial; FAILED", failed(online(end), why), end);
        }
    }

    /** A random number: must gives none. A refusal, so not the status of a violation, whoever asks. */
    @Test
    void randomNumberIsRefused() throws Exception {
        for (String end : List.of("random-client,alone", "random-client,return", "random-client,ok",
                "random-main,alone", "random-main,return", "random-main,ok")) {
            // As above: main ends the check itself with this one.
            String nothing = end.endsWith("ok") ? NOTHING.replace("stack exhausted", "stack not exhausted") : NOTHING;
            assertEquals("exit 2" + nothing + "; FAILED",
                    failed(launch("count", end), "RANDOM_VALUE is not supported by the strategy must"), end);
        }
    }

    /** A call that JMC refuses under every strategy: the status of a refusal too, whoever makes the call. */
    @Test
    void callThatJmcRefusesIsNoViolation() throws Exception {
        String why = "not supported: java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)";
        for (String end : List.of("lock-client,alone", "lock-client,return", "lock-client,ok", "lock-main,alone",
                "lock-main,return", "lock-main,ok")) {
            String s = launch("count", end);
            assertTrue(s.startsWith("exit 2; ") && s.contains("; FAILED: " + why), end + ": " + s);
        }
        for (String end : List.of("lock-client,alone", "lock-main,alone")) {
            String s = launch("count", end, "--split", "2", "--k", "1");
            assertTrue(s.startsWith("exit 2; ") && s.contains(why), end + ", split: " + s);
        }
        // whatever the root explores first, some of these calls are made in a worker only
        int byAWorker = 0;
        for (int branch = 0; branch < 4; branch++) {
            String s = launch("count", "lock-client,alone," + branch, "--split", "2", "--k", "1");
            assertTrue(s.startsWith("exit 2; ") && s.contains(why), branch + ", split: " + s);
            byAWorker += s.contains("worker") ? 1 : 0;
        }
        assertTrue(byAWorker > 0, "no worker has made the call");
    }

    /** The online check has found a miss before the refused call, or not: with workers the same status. */
    @Test
    void missBeforeTheRefusalIsAViolation() throws Exception {
        int misses = 0;
        for (int branch = 0; branch < 4; branch++) {
            String program = "lock-client,alone," + branch + ",miss";
            String one = online(program);
            boolean miss = one.contains("; verdict: reports");
            assertTrue(one.startsWith(miss ? "exit 1; " : "exit 2; ") && one.contains("; FAILED: not supported"), one);
            String split = online(program, "--split", "2", "--k", "1");
            boolean splitMiss = split.contains("; verdict: reports");
            assertTrue(split.startsWith(splitMiss ? "exit 1; " : "exit 2; ") && split.contains("not supported"), split);
            misses += miss ? 1 : 0;
        }
        assertTrue(misses > 0 && misses < 4, misses + " of 4 with a miss before the refusal");
    }

    /** Without a refusal, a main that ends the check itself is no failure; the run is not complete either. */
    @Test
    void endOfMainWithoutARefusalIsIncomplete() throws Exception {
        String result = "exit 3; incomplete: the program ended the check with HaltCheckerException"
                + "; graphs: 0 distinct complete, 0 distinct blocked; stack not exhausted";
        for (String end : List.of("main,clean-ok", "main,clean-timeout")) {
            assertEquals(result, launch("count", end), end);
            assertEquals(result + "; header bounded, summaries 0", export(end), end);
            assertEquals(result + NO_LOOKUP + "; verdict: partial", online(end), end);
        }
    }

    /** A fault that the strategy finds while main waits: main gets it as the answer. */
    @Test
    void faultThatMainGetsAsAnAnswerIsReported() throws Exception {
        for (String end : List.of("guard,alone", "guard,return", "guard,ok", "guard,timeout")) {
            String s = launch("count", end);
            assertTrue(s.startsWith("exit 1; ") && s.contains("FAILED"), end + ": " + s);
        }
    }
}
