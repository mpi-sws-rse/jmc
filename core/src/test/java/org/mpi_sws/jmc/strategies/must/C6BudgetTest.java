package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * The event budget (DESIGN-A.md 4.5, 4.8 (13); N16, N17, T8). The verdict is that of {@link C6Oracle}: inconclusive iff
 * an execution with so many events can go on. {@link C5Recorder} tests the place: not before the cutoff test, only if
 * the next event exists, and before it is added.
 *
 * <p>Mutants to be killed here: budget tested before the cutoff test, or although no process can go on ({@code
 * budget/4/reply1}, {@code 0/both-wait}); one more or one less; a budget taken for exhaustion ({@code backlog*}).
 */
class C6BudgetTest {

    private static List<String> names() {
        List<String> names = new ArrayList<>();
        // Just enough, and one less.
        names.addAll(C6Cases.budgets("budget", "reply1", 4, 3, 0));
        names.addAll(C6Cases.budgets("budget", "reply2", 8, 7));
        names.addAll(C6Cases.budgets("budget", "reply-and-waiting", 4, 3));
        names.addAll(C6Cases.budgets("budget", "both-wait", 0));
        names.addAll(C6Cases.budgets("budget", "silent", 0));
        names.addAll(C6Cases.budgets("budget", "senders2", 3, 2));
        names.addAll(C6Cases.budgets("budget", "one-cut-one-goes-on", 5, 4));
        names.addAll(C6Cases.budgets("budget", "assume", 6, 5));
        names.addAll(C6Cases.budgets("budget", "revisit-uncuts", 6, 5));
        names.addAll(C6Cases.budgets("budget", "lasso", 2, 1));
        names.addAll(C6Cases.budgets("budget", "mutex2", 8, 7));
        // N17: with one event less the failure is not reached.
        names.addAll(C6Cases.budgets("budget", "bad-tick", 10, 9));
        names.addAll(C6Cases.budgets("budget", "bad-collector", 4, 3));
        // N16.
        names.addAll(C6Cases.budgets("rawbudget", "reply1", 6, 5));
        // Only a later iteration needs too many events.
        names.addAll(C6Cases.single("branch/"));
        return names;
    }

    @Test
    void justEnoughAndOneLess() throws Exception {
        C6Jvm.expect(names());
    }

    @Test
    void justEnoughAndOneLessOff() throws Exception {
        C6Jvm.expectOff(names());
    }

    /** Pending messages without a bound, or no checkpoint: never SAFE. */
    @Test
    void neverSafeWithoutABound() throws Exception {
        List<String> names = new ArrayList<>();
        for (String program : C6Programs.UNBOUNDED) {
            names.addAll(C6Cases.budgets("budget", program, 1, 12));
        }
        C6Jvm.expectBoth(names);
    }

    @Test
    void defaultBudget() {
        assertEquals(100_000, C6Adapter.defaultMaxEvents());
    }
}
