package org.mpi_sws.jmc.mp.state;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * {@link Decision}: the order is total, consistent with {@code equals}, and is by task, then kind,
 * then the two numbers.
 */
class DecisionTest {

    /** Every kind, two tasks, and numbers that differ only in {@code a} or only in {@code b}. */
    private static List<Decision> sample() {
        List<Decision> out = new ArrayList<>();
        for (long task : new long[] {1, 2}) {
            for (Decision.Kind k : Decision.Kind.values()) {
                for (long a : new long[] {0, 1, 5}) {
                    for (long b : new long[] {0, 3}) {
                        out.add(new Decision(task, k, a, b));
                    }
                }
            }
        }
        out.add(Decision.run(1));
        out.add(Decision.deliver(1, 2, 3));
        out.add(Decision.bottom(2));
        out.add(Decision.choose(2, 4));
        out.add(Decision.emit(1));
        out.add(Decision.drain(1));
        return out;
    }

    private static int sgn(int x) {
        return Integer.signum(x);
    }

    /** compareTo is 0 exactly for equal decisions, antisymmetric and transitive. */
    @Test
    void totalOrderConsistentWithEquals() {
        List<Decision> s = sample();
        for (Decision x : s) {
            assertEquals(0, x.compareTo(x));
            for (Decision y : s) {
                assertEquals(x.equals(y), x.compareTo(y) == 0, x + " vs " + y);
                assertEquals(-sgn(y.compareTo(x)), sgn(x.compareTo(y)), x + " vs " + y);
                for (Decision z : s) {
                    if (x.compareTo(y) < 0 && y.compareTo(z) < 0) {
                        assertTrue(x.compareTo(z) < 0, x + " < " + y + " < " + z);
                    }
                }
            }
        }
    }

    /** The order is by task first, then kind (in declaration order), then a, then b. */
    @Test
    void lexicographicByTaskKindThenOperands() {
        List<Decision> expected = List.of(
                Decision.run(1),
                Decision.deliver(1, 0, 9),
                Decision.deliver(1, 2, 0),
                Decision.deliver(1, 2, 3),
                Decision.bottom(1),
                Decision.choose(1, 0),
                Decision.choose(1, 1),
                Decision.emit(1),
                Decision.drain(1),
                Decision.run(2));
        List<Decision> shuffled = new ArrayList<>(expected);
        Collections.reverse(shuffled);
        Collections.sort(shuffled);
        assertEquals(expected, shuffled);
    }
}
