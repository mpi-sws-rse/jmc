package org.mpi_sws.jmc.test.checker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.integrations.junit5.engine.JmcTestExecutor;
import org.mpi_sws.jmc.util.ExceptionUtil;

/** A test that replays an execution fails if any task fails in it, not only main. */
public class ReplayFailsTest {
    volatile int x;

    public void worker() throws Exception {
        x = 0;
        Thread t = new Thread(() -> {
            if (x == 1) {
                throw new AssertionError("worker saw 1");
            }
        });
        t.start();
        x = 1;
        t.join();
    }

    public void main() throws Exception {
        x = 0;
        Thread t = new Thread(() -> x = 1);
        t.start();
        int seen = x;
        t.join();
        if (seen == 1) {
            throw new AssertionError("main saw 1");
        }
    }

    /** As {@link #worker()}, but main ends at a failed assumption. */
    public void haltedMain() throws Exception {
        x = 1;
        Thread t = new Thread(() -> {
            if (x == 1) {
                throw new AssertionError("worker saw 1");
            }
        });
        t.start();
        t.join();
        JmcAssume.assume(false);
    }

    /** Has no failure, and main ends at a failed assumption. */
    public void onlyHalted() {
        JmcAssume.assume(false);
    }

    /** As {@link #worker()}, without the failure. */
    public void repaired() throws Exception {
        x = 0;
        Thread t = new Thread(() -> {
            if (x == 2) {
                throw new AssertionError("worker saw 2");
            }
        });
        t.start();
        x = 1;
        t.join();
    }

    @ParameterizedTest
    @CsvSource({
        "trust, worker", "random, worker", "pct, worker", "fair-pct, worker",
        "trust, haltedMain", "random, haltedMain",
        "trust, main", "random, main", "pct, main", "fair-pct, main"
    })
    void aFailureIsFoundAgain(String strategy, String program, @TempDir Path reports) throws Exception {
        Method method = ReplayFailsTest.class.getMethod(program);
        JmcCheckerException found = assertThrows(JmcCheckerException.class,
                () -> JmcTestExecutor.execute(method, new ReplayFailsTest(), configuration(strategy, reports)));
        JmcCheckerException again = assertThrows(JmcCheckerException.class,
                () -> JmcTestExecutor.executeReplay(method, new ReplayFailsTest(), configuration(strategy, reports)));
        String text = (program.equals("main") ? "main" : "worker") + " saw 1";
        assertTrue(textOf(found).contains(text), textOf(found));
        assertTrue(textOf(again).contains(text), textOf(again));
        // What a test that expects the failure asks for.
        assertTrue(ExceptionUtil.isAssertionError(again.getCause()), "cause: " + again.getCause());
    }

    /** What a receiver has seen; no part of the program. */
    @JmcIgnoreInstrumentation
    static final class Seen {
        static final List<Object> RECEIVERS = new ArrayList<>();
    }

    /** Fails always; notes its receiver. */
    public void notesItsReceiver() {
        Seen.RECEIVERS.add(this);
        throw new AssertionError("always");
    }

    @Test
    void aReplayUnderTrustIsOneRunOnTheReceiver(@TempDir Path reports) throws Exception {
        Method method = ReplayFailsTest.class.getMethod("notesItsReceiver");
        ReplayFailsTest receiver = new ReplayFailsTest();
        assertThrows(JmcCheckerException.class,
                () -> JmcTestExecutor.execute(method, receiver, configuration("trust", reports)));
        Seen.RECEIVERS.clear();
        JmcCheckerException e = assertThrows(JmcCheckerException.class,
                () -> JmcTestExecutor.executeReplay(method, receiver, configuration("trust", reports)));
        assertTrue(e.getMessage().contains("always"), e.getMessage());
        assertEquals(1, Seen.RECEIVERS.size());
        assertSame(receiver, Seen.RECEIVERS.get(0));
    }

    /** A program that has been repaired since. */
    @ParameterizedTest
    @CsvSource({"trust, repaired", "random, repaired", "trust, onlyHalted", "random, onlyHalted"})
    void aRepairedProgramPasses(String strategy, String program, @TempDir Path reports) throws Exception {
        assertThrows(JmcCheckerException.class, () -> JmcTestExecutor.execute(
                ReplayFailsTest.class.getMethod("worker"), new ReplayFailsTest(), configuration(strategy, reports)));
        JmcTestExecutor.executeReplay(
                ReplayFailsTest.class.getMethod(program), new ReplayFailsTest(), configuration(strategy, reports));
    }

    private static JmcCheckerConfiguration configuration(String strategy, Path reports) throws Exception {
        return new JmcCheckerConfiguration.Builder().strategyType(strategy).seed(5L).numIterations(500)
                .reportPath(reports.toString()).build();
    }

    private static String textOf(Throwable thrown) {
        StringWriter text = new StringWriter();
        thrown.printStackTrace(new PrintWriter(text));
        return text.toString();
    }
}
