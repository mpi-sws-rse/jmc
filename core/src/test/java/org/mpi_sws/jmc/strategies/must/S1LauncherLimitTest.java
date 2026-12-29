package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.mp.cli.MpLauncher;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * What {@code MpLauncher online} and {@code export} say if main itself throws {@link HaltCheckerException#ok} or
 * {@link HaltCheckerException#timeout}. A refusal that main catches before is reported. Limit L7 (S1-API.md) remains
 * for the exception alone. For {@code count} see {@link S1NormalEndTest}. Every run is a JVM of its own, as the
 * launcher ends its JVM.
 */
@Timeout(value = 600, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class S1LauncherLimitTest {

    @TempDir
    Path dir;

    /** A client sends a number to a server; then main may have a refusal, and may throw. */
    public static final class Program implements MpProgram {

        /**
         * A message.
         *
         * @param n the number
         */
        @Tag("Number")
        public record Number(int n) implements MpMessage {}

        private final String refusal;
        private final String end;
        private final boolean choice;

        /**
         * A program.
         *
         * @param args {@code refusal} (a symbolic condition), {@code mbox} (a send of main) or
         *     {@code none}; {@code return}, {@code ok} or {@code timeout}, how main ends;
         *     {@code one} or {@code two}, the number of executions
         */
        public Program(String... args) {
            refusal = args[0];
            end = args[1];
            choice = args[2].equals("two");
        }

        @Override
        public void run() {
            boolean two = choice;
            MpProcess.Handle server = MpProcess.spawn("server", () -> Channel.recv(CommunicationModel.P2P));
            MpProcess.Handle client = MpProcess.spawn("client", () -> Channel.send(CommunicationModel.P2P,
                    server.tid(), new Number(two ? Nondet.choose(List.of(1, 2)) : 1)));
            server.await();
            client.await();
            if (refusal.equals("refusal")) {
                refuse(() -> Symbolic.eval(SymInt.variable("x").lt(0)));
            } else if (refusal.equals("mbox")) {
                refuse(() -> Channel.send(CommunicationModel.MBOX, server.tid(), new Number(2)));
            }
            switch (end) {
                case "ok" -> throw HaltCheckerException.ok();
                case "timeout" -> throw HaltCheckerException.timeout();
                default -> { }
            }
        }

        private static void refuse(Runnable event) {
            try {
                event.run();
            } catch (RuntimeException e) {
                return;
            }
            throw new IllegalStateException("not refused");
        }

        @Override
        public String programName() {
            return "launcher-limit";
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

    /** Runs the launcher; the exit status and the lines of its output that begin so, without the padding. */
    private String launch(List<String> lines, String command, String program, String... options) throws Exception {
        Path run = Files.createTempDirectory(dir, "run");
        Path out = run.resolve("out");
        List<String> cmd = new ArrayList<>(List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea", "-cp",
                System.getProperty("java.class.path"), MpLauncher.class.getName(), command, "--program",
                Program.class.getName() + ":" + program, "--seed", "1", "--report-dir",
                run.resolve("report").toString()));
        cmd.addAll(List.of(options));
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(100, TimeUnit.SECONDS), "the child does not end");
        } finally {
            p.destroyForcibly().waitFor();
        }
        StringBuilder s = new StringBuilder("exit " + p.exitValue());
        for (String l : Files.readAllLines(out)) {
            if (lines.stream().anyMatch(l::startsWith)) {
                s.append("; ").append(l.replaceAll(" +", " "));
            }
        }
        System.out.println("S1 launcher: " + command + " " + program + ": " + s + "\n" + Files.readString(out));
        return s.toString();
    }

    /** The online check of a program, against the complete export of the same program without refusal and throw. */
    private String online(String program) throws Exception {
        Path spec = Files.createTempDirectory(dir, "spec").resolve("spec.jsonl");
        String clean = "none,return," + program.substring(program.lastIndexOf(',') + 1);
        assertEquals("exit 0", launch(List.of(), "export", clean, "--out", spec.toString()));
        return launch(List.of("graphs:", "lookups:", "verdict:", "FAILED:"), "online", program, "--spec",
                spec.toString());
    }

    /** The export of a program, with the word of the header for the enumeration and the number of the summaries. */
    private String export(String program) throws Exception {
        Path file = Files.createTempDirectory(dir, "export").resolve("export.jsonl");
        String s = launch(List.of("graphs:", "FAILED:"), "export", program, "--out", file.toString());
        List<String> lines = Files.readAllLines(file);
        return s + "; header " + JsonParser.parseString(lines.get(0)).getAsJsonObject().get("enumeration").getAsString()
                + ", summaries " + (lines.size() - 1);
    }

    private static final String NOTHING = "; graphs: 0 distinct complete, 0 distinct blocked; stack exhausted";
    /** Work is left, or a symbolic condition was refused. */
    private static final String WORK_LEFT = "; graphs: 0 distinct complete, 0 distinct blocked; stack not exhausted";
    private static final String NO_LOOKUP = "; lookups: 0 (0 found, 0 signature misses, 0 not found)";
    /** The refusal of a send of main, in an export and an online check. */
    private static final String SEND = "main performs a send";
    private static final String CONDITION =
            "a symbolic condition (MP_CONSTRAINT_EVENT) evaluated by main is not supported";

    /** The output without the text of the line FAILED, which has to say why. */
    private static String failed(String s, String why) {
        int i = s.indexOf("; FAILED: ");
        assertTrue(i > 0 && s.substring(i).contains(why), s);
        int end = s.indexOf("; header");
        return s.substring(0, i) + "; FAILED" + (end < 0 ? "" : s.substring(end));
    }

    /** The control: without a refusal and without the exception both outputs are right. */
    @Test
    void cleanProgram() throws Exception {
        assertEquals("exit 0; graphs: 1 distinct complete, 0 distinct blocked; stack exhausted"
                + "; lookups: 1 (1 found, 0 signature misses, 0 not found); verdict: conforms",
                online("none,return,one"));
        assertEquals("exit 0; graphs: 1 distinct complete, 0 distinct blocked; stack exhausted"
                + "; header complete, summaries 1", export("none,return,one"));
    }

    /**
     * Main catches the refusal of a symbolic condition and throws ok or timeout, with and without work left on the
     * stack. The online check looked no execution up: it says "partial", has the status 2 and names the refusal.
     */
    @Test
    void swallowedCondition_online_isReported() throws Exception {
        for (String program : List.of("refusal,ok,one", "refusal,timeout,one", "refusal,ok,two")) {
            assertEquals("exit 2" + WORK_LEFT + NO_LOOKUP + "; verdict: partial; FAILED",
                    failed(online(program), CONDITION), program);
        }
    }

    /** In the same cases the header of the export says "aborted". */
    @Test
    void swallowedCondition_export_isReported() throws Exception {
        for (String program : List.of("refusal,ok,one", "refusal,timeout,one", "refusal,ok,two")) {
            assertEquals("exit 2" + WORK_LEFT + "; FAILED; header aborted, summaries 0",
                    failed(export(program), CONDITION), program);
        }
    }

    /** So is the refusal of a send of main. */
    @Test
    void swallowedSend_isReported() throws Exception {
        for (String program : List.of("mbox,ok,one", "mbox,timeout,one")) {
            assertEquals("exit 2" + NOTHING + NO_LOOKUP + "; verdict: partial; FAILED",
                    failed(online(program), SEND), program);
            assertEquals("exit 2" + NOTHING + "; FAILED; header aborted, summaries 0",
                    failed(export(program), SEND), program);
        }
    }

    /**
     * KNOWN LIMIT L7 (S1-API.md), not a wanted result, what remains of it: after the exception alone, without a
     * refusal, the online check says "conforms", with status 0, although it looked no execution up. Also in commit
     * 7ab24645.
     */
    @Test
    void knownLimitL7_online_withoutARefusal_saysConforms() throws Exception {
        for (String program : List.of("none,ok,one", "none,timeout,one")) {
            assertEquals("exit 0" + NOTHING + NO_LOOKUP + "; verdict: conforms", online(program), program);
        }
    }

    /**
     * KNOWN LIMIT L7 (S1-API.md), not a wanted result: in the same cases the export has the status 0, the header
     * "complete" and no summary. Also in commit 7ab24645 with the exception alone.
     */
    @Test
    void knownLimitL7_export_withoutARefusal_saysComplete() throws Exception {
        for (String program : List.of("none,ok,one", "none,timeout,one")) {
            assertEquals("exit 0" + NOTHING + "; header complete, summaries 0", export(program), program);
        }
    }

    /** Without the exception of main the launcher reports the refusal, and does not call the stack exhausted. */
    @Test
    void refusalAlone_isReported() throws Exception {
        assertEquals("exit 2" + WORK_LEFT + NO_LOOKUP + "; verdict: partial; FAILED",
                failed(online("refusal,return,one"), CONDITION));
        assertEquals("exit 2" + WORK_LEFT + "; FAILED; header aborted, summaries 0",
                failed(export("refusal,return,one"), CONDITION));
    }

    /** With work left on the stack the launcher says that the exploration is incomplete, but not why. */
    @Test
    void workLeft_isIncomplete() throws Exception {
        assertEquals("exit 3" + WORK_LEFT + NO_LOOKUP + "; verdict: partial", online("none,ok,two"));
        assertEquals("exit 3" + WORK_LEFT + "; header bounded, summaries 0", export("none,ok,two"));
    }
}
