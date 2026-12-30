package org.mpi_sws.jmc.mp.obligation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.api.util.concurrent.JmcReentrantLock;
import org.mpi_sws.jmc.runtime.CheckAssumptions;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.JmcRuntime;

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
        Path out = directory.resolve(name.replace('/', '-'));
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

    /** A check that JMC notes as incomplete, without a limit: nothing is proved. A failure stays one. */
    @Test
    void incompleteThatIsNoted_isUnsupported() throws Exception {
        unsupported("notes/incomplete", "a proof would hold only for an incomplete check: something not seen");
        assertEquals(RESULT + "FAILED solver alive true", run("notes/incomplete/fails"));
    }

    /** An assumption that JMC notes, without a limit: nothing is proved. A failure stays one. */
    @Test
    void assumptionThatIsNoted_isUnsupported() throws Exception {
        unsupported("notes/assumption", "a proof would hold only under an assumption: something holds");
        assertEquals(RESULT + "FAILED solver alive true", run("notes/assumption/fails"));
    }

    @Test
    void limit_isNamedFirst() throws Exception {
        unsupported("notes/assumption+incomplete+limit",
                "a proof would hold only under a limit: something not covered");
        unsupported("notes/assumption+incomplete",
                "a proof would hold only for an incomplete check: something not seen");
    }

    /** JMC refuses the check, not a call of the program: this thread holds a lock of JMC from before. */
    @Test
    void checkThatIsRefused_isNoCallOfTheProgram() throws Exception {
        unsupported("lock", "JMC refused the check before the program began: not supported: a check that starts"
                + " while a thread holds a lock");
    }

    private void unsupported(String name, String why) throws Exception {
        String line = run(name);
        assertTrue(line.startsWith(RESULT + "UNSUPPORTED solver alive true"), line);
        assertTrue(line.contains(why), line);
    }

    static final class Child {

        public static void main(String[] args) {
            String out;
            try {
                if (args[0].equals("vouched")) {
                    System.setProperty("jmc.threads.vouched", "left timer");
                }
                String[] c = args[0].split("/");
                if (c[0].equals("timer") || c[0].equals("vouched")) {
                    new Timer("left timer", true).schedule(new TimerTask() {
                        @Override
                        public void run() { }
                    }, TimeUnit.HOURS.toMillis(1));
                }
                if (c[0].equals("lock")) {
                    new JmcReentrantLock().lock();
                }
                boolean[] alive = new boolean[1];
                ObligationRunner runner = c[0].equals("notes") ? noting(c[1], c.length > 2)
                        : C5SmokeTest.runner(TsExamples.requestReply(), 1, TsExamples.requestReplyTemplates());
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

        /** One process that chooses. Its code has the notes made that {@code names} lists, while the check runs. */
        private static ObligationRunner noting(String names, boolean fails) {
            State start = State.of("S");
            Operation choice = Operation.choose(Value.of("a"), Value.of("b"));
            return C5SmokeTest.unscanned(C5SmokeTest.one(start, s -> choice, (s, v) -> {
                for (String name : names.split("\\+")) {
                    switch (name) {
                        case "limit" -> CheckLimits.note("something not covered");
                        case "incomplete" -> JmcRuntime.noteEndedByALimit("something not seen");
                        case "assumption" -> CheckAssumptions.note("something holds");
                        default -> throw new IllegalArgumentException(name);
                    }
                }
                return fails ? State.of("other") : start;
            }), 1, C5SmokeTest.at("T", start));
        }
    }
}
