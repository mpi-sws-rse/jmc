package org.mpi_sws.jmc.strategies.must.split;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/**
 * {@link SummaryMerge}: merging results in any commit order gives the lines of a merge in the sequential pre-order
 * (root; items N − 1 … 0; each followed by its children, highest index first), the multiplicities summed.
 */
class SummaryMergeTest {

    private static String line(String id, int n) {
        return "{\"s\":\"" + id + "\",\"n\":" + n + "}";
    }

    /** The reference: a LinkedHashMap merge over the results listed in the pre-order. */
    private static List<String> reference(List<List<String>> inPreOrder) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (List<String> lines : inPreOrder) {
            for (String l : lines) {
                int at = l.lastIndexOf(",\"n\":");
                m.merge(l.substring(0, at), Integer.parseInt(l.substring(at + 5, l.length() - 1)), Integer::sum);
            }
        }
        List<String> out = new ArrayList<>();
        m.forEach((k, v) -> out.add(k + ",\"n\":" + v + "}"));
        return out;
    }

    @Test
    void anyCommitOrder_givesThePreOrderMerge() {
        // Root, then items 2, 1, 0 in pre-order; item 1 split into 1.1, 1.0, and 1.1 into 1.1.0.
        List<List<Integer>> preOrder = List.of(List.of(2), List.of(1), List.of(1, 1), List.of(1, 1, 0),
                List.of(1, 0), List.of(0));
        Random rnd = new Random(7);
        for (int round = 0; round < 200; round++) {
            List<String> root = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                root.add(line("x" + rnd.nextInt(6), 1 + rnd.nextInt(3)));
            }
            Map<List<Integer>, List<String>> items = new LinkedHashMap<>();
            List<List<String>> ordered = new ArrayList<>();
            ordered.add(root);
            for (List<Integer> a : preOrder) {
                List<String> lines = new ArrayList<>();
                int k = rnd.nextInt(5);
                for (int i = 0; i < k; i++) {
                    lines.add(line("x" + rnd.nextInt(10), 1 + rnd.nextInt(4)));
                }
                items.put(a, lines);
                ordered.add(lines);
            }
            List<List<Integer>> commit = new ArrayList<>(preOrder);
            Collections.shuffle(commit, rnd);
            SummaryMerge m = new SummaryMerge();
            assertNull(m.add(null, root));
            for (List<Integer> a : commit) {
                assertNull(m.add(a, items.get(a)));
            }
            assertEquals(reference(ordered), m.lines(), "round " + round + ", commit order " + commit);
        }
    }

    @Test
    void malformedLine_mergesNothingFromThatResult() {
        SummaryMerge m = new SummaryMerge();
        assertNull(m.add(List.of(0), List.of(line("a", 2))));
        assertNotNull(m.add(List.of(1), List.of(line("a", 5), "{\"s\":\"b\"}")));
        assertEquals(List.of(line("a", 2)), m.lines());
        assertEquals(1, m.size());
    }

    @Test
    void addressOrder() {
        assertEquals(-1, SummaryMerge.compareAddresses(null, List.of(0)));
        assertEquals(-1, SummaryMerge.compareAddresses(List.of(3), List.of(2)));
        assertEquals(-1, SummaryMerge.compareAddresses(List.of(1), List.of(1, 0)));
        assertEquals(-1, SummaryMerge.compareAddresses(List.of(1, 1, 0), List.of(1, 0)));
        assertEquals(1, SummaryMerge.compareAddresses(List.of(0), List.of(1, 0)));
        assertEquals(0, SummaryMerge.compareAddresses(List.of(1, 2), List.of(1, 2)));
    }
}
