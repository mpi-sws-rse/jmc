package org.mpi_sws.jmc.strategies.must;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.CommunicationModel;

import java.util.ArrayList;
import java.util.List;

/**
 * Ordinary {@code must} cuts nothing: finite programs whose declared states repeat, and which a cutoff run cuts, have
 * all executions of {@link C5Oracle}.
 */
@Timeout(value = 600, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C6ModeOffTest {

    @Test
    void repeatedStatesCutNothing() throws Exception {
        List<C5Program> programs = new ArrayList<>();
        for (CommunicationModel m : List.of(CommunicationModel.ASYN, CommunicationModel.P2P)) {
            for (String name : List.of("repeated", "ended-cutoff", "ended-cutoff-and-stuck",
                    "another-choice-behind-a-wrong-state", "equal-value-not-before", "try-with-two-sources")) {
                programs.add(C6Programs.HIDDEN.get(name).apply(m));
            }
            for (String name : List.of("senders3", "no-receiver", "senders2", "silent", "both-wait",
                    "other-execution")) {
                programs.add(C6Programs.MACHINES.get(name).program(m));
            }
        }
        C5ModeOffTest.compare(programs);
    }
}
