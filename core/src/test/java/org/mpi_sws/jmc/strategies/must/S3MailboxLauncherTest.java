package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.cli.MpLauncher;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.runtime.HaltCheckerException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * PRESENT BEHAVIOUR WHOSE INTENT IS OPEN, not a wanted result: what the launcher prints after {@code must} has refused
 * a send of the model MBOX. The question whether {@code exhausted()} should be true then was put to the JMC session on
 * 2026-12-28. If main changes, change the expected values. The file uses nothing of the symbolic conditions, so it also
 * runs on main cc4bc211. S3-TESTS, section 14, change 8.
 */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S3MailboxLauncherTest {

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
        private final String end;

        /**
         * A program.
         *
         * @param args {@code main} or {@code client}, who sends; and {@code clean}: no refused send; {@code alone}: the
         *     sender does not catch the refusal; {@code return}, {@code ok}, {@code timeout}: it catches it and then
         *     ends so
         */
        public Program(String... args) {
            byMain = args[0].equals("main");
            end = args[1];
        }

        @Override
        public void run() {
            MpProcess.Handle server = MpProcess.spawn("server", () -> Channel.recv(CommunicationModel.P2P));
            MpProcess.Handle client = MpProcess.spawn("client", () -> {
                Channel.send(CommunicationModel.P2P, server.tid(), new Number(1));
                if (!byMain) {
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
            try {
                Channel.send(CommunicationModel.MBOX, server.tid(), new Number(2));
            } catch (RuntimeException e) {
                switch (end) {
                    case "alone" -> throw e;
                    case "ok" -> throw HaltCheckerException.ok();
                    case "timeout" -> throw HaltCheckerException.timeout();
                    default -> {
                        return;
                    }
                }
            }
            throw new IllegalStateException("not refused");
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
        System.out.println("MBOX $ MpLauncher " + String.join(" ", args));
        for (String l : Files.readAllLines(out)) {
            if (l.matches("(graphs|lookups|verdict|FAILED|stop_reason): .*")) {
                System.out.println("MBOX   " + l);
                if (!l.startsWith("stop_reason")) {
                    s.append("; ").append(l.replaceAll(" +", " "));
                }
            }
        }
        System.out.println("MBOX   exit status " + p.exitValue());
        return s.toString();
    }

    private String export(String end) throws Exception {
        Path file = Files.createTempDirectory(dir, "export").resolve("export.jsonl");
        String s = launch("export", end, "--out", file.toString());
        List<String> lines = Files.readAllLines(file);
        System.out.println("MBOX   header " + lines.get(0));
        String word = lines.get(0).replaceAll(".*\"enumeration\": *\"([a-z]*)\".*", "$1");
        return s + "; header " + word + ", summaries " + (lines.size() - 1);
    }

    /** The online check against the complete export of the clean program. */
    private String online(String end) throws Exception {
        Path spec = Files.createTempDirectory(dir, "spec").resolve("spec.jsonl");
        assertEquals("exit 0; graphs: 1 distinct complete, 0 distinct blocked; stack exhausted",
                launch("export", "main,clean", "--out", spec.toString()));
        return launch("online", end, "--spec", spec.toString());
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
    void openQuestion_refusalReported_stackExhausted() throws Exception {
        for (String end : List.of("client,alone", "client,return", "main,alone", "main,return")) {
            String why = end.startsWith("client") ? MBOX : "main performs a send";
            assertEquals("exit 2" + NOTHING + "; FAILED", failed(launch("count", end), MBOX), end);
            assertEquals("exit 2" + NOTHING + "; FAILED; header aborted, summaries 0", failed(export(end), why), end);
            assertEquals("exit 2" + NOTHING + NO_LOOKUP + "; verdict: partial; FAILED", failed(online(end), why), end);
        }
    }

    /** Here nothing in the output tells of the refusal: the words are those of a complete exploration. */
    @Test
    void openQuestion_refusalSwallowed_saysConformsAndComplete() throws Exception {
        for (String end : List.of("client,ok", "client,timeout", "main,ok", "main,timeout")) {
            assertEquals("exit 0" + NOTHING, launch("count", end), end);
            assertEquals("exit 0" + NOTHING + "; header complete, summaries 0", export(end), end);
            assertEquals("exit 0" + NOTHING + NO_LOOKUP + "; verdict: conforms", online(end), end);
        }
    }

    @Test
    void openQuestion_exhaustedOfTheStrategy() {
        for (String end : List.of("client,alone", "client,return", "client,ok", "client,timeout", "main,alone",
                "main,return", "main,ok", "main,timeout")) {
            MustStrategy s = new MustStrategy(1L, "build/test-results/s3-mailbox");
            String error = "none";
            try {
                new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("must")
                        .strategyConstructor(c -> s).numIterations(50).seed(1L)
                        .reportPath("build/test-results/s3-mailbox").build()).check(new JmcFunctionalTestTarget(end,
                                () -> MpProcess.runMain(new Program(end.split(",")))));
            } catch (Exception e) {
                error = String.valueOf(e.getMessage());
            }
            System.out.println("MBOX strategy " + end + ": exhausted=" + s.exhausted() + " complete="
                    + s.distinctCompleteGraphs() + " kind=" + s.failureKind() + " error=" + error);
            boolean swallowed = end.endsWith("ok") || end.endsWith("timeout");
            assertEquals(!swallowed, error.contains("MBOX"), end + ": " + error);
            assertTrue(s.exhausted(), end);
            assertEquals(0, s.distinctCompleteGraphs(), end);
        }
    }
}
