package org.mpi_sws.jmc.strategies.must;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

/**
 * Ends of processes, {@code confirmFailure} and drift (DESIGN-A.md 4.5, 4.8 (8); O7.2). UNSAFE only for a declared
 * failure of a process that has used up its own guide and whose causal prefix was executed.
 *
 * <p>Mutants killed: hook not called, or called after the latch ({@code confirm/*}); (b) left out, evidence not bound to
 * the source ({@code tamper/source-*}); (b) asks for returned calls ({@code confirm/paused-sender}); (a) tests {@code
 * guideLen} only ({@code tamper/event-not-raised}); (a) left out ({@code drift/*fails-inside*}); a guard in the hook
 * ({@link C5Probe} in every case).
 */
class C5FailureTest {

    private static void kinds(C5Programs.Where where, String model) throws Exception {
        C5Jvm.expect(Arrays.stream(C5Program.Kind.values()).map(k -> "fail/" + k + "/" + where + "/" + model).toList());
    }

    private static void kindsOff(C5Programs.Where where, String model) throws Exception {
        C5Jvm.expectOff(Arrays.stream(C5Program.Kind.values()).map(k -> "fail/" + k + "/" + where + "/" + model)
                .toList());
    }

    @Test
    void everyKindBeforeTheFirstEventOff() throws Exception {
        kindsOff(C5Programs.Where.INITIAL, "p2p");
    }

    @Test
    void everyKindAfterAReceiveOff() throws Exception {
        kindsOff(C5Programs.Where.AFTER, "asyn");
    }

    @Test
    void everyKindAfterAReplayedChoiceOff() throws Exception {
        kindsOff(C5Programs.Where.REPLAY, "p2p");
    }

    @Test
    void everyKindAfterARevisitOff() throws Exception {
        kindsOff(C5Programs.Where.REVISIT, "asyn");
    }

    @Test
    void confirmationOff() throws Exception {
        C5Jvm.expectOff(C5Cases.single("confirm/"));
    }

    @Test
    void driftOff() throws Exception {
        C5Jvm.expectOff(C5Cases.single("drift/"));
    }

    @Test
    void damagedDataOff() throws Exception {
        C5Jvm.expectOff(C5Cases.single("tamper/"));
    }

    /** What the hook relies on is of this iteration, this event, its source: 4.8 (8). */
    @Test
    void evidence() throws Exception {
        C5Jvm.expect(C5Cases.single("evidence/"));
        C5Jvm.expectOff(C5Cases.single("evidence/"));
    }

    /** Data that no key can have are a defect of the engine, found outside an evaluation: 4.8 (9). */
    @Test
    void dataWithoutAKey() throws Exception {
        C5Jvm.expect(C5Cases.single("defect/"));
    }

    /**
     * Tear-down in the states of O6.5; an item that was not reported; and a wrong engine that loses its items and then
     * declares exhaustion, which only the recorder and the oracle can notice.
     */
    @Test
    void workItems() throws Exception {
        C5Jvm.expect(C5Cases.single("teardown/"));
        C5Jvm.expectOff(C5Cases.single("teardown/"));
        C5Jvm.expect(C5Cases.single("work/"));
        C5Jvm.expectOff(C5Cases.single("work/"));
    }

    @Test
    void everyKindBeforeTheFirstEvent() throws Exception {
        kinds(C5Programs.Where.INITIAL, "asyn");
    }

    @Test
    void everyKindAfterAReceive() throws Exception {
        kinds(C5Programs.Where.AFTER, "p2p");
    }

    @Test
    void everyKindAfterAReplayedChoice() throws Exception {
        kinds(C5Programs.Where.REPLAY, "asyn");
    }

    @Test
    void everyKindAfterARevisit() throws Exception {
        kinds(C5Programs.Where.REVISIT, "p2p");
    }

    @Test
    void confirmation() throws Exception {
        List<String> names = C5Cases.single("confirm/");
        C5Jvm.expect(names.stream().filter(n -> !n.contains("time-")).toList());
    }

    @Test
    void timeLimitDuringTheConfirmation() throws Exception {
        C5Jvm.expect(C5Cases.single("confirm/time-"));
    }

    /** A program that breaks A-det: something else is raised where an earlier run had an event. */
    @Test
    void drift() throws Exception {
        C5Jvm.expect(C5Cases.single("drift/"));
    }

    /** Damaged data of the engine are noticed: 4.8 (8) (a), (b), the evidence; (9), (10) for a guided bottom. */
    @Test
    void damagedData() throws Exception {
        C5Jvm.expect(C5Cases.single("tamper/"));
    }
}
