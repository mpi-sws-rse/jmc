package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

import java.util.List;

/**
 * A counting {@code --split} run that reaches its timeout prints what is known: the committed items' totals and the
 * items not committed ({@code partial:}), and the iterations the workers counted in unfinished items
 * ({@code in flight:}).
 *
 * <p>Set-up as {@link SplitPartialExportTest}, counting instead of exporting: {@code A3Lock:fifo,3,1} at
 * {@code --split 2 --k 1}, five items of 10, 10, 3, 4 and 2 iterations after a root of 1; every one of its 30
 * iterations is a distinct complete graph. The fault {@code hang:0:0} keeps item 0 from starting, so the run commits
 * items 1 to 4 and times out. Derived: 4 of 5 items committed, 1 + 10 + 3 + 4 + 2 = 20 iterations, none blocked, 20
 * distinct complete and 0 distinct blocked; item 0 not committed; nothing in flight (the hung item never started).
 * A run that completes prints neither line.
 */
class SplitPartialCountTest {

    @Test
    void timedOutCount_printsCommittedTotalsAndInFlight() throws Exception {
        J8Launch.Out part = J8Launch.launch(List.of("-Djmc.split.fault=hang:0:0"), J8Step1Test.A3FIFO, false, 40,
                "--split", "2", "--k", "1");
        String t = part.text();
        assertEquals(1, part.exit(), t);
        assertEquals("4 of 5 items committed: 20 iterations (0 blocked), 20 distinct complete and 0 distinct blocked"
                + " over the root and the committed items; items not committed: [0]", part.field("partial"), t);
        assertEquals("0 iterations in 0 unfinished item(s), counted by the workers so far; not committed, not"
                + " deduplicated", part.field("in flight"), t);
        J8Launch.Out full = J8Launch.launch(J8Step1Test.A3FIFO, false, "--split", "2", "--k", "1");
        assertEquals(0, full.exit(), full.text());
        assertNull(full.field("partial"), full.text());
        assertNull(full.field("in flight"), full.text());
    }
}
