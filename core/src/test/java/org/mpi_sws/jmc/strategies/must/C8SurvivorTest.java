package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.LocalKey;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.io.IOException;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Tests for mutants of commit 8 that all earlier tests let pass. Each run of the check has a JVM of its own with a hard
 * deadline. Expected results are from DESIGN-A.md 4.6, 2.2 and 4.8 (9). The cases with <em>damage</em> change private
 * data of the tool by reflection, since no program brings an intact tool into that state; each has the same program
 * without the damage as a control.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C8SurvivorTest {

    private static final CommunicationModel M = CommunicationModel.ASYN;
    private static final long DEADLINE = 60_000;
    private static final String RESULT = "SURVIVOR-RESULT ";

    // ---------------------------------------------------------------- runs of the check

    /** c8-73: a process that never ends after its iteration. 4.6: every reason but a finished search is INCOMPLETE. */
    @Test
    void aThreadThatDoesNotEndIsNoResult() throws Exception {
        both("cleanup", "INCOMPLETE CLEANUP truncated [] counts 0/1/0 keys 1/1 segments 1 damage 0");
    }

    /** c8-73, the other reason: a callback is still inside the tool at the tear-down (damage). */
    @Test
    void aLateCallbackIsNoResult() throws Exception {
        both("late-intact", "NONE_FOUND truncated [] counts 1/0/0 keys 2/0 segments 2 damage 0");
        both("late", "INCOMPLETE LATE_CALLBACK truncated [] counts 1/0/0 keys 2/0 segments 2 damage 1");
    }

    /** c8-136: a refused send does not complete its segment, whether its destination or its message is at fault. */
    @Test
    void aRefusedSendLeavesItsSegmentTruncated() throws Exception {
        both("send-to-nobody", "INCOMPLETE REFUSED truncated [3 1] counts 0/0/0 keys 2/1 segments 2 damage 0");
        both("send-names-nobody", "INCOMPLETE REFUSED truncated [3 1] counts 0/0/0 keys 2/1 segments 2 damage 0");
    }

    /**
     * c8-87: the {@code equals} of a declared state calls JMC, swallows the refusal and answers. The verdict is latched
     * then, so the answer is no result (4.8 (9)): the segment is neither counted nor entered. Compared were the empty
     * segment of r0 and the first one of r1.
     */
    @Test
    void anAnswerAfterALatchIsNotUsed() throws Exception {
        both("equals-calls-jmc", "INCOMPLETE EVALUATION truncated [] counts 0/0/0 keys 2/1 segments 2 damage 0");
    }

    /** c8-88: the same run; the evaluation itself changes no table (4.8 (9)). Reads the private tables. */
    @Test
    void anEvaluationDoesNotChangeTheTables() throws Exception {
        both("tables-after-a-latch", "INCOMPLETE EVALUATION tables 2/1 called true");
    }

    /**
     * c8-62 (damage): r1 fails in the first iteration and not in the second, where the declaration after its choice is
     * made unknown. Only the last segment of a process that failed in this iteration may be unknown (2.2; 4.6, step 5).
     * Compared: r0, r1 before and after the choice 0; then r0 again and r1 after the choice 1. The segment of r1 before
     * its choice is in the guide of the second iteration.
     */
    @Test
    void anEarlierFailureExcusesNothing() throws Exception {
        both("failed-before-intact", "NONE_FOUND truncated [] counts 1/1/0 keys 4/0 segments 5 damage 0");
        both("failed-before", "INCOMPLETE ENGINE truncated [] counts 1/0/0 keys 4/0 segments 5 damage 1");
    }

    /** c8-61 (damage): an event without evidence. The debug checks of the state are made in a declaration check too. */
    @Test
    void theStateIsCheckedInACheck() throws Exception {
        expect("evidence-intact", true, "NONE_FOUND truncated [] counts 1/0/0 keys 3/0 segments 3 damage 0");
        expect("evidence", true, "INCOMPLETE ENGINE truncated [] counts 0/0/0 keys 3/0 segments 3 damage 1");
    }

    /** c8-75 (damage): a segment is open although the search was finished; NONE_FOUND needs that none is. */
    @Test
    void anOpenSegmentAtTheEndIsNoResult() throws Exception {
        both("open-intact", "NONE_FOUND truncated [] counts 1/0/0 keys 2/0 segments 2 damage 0");
        both("open", "INCOMPLETE ENGINE truncated [3 0] counts 1/0/0 keys 2/0 segments 2 damage 1");
    }

    // ---------------------------------------------------------------- direct calls

    /** c8-68. */
    @Test
    void anUnknownDeclarationMakesNoSegment() {
        LocalKey key = new LocalKey(PrefixKey.START, List.of(), null);
        for (Declaration d : List.of(Declaration.NONE, Declaration.of(ValueKey.of("d")))) {
            assertDoesNotThrow(() -> new SegmentTable.Segment(2, "r0", key, List.of(), d,
                    DeclarationCheck.End.finished(), () -> null));
        }
        assertThrows(IllegalArgumentException.class, () -> new SegmentTable.Segment(2, "r0", key, List.of(),
                Declaration.UNKNOWN, DeclarationCheck.End.finished(), () -> null));
    }

    /** A process with a choice for each declaration but the first, which is that of the initial segment. */
    private static Graph graph(Declaration... declarations) {
        Graph g = new Graph();
        g.addProcess(1);
        if (declarations[0] != Declaration.UNKNOWN) {
            g.setInitial(1, declarations[0]);
        }
        for (int i = 1; i < declarations.length; i++) {
            Graph.Node n = g.append(1, new MpLabel.Nondet(2, 0), null);
            if (declarations[i] != Declaration.UNKNOWN) {
                g.setAfter(n.key, declarations[i]);
            }
        }
        return g;
    }

    private static final Declaration D = Declaration.of(ValueKey.of("d"));

    /** c8-15: the raw key of a trace with an unknown declaration before the last event. */
    @Test
    void anUnknownDeclarationGivesNoRawKey() {
        assertEquals(new LocalKey(PrefixKey.START, List.of(0), null),
                PrefixKey.rawKey(graph(Declaration.NONE, Declaration.UNKNOWN), 1));
        assertThrows(PrefixKey.UnknownKeyException.class,
                () -> PrefixKey.rawKey(graph(Declaration.UNKNOWN, Declaration.NONE), 1));
        assertThrows(PrefixKey.UnknownKeyException.class,
                () -> PrefixKey.rawKey(graph(D, Declaration.UNKNOWN, Declaration.NONE), 1));
    }

    /** c8-92: a prefix key whose anchor cannot be known is unknown, in both modes. */
    @Test
    void anUnknownDeclarationGivesNoPrefixKey() {
        for (KeyMode mode : KeyMode.values()) {
            for (Declaration first : List.of(D, Declaration.NONE)) {
                Graph known = graph(first, Declaration.NONE, Declaration.NONE);
                assertFalse(PrefixKey.of(known, known.task(1).get(1), mode).isUnknown(), mode + " " + first);
                Graph g = graph(first, Declaration.UNKNOWN, Declaration.NONE);
                assertTrue(PrefixKey.of(g, g.task(1).get(1), mode).isUnknown(), mode + " " + first);
            }
        }
    }

    // ---------------------------------------------------------------- the child JVM

    private static void both(String name, String expected) throws Exception {
        expect(name, true, expected);
        expect(name, false, expected);
    }

    private static void expect(String name, boolean debug, String expected) throws Exception {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java")
                .toString(), "-ea", "-Xmx1g", "-Djmc.reset.deliveryWaitMillis=300"));
        if (debug) {
            command.addAll(List.of(C5Adapter.DEBUG_CHECKS, "-Djmc.must.checkPrefixes=true"));
        }
        command.addAll(List.of("-cp", System.getProperty("java.class.path"), Child.class.getName(), name));
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            p.getOutputStream().close();
            CompletableFuture<String> text = new CompletableFuture<>();
            Thread reader = new Thread(() -> {
                try {
                    text.complete(new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                } catch (IOException e) {
                    text.completeExceptionally(e);
                }
            }, "child-output");
            reader.setDaemon(true);
            reader.start();
            boolean ended = p.waitFor(DEADLINE, TimeUnit.MILLISECONDS);
            p.destroyForcibly();
            String out = text.get(10, TimeUnit.SECONDS);
            assertTrue(ended, () -> name + ": the JVM did not end\n" + out);
            String found = out.lines().filter(l -> l.startsWith(RESULT)).map(l -> l.substring(RESULT.length()))
                    .reduce((a, b) -> a + " AND " + b).orElse("no result");
            System.out.println("C8S " + name + (debug ? "" : " without debug checks") + ": " + found);
            assertEquals(expected, found, () -> name + ", debug checks " + debug + "\n" + out);
        } finally {
            p.destroyForcibly();
        }
    }

    /** One case; prints its result and halts. */
    public static final class Child {
        private static int iteration;
        private static volatile boolean called;
        private static CutoffEngine engine;
        private static int damage;

        private Child() {}

        /**
         * Runs the case.
         *
         * @param args its name
         */
        public static void main(String[] args) {
            String name = args[0];
            try {
                C8Adapter.Out o = C8Adapter.check(program(name), 2, CutoffRun.Options.defaults()
                        .withLimits(30_000, 10_000, 1_000).withFailures(List.of(C5Program.Declared.class))
                        .withReportPath("build/test-results/c8s/run-" + ProcessHandle.current().pid()), around(name));
                System.out.println(o.text());
                String outcome = o.kind() + (o.reason().isEmpty() ? "" : " " + o.reason());
                if (name.equals("tables-after-a-latch")) {
                    SegmentTable t = (SegmentTable) get(get(engine, MustStrategy.class, "cutoff"), null, "table");
                    System.out.println("\n" + RESULT + outcome + " tables " + t.keys() + "/" + t.declarations()
                            + " called " + called);
                } else {
                    String segments = o.text().lines().map(String::strip).filter(l -> l.startsWith("DECLARATION-CHECK"))
                            .findFirst().orElseThrow().replaceAll(".* segments=(\\d+) .*", "$1");
                    System.out.println("\n" + RESULT + outcome + " truncated " + o.truncated() + " counts "
                            + o.counts() + " keys " + o.keys() + " segments " + segments + " damage " + damage);
                }
            } catch (Throwable t) {
                t.printStackTrace();
                System.out.println("\n" + RESULT + "threw " + t);
            }
            System.out.flush();
            System.err.flush();
            Runtime.getRuntime().halt(0);
        }

        private static Object get(Object of, Class<?> c, String name) throws ReflectiveOperationException {
            Field f = (c == null ? of.getClass() : c).getDeclaredField(name);
            f.setAccessible(true);
            return f.get(of);
        }

        private static C5Program.State state(String name) {
            return C5Program.state(name);
        }

        /** Equal to every other one; says so only after a call of JMC, whose refusal it swallows. */
        private static final class Calling {
            @Override
            public boolean equals(Object o) {
                called = true;
                try {
                    Nondet.chooseIndex(2);
                } catch (Throwable t) {
                    // swallowed by the program
                }
                return o instanceof Calling;
            }

            @Override
            public int hashCode() {
                return 1;
            }
        }

        /** r0 has task 2 and r1 has task 3. */
        private static Runnable program(String name) {
            return switch (name) {
                case "cleanup" -> () -> MpProcess.spawn("r0", () -> {
                    try {
                        MpProcess.checkpoint(state("d"));
                        Channel.recv(M, m -> true);
                    } finally {
                        while (true) {
                            Thread.onSpinWait();
                        }
                    }
                });
                case "send-to-nobody", "send-names-nobody" -> () -> {
                    Tid q = MpProcess.spawn("r0", () -> { }).tid();
                    MpProcess.spawn("r1", () -> {
                        MpProcess.checkpoint(state("d"));
                        Channel.send(M, q, C5Program.msg(1));
                        if (name.equals("send-to-nobody")) {
                            Channel.send(M, Tid.of(99), C5Program.msg(1));
                        } else {
                            Channel.send(M, q, C5Program.msg(1, Tid.of(99), List.of()));
                        }
                    });
                };
                case "equals-calls-jmc", "tables-after-a-latch" -> () -> {
                    Tid q = MpProcess.spawn("r0", () -> { }).tid();
                    MpProcess.spawn("r1", () -> {
                        MpProcess.checkpoint(new Calling());
                        Channel.send(M, q, C5Program.msg(1));
                        MpProcess.checkpoint(new Calling());
                        Channel.send(M, q, C5Program.msg(1));
                    });
                };
                // The choice 0 fails, and 1 waits for ever.
                case "failed-before", "failed-before-intact" -> () -> {
                    MpProcess.spawn("r0", () -> { });
                    MpProcess.spawn("r1", () -> {
                        if (Nondet.chooseIndex(2) == 0) {
                            throw new C5Program.Declared();
                        }
                        Channel.recv(M, m -> true);
                    });
                };
                case "evidence", "evidence-intact" -> () -> {
                    Tid q = MpProcess.spawn("r0", () -> { }).tid();
                    MpProcess.spawn("r1", () -> Channel.send(M, q, C5Program.msg(1)));
                };
                case "open", "open-intact", "late", "late-intact" -> () -> {
                    MpProcess.spawn("r0", () -> { });
                    MpProcess.spawn("r1", () -> { });
                };
                default -> throw new IllegalArgumentException(name);
            };
        }

        private static C8Adapter.Around around(String name) {
            return new C8Adapter.Around() {
                @Override
                public void before(String method, CutoffEngine real, RunControl control) {
                    engine = real;
                    if (method.equals("initIteration")) {
                        iteration++;
                    }
                    if (damage > 0) {
                        return;
                    }
                    if (name.equals("failed-before") && iteration == 2 && method.equals("nextTask")) {
                        // From when r1 is at its receive: before, the declaration after the choice is unknown anyway.
                        Graph.Node choice = C5Adapter.graph(real).node(new EventKey(3, 0));
                        if (choice.after != Declaration.UNKNOWN) {
                            choice.after = Declaration.UNKNOWN;
                            damage++;
                        }
                    }
                    if (name.equals("evidence") && method.equals("nextTask")
                            && C5Adapter.evidence(real).remove(new EventKey(3, 0)) != null) {
                        damage++;
                    }
                    if (name.equals("open") && method.equals("teardown")) {
                        C8Adapter.leaveOpen(control, 3);
                        damage++;
                    }
                }

                @Override
                public void after(String method, CutoffEngine real, RunControl control) {
                    if (name.equals("late") && method.equals("resetIteration")) {
                        try {
                            if (((CallbackGate) get(control, RunControl.class, "gate")).enter()) {
                                damage++;
                            }
                        } catch (ReflectiveOperationException e) {
                            throw new AssertionError("reconcile RunControl.gate", e);
                        }
                    }
                }
            };
        }
    }
}
