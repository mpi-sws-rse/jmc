package org.mpi_sws.jmc.mp.cutoff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mpi_sws.jmc.strategies.must.CutoffRun;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.jar.Attributes;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Collectors;

/**
 * The end of the JVM (DESIGN-A.md 4.2, "One run per JVM", and L11) and the runs with an agent (4.5, L21).
 *
 * <p>Derived: the tool prints the verdict with the assumptions, flushes, and halts. So with a shutdown hook that hangs,
 * a user thread that never ends and 1.4 MB of output before, the JVM still ends, the hook does not run, exactly one
 * complete result line is there, and each verdict has an exit code of its own. Kills: {@code halt} replaced by
 * {@code exit}, flush left out.
 *
 * <p>The user thread waits without a time limit. If it runs instead, it could still act in the program, so the run is
 * UNKNOWN(REFUSED) and names it; the JVM ends all the same.
 *
 * <p>With {@code -javaagent} the result is UNKNOWN(ISOLATION_RUN), both for a program that passes and for one that
 * fails.
 */
class LifecycleExitTest {

    private static final String LABELS = "(A-det), (O-iso), (O-D), (O-val), (S), (E), (Clean-up), (Effectiveness), (P),"
            + " (B), (R), (A-enum, part C), (Engine)";

    /** A premise is a line of the text that begins with its label. With a new one the line has to change too. */
    @Test
    void labelsOfTheLine_areThoseOfTheText() {
        assertEquals(LABELS, CutoffRun.ASSUMPTIONS.lines().filter(l -> l.startsWith("("))
                .map(l -> l.substring(0, l.indexOf(')') + 1)).collect(Collectors.joining(", ")));
    }

    private static void halted(String name, String verdict, String reason) throws Exception {
        halted(List.of(name), verdict, reason);
    }

    /** Runs the case that the first argument names; returns the result line. */
    private static String halted(List<String> args, String verdict, String reason) throws Exception {
        String name = args.get(0);
        LifecycleCase c = LifecycleCases.byName(name);
        LifecycleJvm.Child child = LifecycleJvm.start(List.of(), LifecycleHaltMain.class, args,
                c.maxMs + 60_000);
        List<String> lines = child.out().lines().filter(l -> l.startsWith("CUTOFF-RESULT")).toList();
        System.out.println("LIFECYCLE-EXIT " + args + " exit " + child.exit() + " destroyed " + child.destroyed() + " "
                + lines);
        assertFalse(child.destroyed(), "the JVM did not end by itself");
        assertEquals(LifecycleBridge.exitCode(verdict), child.exit(), "exit code: " + lines);
        assertEquals(1, lines.size(), "result lines: " + lines);
        assertTrue(lines.get(0).contains("verdict=" + verdict + " ") && lines.get(0).contains("reason=" + reason)
                && lines.get(0).contains("detail="), "the complete result: " + lines.get(0));
        assertEquals(LifecycleHaltMain.LINES, child.out().lines().filter(l -> l.startsWith("filler ")).count());
        // The text is there for every verdict; SAFE names each premise in its line too, and comes directly after it.
        String text = child.out().replace(System.lineSeparator(), "\n");
        assertTrue(text.contains(CutoffRun.ASSUMPTIONS + "\n"), "the assumptions are printed");
        assertEquals(verdict.equals("SAFE"), lines.get(0).contains("assuming"), lines.get(0));
        if (verdict.equals("SAFE")) {
            assertTrue(lines.get(0).endsWith(" assuming " + LABELS), lines.get(0));
            assertTrue(text.contains(CutoffRun.ASSUMPTIONS + "\n" + lines.get(0)), "the text is directly above");
        }
        assertFalse(child.out().contains("SHUTDOWN-HOOK-RAN"), "a shutdown hook ran");
        assertFalse(child.out().contains("AFTER-HALT"), "the tool returned");
        return lines.get(0);
    }

    @Test
    void halt_safe() throws Exception {
        halted("normal/send-recv", "SAFE", "-");
    }

    /** The same program; the user thread runs for ever. */
    @Test
    void halt_unknown_plainThreadRuns() throws Exception {
        String line = halted(List.of("normal/send-recv", LifecycleHaltMain.LOOPS), "UNKNOWN", "REFUSED");
        assertTrue(line.contains(
                "not supported: a thread that JMC does not control still runs at the end of the check"), line);
        assertTrue(line.contains("\"" + LifecycleHaltMain.THREAD + "\""), line);
    }

    @Test
    void halt_unsafe() throws Exception {
        halted("genuine/after-calls", "UNSAFE", "-");
    }

    /** A process thread still loops when the JVM ends. */
    @Test
    void halt_unknown_threadStillRuns() throws Exception {
        halted("history/C-cleanup-loops-1", "UNKNOWN", "CLEANUP");
    }

    @Test
    void halt_unknown_checkThreadStillRuns() throws Exception {
        halted("time/init-loops", "UNKNOWN", "TIME");
    }

    @Test
    void exitCodes_differ() {
        assertEquals(3, Set.of(LifecycleBridge.exitCode("SAFE"), LifecycleBridge.exitCode("UNSAFE"),
                LifecycleBridge.exitCode("UNKNOWN")).size());
    }

    @Test
    void agent_neverConclusive(@TempDir Path dir) throws Exception {
        Manifest manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", LifecycleAgent.class.getName());
        Path jar = dir.resolve("agent.jar");
        try (OutputStream out = Files.newOutputStream(jar); JarOutputStream j = new JarOutputStream(out, manifest)) {
            j.finish();
        }
        for (String name : List.of("normal/send-recv", "genuine/after-calls")) {
            LifecycleJvm.Child child = LifecycleJvm.start(List.of("-javaagent:" + jar), LifecycleChildMain.class,
                    List.of(name), 90_000);
            System.out.println("LIFECYCLE-AGENT " + name + " " + child.results());
            assertTrue(child.out().contains("agent present"), "control: the agent was loaded");
            assertEquals(List.of(), LifecycleJvm.compare(LifecycleCase.unknown(name, "ISOLATION_RUN"), child), name);
        }
    }
}
