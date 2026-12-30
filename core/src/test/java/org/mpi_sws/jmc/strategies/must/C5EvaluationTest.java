package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

/**
 * Program code that the tool runs (DESIGN-A.md 4.8 (9)). One run lists all places from which guards, {@code equals} and
 * {@code hashCode} are called; then for each place its first and its last call misbehaves. Expected: the verdict of the
 * first latch, no more program code, graph, worklist and declarations as at that call, the item still in progress and
 * the worklist not exhausted.
 *
 * <p>Mutants killed: {@code latched()} not tested after an evaluation; {@code itemDropped} for an evaluation that
 * failed; prefix key, message key or declaration stored before the test of the latch; a send or a declaration consumed
 * before its evaluation; an evaluation without a scope.
 */
class C5EvaluationTest {

    /** The numbers of the first and the last call of each place, without repetition. */
    private static List<Integer> calls(String model, String config) throws Exception {
        String sites = C5Jvm.expect("eval/THROW/0/" + model + config);
        System.out.println("C5 places of program code, " + model + config + ": " + sites.replace(";", "\n  "));
        for (String kind : List.of("guard@", "equals@")) {
            assertTrue(sites.contains(kind), "the program does not exercise " + kind);
        }
        for (String phase : List.of("init/", "next/", "event:MP_SEND_EVENT/")) {
            assertTrue(sites.contains(phase), "the program does not exercise " + phase);
        }
        return numbers(sites);
    }

    private static List<Integer> numbers(String sites) {
        TreeSet<Integer> numbers = new TreeSet<>();
        for (String s : sites.split(";")) {
            for (String n : s.substring(s.lastIndexOf('=') + 1).split(",")) {
                numbers.add(Integer.parseInt(n));
            }
        }
        return new ArrayList<>(numbers);
    }

    private static void misbehave(C5Probe.Mode mode, String model, String config) throws Exception {
        List<Integer> calls = calls(model, config);
        List<String> names = new ArrayList<>();
        for (int call : calls) {
            names.add("eval/" + mode + "/" + call + "/" + model + config);
        }
        C5Jvm.expect(names);
    }

    @Test
    void throwsAsyn() throws Exception {
        misbehave(C5Probe.Mode.THROW, "asyn", "");
    }

    @Test
    void throwsP2p() throws Exception {
        misbehave(C5Probe.Mode.THROW, "p2p", "");
    }

    /** The program swallows the refusal of its call, so the evaluation returns a value, which must not be used. */
    @Test
    void callsJmcAndSwallows() throws Exception {
        misbehave(C5Probe.Mode.CALL, "asyn", "");
    }

    /** As the caller of the run latches a limit: the value is right, but comes with a latch. */
    @Test
    void verdictDuringAnEvaluation() throws Exception {
        misbehave(C5Probe.Mode.LATCH, "asyn", "");
    }

    @Test
    void throwsAsynOff() throws Exception {
        misbehave(C5Probe.Mode.THROW, "asyn", C5Cases.OFF);
    }

    @Test
    void throwsP2pOff() throws Exception {
        misbehave(C5Probe.Mode.THROW, "p2p", C5Cases.OFF);
    }

    @Test
    void callsJmcAndSwallowsOff() throws Exception {
        misbehave(C5Probe.Mode.CALL, "asyn", C5Cases.OFF);
    }

    @Test
    void verdictDuringAnEvaluationOff() throws Exception {
        misbehave(C5Probe.Mode.LATCH, "asyn", C5Cases.OFF);
    }

    /**
     * 4.8 (9), helpers 2 and 3: compute or compare, test the latch, then consume. The key of a free send's message is
     * computed while the send is not in the graph and its request is held; a declaration is compared while it is still
     * the current one. {@link C5Recorder#atEvaluation} tests this in every case against the state at the entry of the
     * callback. Here these evaluations are made to succeed, to throw, to call JMC, and to end with a latch; in the last
     * three nothing may be consumed afterwards either.
     *
     * <p>Mutants killed: request removed, or send appended, before the key; declaration removed before its comparison.
     */
    @Test
    void consumesOnlyAfterTheEvaluation() throws Exception {
        order("");
    }

    @Test
    void consumesOnlyAfterTheEvaluationOff() throws Exception {
        order(C5Cases.OFF);
    }

    private static void order(String config) throws Exception {
        List<String> names = new ArrayList<>();
        for (String model : List.of("asyn", "p2p")) {
            String[] sites = C5Jvm.expect("eval/THROW/0/" + model + config).split(";");
            for (String what : List.of("send-key", "declaration-key", "declaration-comparison")) {
                List<String> found = Arrays.stream(sites).filter(s -> s.startsWith("order/" + what + "=")).toList();
                assertEquals(1, found.size(), "the program does not exercise " + what);
                for (int call : numbers(found.get(0))) {
                    for (C5Probe.Mode mode : List.of(C5Probe.Mode.THROW, C5Probe.Mode.CALL, C5Probe.Mode.LATCH)) {
                        names.add("eval/" + mode + "/" + call + "/" + model + config);
                    }
                }
            }
        }
        C5Jvm.expect(names);
    }

    /**
     * Two events with equal states and answers but different actions. The run ends as inconclusive; a verdict latched in
     * any computation before stays.
     */
    @Test
    void inconsistentDeclaration() throws Exception {
        List<String> names = numbers(C5Jvm.expect("inconsistent/0")).stream().map(i -> "inconsistent/" + i).toList();
        C5Jvm.expect(names);
    }

    /** Revised at commit 6: the cutoff test of every run finds it (4.8 (9)); in commit 5 only the debug checks did. */
    @Test
    void inconsistentDeclarationIsDetectedWithoutDebugChecks() throws Exception {
        C5Jvm.expectOff(List.of("declaration/detected"));
        List<String> names = numbers(C5Jvm.expect("inconsistent/0" + C5Cases.OFF)).stream()
                .map(i -> "inconsistent/" + i).toList();
        C5Jvm.expectOff(names);
    }

    /** A latch between the engine's last test and the commit: the first verdict stays. */
    @Test
    void verdictBeforeTheCommit() throws Exception {
        C5Jvm.expect(C5Cases.single("window/"));
        C5Jvm.expectOff(C5Cases.single("window/"));
    }

    /** The time limit ends the run (4.2). */
    @Test
    void loopsForEver() throws Exception {
        loops("");
    }

    @Test
    void loopsForEverOff() throws Exception {
        loops(C5Cases.OFF);
    }

    private static void loops(String config) throws Exception {
        List<Integer> calls = calls("asyn", config);
        TreeSet<Integer> some = new TreeSet<>(List.of(calls.get(0), calls.get(calls.size() / 3),
                calls.get(2 * calls.size() / 3), calls.get(calls.size() - 1)));
        C5Jvm.expect(some.stream().map(i -> "eval/LOOP/" + i + "/asyn" + config).toList());
    }

    @Test
    void messageNeverEqualToItself() throws Exception {
        C5Jvm.expect("evaluation/never-equal");
    }

    // ---------------------------------------------------------------- RunControl.evaluate alone

    private static RunControl control() {
        return new RunControl(CutoffRun.Options.defaults(), false);
    }

    private static void assertUnknown(RunControl c, String reason, String failureClass) {
        assertEquals(Verdict.Kind.UNKNOWN, c.verdict().kind());
        assertEquals(reason, c.verdict().reason().name());
        assertEquals(failureClass, c.verdict().failureClass());
    }

    @Test
    void evaluateReturnsTheValueAndLatchesNothing() {
        RunControl c = control();
        assertEquals("1 2 1", C5Adapter.evaluate(c, () -> C5Adapter.depth(c) + " "
                + C5Adapter.evaluate(c, () -> C5Adapter.depth(c), -1) + " " + C5Adapter.depth(c), "failed"));
        assertNull(C5Adapter.<String>evaluate(c, () -> null, "failed"));
        assertEquals(0, C5Adapter.depth(c));
        assertFalse(c.latched());
    }

    @Test
    void evaluateLatchesAnyThrowable() {
        for (Throwable t : List.of(new IllegalStateException(), new AssertionError(), new StackOverflowError(),
                org.mpi_sws.jmc.runtime.HaltCheckerException.ok(), new NoClassDefFoundError())) {
            RunControl c = control();
            assertEquals("failed", C5Adapter.evaluate(c, () -> C5EvaluationTest.<RuntimeException>sneak(t), "failed"));
            assertUnknown(c, "EVALUATION", t.getClass().getName());
            assertEquals(0, C5Adapter.depth(c));
        }
    }

    @SuppressWarnings("unchecked")
    private static <T extends Throwable> String sneak(Throwable t) throws T {
        throw (T) t;
    }

    @Test
    void evaluateRefusesACallOfJmc() {
        RunControl c = control();
        assertTrue(C5Adapter.evaluate(c, c::refuseCallInEvaluation, false));
        assertUnknown(c, "EVALUATION", null);
        assertFalse(control().refuseCallInEvaluation());
    }

    @Test
    void firstLatchWins() {
        RunControl c = control();
        c.refuse("first");
        C5Adapter.evaluate(c, () -> {
            throw new IllegalStateException();
        }, null);
        C5Adapter.drift(c);
        assertUnknown(c, "REFUSED", null);
    }

    /** 4.8 (1): {@code drift} gives UNKNOWN(DRIFT), and a later refusal does not replace it. */
    @Test
    void driftIsUnknown() {
        RunControl c = control();
        C5Adapter.drift(c);
        c.refuse("later");
        assertUnknown(c, "DRIFT", null);
    }
}
