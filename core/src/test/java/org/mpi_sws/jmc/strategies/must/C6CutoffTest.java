package org.mpi_sws.jmc.strategies.must;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * Programs without an end get a verdict (T0.md 3.1, DESIGN-A.md 4.1, 4.3, 7.1; T1 to T11, the cases of
 * <em>Projection</em>, items 1, 5, 6 and 8 of <em>Commit 6</em> in 10.3). Expected are exactly the terminal executions
 * of {@link C6Oracle}, each once, and the three counters; {@link C5Recorder} tests at each choice that a cut process is
 * not chosen, that every other one is, and that the graph of a cut iteration has no {@code Block} event.
 *
 * <p>Mutants to be killed here: skip-06, cutoff test skipped on replay ({@code revisit-cuts}: its second graph begins
 * with the cutoff; {@code reply2}); skip-07, test before all are settled ({@code reply2}, {@code two-pairs}, and any
 * case through the unknown segments); skip-08, ended process counted as cut ({@code ended-cutoff*}); skip-09, {@code
 * Block} in a cut iteration ({@code reply-and-waiting}, {@code reply3}); skip-13, {@code blk} added to a cut process
 * ({@code cutoff-then-assume}, {@code mutex2}); cut set kept over iterations ({@code cut-then-complete}, {@code
 * assume}); last event of a guide refused ({@code revisit-*}); initial execution no witness ({@code reply1}, {@code
 * ring3}); only it a witness ({@code lasso}, {@code reply2}); a witness that is not before the event ({@code
 * *equal-value-not-before}), or of another iteration ({@code other-execution}); pending messages left out ({@code
 * repeated}, {@code window2}), or as a multiset under p2p ({@code rotating-queue}); a cutoff send that nobody can read
 * ({@code cutoff-send-is-read}); the iteration ended at the first cut ({@code one-cut-one-goes-on}, {@code two-pairs});
 * only the first source of a non-blocking receive queued, c5-63 ({@code try-with-two-sources}).
 */
class C6CutoffTest {

    private static List<String> safe(String model) {
        return C6Programs.safe().stream().map(p -> "loop/" + p + "/" + model).toList();
    }

    @Test
    void safeAsyn() throws Exception {
        C6Jvm.expect(safe("asyn"));
    }

    @Test
    void safeP2p() throws Exception {
        C6Jvm.expect(safe("p2p"));
    }

    @Test
    void safeAsynOff() throws Exception {
        C6Jvm.expectOff(safe("asyn"));
    }

    @Test
    void safeP2pOff() throws Exception {
        C6Jvm.expectOff(safe("p2p"));
    }

    /** A failure after several rounds, behind a repeated state, or in one process after another one was cut. */
    @Test
    void unsafe() throws Exception {
        C6Jvm.expect(C6Cases.all("loop", C6Programs.unsafe()));
    }

    @Test
    void unsafeOff() throws Exception {
        C6Jvm.expectOff(C6Cases.all("loop", C6Programs.unsafe()));
    }

    /** Programs with a wrong declaration, for which the definition of the cut alone decides, and finite ones. */
    @Test
    void definitionOfTheCut() throws Exception {
        C6Jvm.expect(C6Cases.all("hidden", C6Programs.HIDDEN.keySet()));
    }

    @Test
    void definitionOfTheCutOff() throws Exception {
        C6Jvm.expectOff(C6Cases.all("hidden", C6Programs.HIDDEN.keySet()));
    }

    /** The column of the raw key in 10.3, for comparison only. */
    @Test
    void rawKey() throws Exception {
        C6Jvm.expectBoth(raw());
    }

    private static List<String> raw() {
        List<String> names = new ArrayList<>();
        C6Programs.HAND.keySet().stream().filter(n -> n.startsWith("raw/"))
                .forEach(n -> C5Cases.MODELS.forEach(m -> names.add(n + "/" + m)));
        C5Cases.MODELS.forEach(m -> names.add("raw/bad-tick/" + m));
        C5Cases.MODELS.forEach(m -> names.add("raw/bad-collector/" + m));
        C5Cases.MODELS.forEach(m -> names.add("raw/senders3/" + m));
        return names;
    }

    /** 4.2, 4.3: a process is unwound only after its iteration was counted, so its cleanup changes nothing (N1, N4). */
    @Test
    void cleanupOfTheProgram() throws Exception {
        C6Jvm.expectBoth(C6Cases.single("cleanup/").stream().filter(n -> !n.contains("loops")).toList());
    }

    /** N3: a cleanup without an end is inconclusive, within the bound of 4.2. */
    @Test
    void cleanupWithoutAnEnd() throws Exception {
        C6Jvm.expectBoth(C6Cases.single("cleanup/").stream().filter(n -> n.contains("loops")).toList());
    }

    /** 4.8 (12): a set with a process that is not held is a defect of the engine. */
    @Test
    void namedProcessesAreHeld() throws Exception {
        C6Jvm.expectBoth(C6Cases.single("accounting/"));
    }

    /** 4.3: no end graph is kept unless it is asked for; the counts and the verdict are the same. */
    @Test
    void endGraphsAreNotKept() throws Exception {
        C6Jvm.expectBoth(C6Cases.single("keep/"));
    }
}
