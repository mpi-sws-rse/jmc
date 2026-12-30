package org.mpi_sws.jmc.strategies.must;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The failure record (DESIGN-A.md 4.5, 4.8 (8) (e)). {@link C6Child} compares it in every run that ends UNSAFE with what
 * {@link C5Recorder} saw outside the engine, and demands in every other run that there is none.
 *
 * <p>Mutants to be killed here: record made from the popped or the whole graph ({@code nothing-of-the-popped-graph},
 * {@code left-out-events}); unknown written as none (the segment that failed, in every case); a process called ended
 * although events are left out ({@code left-out-events}); a record without UNSAFE.
 */
class C6RecordTest {

    @Test
    void contents() throws Exception {
        C6Jvm.expectBoth(C6Cases.single("record/"));
    }

    /** Before the first event, after a receive, after a replayed choice, after a revisit with a paused sender. */
    @Test
    void placesOfTheFailure() throws Exception {
        List<String> names = new ArrayList<>();
        for (C5Programs.Where w : C5Programs.Where.values()) {
            C5Cases.MODELS.forEach(m -> names.add("fail/ASSERT/" + w + "/" + m));
            names.add("fail/DECLARED/" + w + "/asyn");
            names.add("fail/UNDECLARED/" + w + "/p2p");
        }
        C6Jvm.expectBoth(names);
    }
}
