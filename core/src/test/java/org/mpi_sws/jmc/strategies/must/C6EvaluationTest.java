package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;

/**
 * Program code that the cutoff test runs, and engine data that it needs (DESIGN-A.md 4.8 (9); N11 at the cutoff test;
 * items 3 and 4 of <em>Commit 6</em> in 10.3). One run of two clients lists the places at which {@code equals}, {@code
 * hashCode} and guards are called; then the first and the last call of each place throws, calls JMC, ends with a latch,
 * or never returns. {@link C5Probe} and {@link C5Recorder} demand: always inside an evaluation, the first latch stays,
 * no more evaluations, graph, stored keys, worklist and declarations as at that call.
 *
 * <p>Mutants to be killed here: c5-17, keys stored before the test of the latch; c5-20, validation inside an evaluation;
 * c5-21, a wrong declaration ignored; all without the debug checks.
 */
class C6EvaluationTest {

    private static List<Integer> calls(String model, String config) throws Exception {
        String sites = C6Jvm.expect("eval/THROW/0/" + model + config);
        System.out.println("C6 places of program code, " + model + config + ": " + sites.replace(";", "\n  "));
        // Before the next event is chosen, states and messages are compared by the cutoff test only.
        assertTrue(Arrays.stream(sites.split(";")).anyMatch(s -> s.startsWith("next/equals@")),
                "the cutoff test does not call equals");
        TreeSet<Integer> numbers = new TreeSet<>();
        for (String s : sites.split(";")) {
            for (String n : s.substring(s.lastIndexOf('=') + 1).split(",")) {
                numbers.add(Integer.parseInt(n));
            }
        }
        return new ArrayList<>(numbers);
    }

    private static void misbehave(C5Probe.Mode mode, String model, String config) throws Exception {
        C6Jvm.expect(calls(model, config).stream().map(i -> "eval/" + mode + "/" + i + "/" + model + config).toList());
    }

    @Test
    void throwsAsyn() throws Exception {
        misbehave(C5Probe.Mode.THROW, "asyn", "");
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
    void callsJmc() throws Exception {
        misbehave(C5Probe.Mode.CALL, "asyn", "");
    }

    @Test
    void callsJmcOff() throws Exception {
        misbehave(C5Probe.Mode.CALL, "asyn", C5Cases.OFF);
    }

    @Test
    void latchDuringTheTest() throws Exception {
        misbehave(C5Probe.Mode.LATCH, "asyn", "");
    }

    @Test
    void latchDuringTheTestOff() throws Exception {
        misbehave(C5Probe.Mode.LATCH, "asyn", C5Cases.OFF);
    }

    /** Within the bound of 4.2: some of the calls, from the first to the last. */
    @Test
    void loopsForEver() throws Exception {
        List<String> names = new ArrayList<>();
        for (String config : List.of("", C5Cases.OFF)) {
            List<Integer> calls = calls("asyn", config);
            for (int i = 0; i < 5; i++) {
                names.add("eval/LOOP/" + calls.get(i * (calls.size() - 1) / 4) + "/asyn" + config);
            }
        }
        C6Jvm.expect(names.stream().distinct().toList());
    }

    /** Each kind of {@code Graph.defect} is met by the cutoff test of a run: ENGINE, not from inside an evaluation. */
    @Test
    void damagedData() throws Exception {
        C6Jvm.expect(C6Cases.single("defect/"));
    }

    @Test
    void damagedDataOff() throws Exception {
        C6Jvm.expectOff(C6Cases.single("defect/"));
    }

    /** Equal keys with different actions: inconclusive in every run. States that are never equal cut nothing. */
    @Test
    void declarations() throws Exception {
        C6Jvm.expectBoth(C6Cases.single("declaration/"));
    }
}
