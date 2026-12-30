package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Cutoff runs against two tables. {@link C8Recorded} has the values of the oracle: agreement shows that the results are
 * those of the specification. {@link C8Commit6} has values recorded from runs of commit 7ab24645, for the same cases
 * and some more with a failure. Agreement shows, for these cases, that the verdict, the counts, the executions and their
 * order, which prefix keys are equal, which events are cutoffs, and the text of the failure record are those of that
 * commit. Neither says anything about other programs.
 */
@Timeout(value = 900, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class C8RecordedTest {

    /** The first table has the values of the oracle, for exactly the cases listed; no run of the tool. */
    @Test
    void valuesAreThoseOfTheOracle() {
        Map<String, String> all = new TreeMap<>();
        C8Recorded.names().forEach(n -> all.put(n, C8Recorded.byOracle(n)));
        all.forEach((n, v) -> System.out.println("RECORD " + n + " = " + v));
        assertEquals(all, new TreeMap<>(C8Recorded.VALUES));
    }

    private static List<String> names(String table) {
        return (table.equals("commit6") ? C8Commit6.names() : C8Recorded.names()).stream().map(n -> table + "/" + n)
                .toList();
    }

    /** With debug checks, the values of the oracle. */
    @Test
    void cutoffRunsGiveTheRecordedValues() throws Exception {
        C6Jvm.expect(names("recorded"));
    }

    /** Without debug checks, the values of the oracle. */
    @Test
    void cutoffRunsWithoutDebugChecksGiveTheRecordedValues() throws Exception {
        C6Jvm.expectOff(names("recorded"));
    }

    /** With debug checks, the values recorded from commit 7ab24645, for exactly the cases listed. */
    @Test
    void cutoffRunsGiveTheValuesOfCommit6() throws Exception {
        assertEquals(Set.copyOf(C8Commit6.names()), C8Commit6.VALUES.keySet());
        C6Jvm.expect(names("commit6"));
    }

    /** Without debug checks, the values recorded from commit 7ab24645, there with debug checks. */
    @Test
    void cutoffRunsWithoutDebugChecksGiveTheValuesOfCommit6() throws Exception {
        C6Jvm.expectOff(names("commit6"));
    }
}
