package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.TimeUnit;

/**
 * An obligation in a JVM of its own without a test engine, whose threads JMC would leave out. The thread of the path
 * solver lives when JMC looks for threads that it does not control.
 */
class C6LastLookTest {

    private static final String RESULT = "OBLIGATION ";

    @TempDir
    Path directory;

    private String run(String name) throws Exception {
        Path out = directory.resolve(name);
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-ea",
                "-cp", System.getProperty("java.class.path"), Child.class.getName(), name)
                .redirectErrorStream(true).redirectOutput(out.toFile()).start();
        try {
            assertTrue(p.waitFor(120, TimeUnit.SECONDS), name + ": the child does not end");
        } finally {
            p.destroyForcibly();
        }
        String all = Files.readString(out);
        String line = all.lines().filter(l -> l.startsWith(RESULT)).findFirst().orElse("no result\n" + all);
        System.out.println(name + ": " + line);
        return line;
    }

    @Test
    void threadOfTheSolver_isLeftOut() throws Exception {
        assertEquals(RESULT + "PROVED_UNDER_THE_ASSUMPTIONS solver alive true", run("ordinary"));
    }

    /** The control: a thread of the user is not left out, and nothing is proved. */
    @Test
    void timerOfTheUser_isUnsupported() throws Exception {
        String line = run("timer");
        assertTrue(line.startsWith(RESULT + "UNSUPPORTED solver alive true"), line);
        assertTrue(line.contains("java.util.TimerThread \"left timer\""), line);
    }

    /** A thread for which the user vouches is a limit of the result, and nothing is proved. */
    @Test
    void limitThatIsNoted_isUnsupported() throws Exception {
        String line = run("vouched");
        assertTrue(line.startsWith(RESULT + "UNSUPPORTED solver alive true"), line);
        assertTrue(line.contains("a proof would hold only under a limit: a thread that JMC does not control could still"
                + " run at the end of the check (java.util.TimerThread \"left timer\""), line);
    }

    static final class Child {

        public static void main(String[] args) {
            String out;
            try {
                if (args[0].equals("vouched")) {
                    System.setProperty("jmc.threads.vouched", "left timer");
                }
                if (!args[0].equals("ordinary")) {
                    new Timer("left timer", true).schedule(new TimerTask() {
                        @Override
                        public void run() { }
                    }, TimeUnit.HOURS.toMillis(1));
                }
                boolean[] alive = new boolean[1];
                ObligationRunner runner = C5SmokeTest.runner(TsExamples.requestReply(), 1,
                        TsExamples.requestReplyTemplates());
                runner.onStrategy = s -> alive[0] |= Thread.getAllStackTraces().keySet().stream()
                        .anyMatch(t -> t.getName().equals("jmc-path-solver"));
                Report r = runner.run();
                out = r.answer().name() + " solver alive " + alive[0]
                        + (r.answer() == Answer.UNSUPPORTED ? " " + r.toString().replace('\n', ' ') : "");
            } catch (Throwable t) {
                out = "threw " + t;
            }
            System.out.println("\n" + RESULT + out);
            System.out.flush();
            Runtime.getRuntime().halt(0);
        }
    }
}
