package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The end of an iteration (DESIGN-A.md 4.3, 4.8 (12)), O6.6, and the printed premises.
 *
 * <p>The kinds of ends are compared in every case that has an oracle, in {@link C6Child} and {@link C5Child}; here are
 * the programs made for them. Mutants to be killed: a blocked iteration classified by its first, or by its last, stuck
 * process ({@code assume-and-wait}, {@code wait-and-assume}); one with a failed assume always called {@code assumeOnly}
 * ({@code assume}); a cut one counted in a part ({@code cut-and-assume*}, {@code assume-and-cut}); the kind kept from
 * the iteration before ({@code assume-or-wait*}, {@code every-end}).
 */
class C6EndTest {

    @Test
    void kindsOfEnds() throws Exception {
        C6Jvm.expect(C6Cases.all("loop", C6Programs.ENDS));
    }

    @Test
    void kindsOfEndsOff() throws Exception {
        C6Jvm.expectOff(C6Cases.all("loop", C6Programs.ENDS));
    }

    private static List<String> twice() {
        // Both kinds of items that copy their graph; the repeated graph is cut, complete, blocked.
        List<String> names = new ArrayList<>();
        for (String program : List.of("Nondet/lasso", "Nondet/other-execution", "Nondet/assume-or-wait",
                "Forward/reply2", "Forward/senders3")) {
            C5Cases.MODELS.forEach(m -> names.add("twice/" + program + "/" + m));
        }
        return names;
    }

    /** O6.6: an item that is queued twice is found by the debug check. */
    @Test
    void itemQueuedTwice() throws Exception {
        C6Jvm.expect(twice());
    }

    /** The control: nothing else finds it, so the case before tests that check. */
    @Test
    void itemQueuedTwiceIsNotSeenWithoutDebugChecks() throws Exception {
        C6Jvm.expectOff(twice());
    }

    /**
     * The debug check refuses no right program: those of commit 5, among them receives that are read again after a
     * choice of 3, for which a search that revisits in the wrong branches has 9 iterations instead of 6; and two
     * with such choices and cuts. {@link C6CutoffTest} and {@link C6FuzzTest} have the others.
     */
    @Test
    void noRightProgramRepeatsAnEnd() throws Exception {
        List<String> programs = new ArrayList<>(C5Programs.COUNTED.keySet());
        programs.addAll(C5Programs.PAYLOAD.keySet());
        List<String> names = new ArrayList<>(C6Cases.all("loop", List.of("reply2-choose3", "choose3-reply2")));
        names.addAll(C6Cases.all("corpus", programs));
        C6Jvm.expect(names);
    }

    /** 4.5, 7.1: each premise has one line that begins with its label. The wording is not tested. */
    @Test
    void eachPremiseIsNamedOnce() {
        List<String> labels = new ArrayList<>();
        Matcher m = Pattern.compile("^\\(([^)]*)\\)", Pattern.MULTILINE).matcher(CutoffRun.ASSUMPTIONS);
        while (m.find()) {
            labels.add(m.group(1).replace(",", ""));
        }
        assertEquals(List.of("A-det", "A-enum part C", "B", "Clean-up", "E", "Effectiveness", "Engine", "O-D", "O-iso",
                "O-val", "P", "R", "S"), labels.stream().sorted().toList());
    }
}
