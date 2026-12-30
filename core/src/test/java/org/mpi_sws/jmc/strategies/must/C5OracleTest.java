package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.List;
import java.util.Map;

/**
 * The engine under {@code CutoffRun.run} explores exactly the executions of small programs, each once, and concludes
 * SAFE with an exhausted worklist (DESIGN-A.md 4.1, 4.4, 4.8 (2), (3), (5), (6); O1, O4, O6; T3 without cutoffs). The
 * expected executions are those of {@link C5Oracle}, their numbers also derived by hand in {@link C5Programs}.
 *
 * <p>Mutants killed: skip-11 ({@code blk} selected before a send: the {@code assume*} programs and the check of the
 * least enabled process); the settling part of skip-07; a disabled receive never tried again ({@code lateEnable},
 * {@code lateGuard}); a source, choice or ⊥ left out; an execution twice; a revisit that deletes a choice made for every
 * choice but the first ({@code *hoose*3}); epoch advanced twice.
 */
class C5OracleTest {

    private static void byHand(Map<String, C5Programs.Counted> programs) {
        programs.forEach((name, c) -> {
            for (CommunicationModel m : List.of(CommunicationModel.ASYN, CommunicationModel.P2P)) {
                C5Oracle.Result o = C5Oracle.explore(c.make().apply(m), 100_000);
                assertFalse(o.overflow(), name);
                assertEquals(c.complete(m) < 0, !o.kinds().isEmpty(), name + " " + m + " fails");
                if (c.complete(m) >= 0) {
                    assertEquals(c.complete(m) + " " + c.blocked(m), o.complete() + " " + o.blocked(), name + " " + m);
                }
            }
        });
    }

    /** The oracle itself against the numbers derived by hand; no code of {@code must} runs. */
    @Test
    void oracleAgainstNumbersByHand() {
        byHand(C5Programs.COUNTED);
        byHand(C5Programs.PAYLOAD);
    }

    @Test
    void enumerationAsyn() throws Exception {
        C5Jvm.expect(C5Cases.all("counted", C5Programs.COUNTED, "asyn"));
    }

    @Test
    void enumerationP2p() throws Exception {
        C5Jvm.expect(C5Cases.all("counted", C5Programs.COUNTED, "p2p"));
    }

    /** The configuration that is measured: without the debug checks. */
    @Test
    void enumerationAsynOff() throws Exception {
        C5Jvm.expectOff(C5Cases.all("counted", C5Programs.COUNTED, "asyn"));
    }

    @Test
    void enumerationP2pOff() throws Exception {
        C5Jvm.expectOff(C5Cases.all("counted", C5Programs.COUNTED, "p2p"));
    }

    /**
     * O6.3, O6.4: the items pushed and dropped, as graphs, against lists by hand. In every oracle case the recorder also
     * tests that an item is unchanged until its pop, that the live graph is the one the item stands for, and that no
     * execution is dropped.
     */
    @Test
    void itemsPushedAndDropped() throws Exception {
        C5Jvm.expect(items());
    }

    @Test
    void itemsPushedAndDroppedOff() throws Exception {
        C5Jvm.expectOff(items());
    }

    private static List<String> items() {
        return C5Programs.ITEMS.keySet().stream().map(i -> "items/" + i).toList();
    }

    /** The end of 4.3 without any process: section 6, last row of the table. */
    @Test
    void noProcess() throws Exception {
        C5Jvm.expect("empty/no-process", "empty/no-process" + C5Cases.OFF);
    }

    /**
     * Revised at commit 6: the programs of commit 5 whose keys repeat are cut now, as {@link C6Oracle} says. The states
     * declared in the second one are wrong (O-D), so its failure may be missed.
     */
    @Test
    void repeatedKeysCut() throws Exception {
        List<String> names = List.of("hidden/repeated/asyn", "hidden/repeated/p2p",
                "hidden/failure-after-repetition/asyn", "hidden/failure-after-repetition/p2p");
        C6Jvm.expect(names);
        C6Jvm.expectOff(names);
    }
}
