package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Pseudo-random programs with fixed seeds against {@link C6Oracle}. {@code random}: small automata that need not end;
 * O-D holds, and each program picked has a cut or needs too many events. {@code wild}: finite programs that declare one
 * of two states without a reason. The environment variable {@code C6_FUZZ_COUNT} gives another number per test.
 */
class C6FuzzTest {

    private static List<String> names(String group, String kind) {
        String count = System.getenv("C6_FUZZ_COUNT");
        List<String> names = new ArrayList<>();
        IntStream.range(0, count == null ? 25 : Integer.parseInt(count)).forEach(i -> C5Cases.MODELS
                .forEach(m -> names.add(group + "/" + i + "/" + m + "/" + kind)));
        return names;
    }

    @Test
    void safe() throws Exception {
        C6Jvm.expect(names("random", "OK"));
    }

    @Test
    void safeOff() throws Exception {
        C6Jvm.expectOff(names("random", "OK"));
    }

    @Test
    void failing() throws Exception {
        C6Jvm.expect(names("random", "FAIL"));
    }

    @Test
    void failingOff() throws Exception {
        C6Jvm.expectOff(names("random", "FAIL"));
    }

    @Test
    void tooManyEvents() throws Exception {
        C6Jvm.expect(names("random", "BUDGET"));
    }

    @Test
    void tooManyEventsOff() throws Exception {
        C6Jvm.expectOff(names("random", "BUDGET"));
    }

    @Test
    void wrongDeclarations() throws Exception {
        C6Jvm.expect(names("wild", "ok"));
    }

    @Test
    void wrongDeclarationsOff() throws Exception {
        C6Jvm.expectOff(names("wild", "ok"));
    }

    @Test
    void wrongDeclarationsWithFailures() throws Exception {
        C6Jvm.expect(names("wild", "fail"));
    }

    @Test
    void wrongDeclarationsWithFailuresOff() throws Exception {
        C6Jvm.expectOff(names("wild", "fail"));
    }

    /** That the programs are worth it: cuts beside complete or blocked iterations, and iterations with several cuts. */
    @Test
    @Timeout(value = 600, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void theProgramsAreMixed() {
        int mixed = 0;
        int several = 0;
        for (int i = 0; i < 25; i++) {
            for (CommunicationModel m : List.of(CommunicationModel.ASYN, CommunicationModel.P2P)) {
                C6Oracle.Result o = C6Oracle.explore(C6Programs.pick(i, m, C6Programs.Pick.OK).program(m),
                        C6Oracle.Mode.DECLARED, C6Programs.RANDOM_EVENTS, 100_000);
                mixed += o.cut() > 0 && o.cut() < o.terminals().size() ? 1 : 0;
                several += o.terminals().stream().anyMatch(t -> t.matches(".*#.*#[^ ]*")) ? 1 : 0;
            }
        }
        System.out.println("C6 random programs: " + mixed + " with other ends, " + several + " with several cuts");
        assertTrue(mixed > 0 && several > 0, mixed + " " + several);
    }
}
