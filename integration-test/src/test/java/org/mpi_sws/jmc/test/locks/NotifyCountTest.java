package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.time.Duration;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcInvalidConfigurationException;

/**
 * One {@code notifyAll} wakes all waiters of a monitor, a {@code notify} wakes one of the tasks
 * that wait when it is made. Each row checks a correct program: every iteration must end, and
 * without an error. A blocked check fails by the time limit.
 *
 * <p>The rows with one notifier also check in each iteration that every waiter woke up exactly
 * once. Over the iterations in which all of them waited when they were notified, two or more
 * waiters must have woken up in at least two different orders: this shows that the checker chooses
 * between them. It does not depend on the drawn numbers in practice, since it fails only if
 * hundreds of random schedules agree on one order. That every order is possible is checked, without
 * random choices, by the unit test of the tracker.
 */
@JmcIgnoreInstrumentation
public class NotifyCountTest {

    /** The number of iterations of each check. */
    private static final int ITERATIONS = 300;
    /** The time after which a check counts as blocked. */
    private static final Duration LIMIT = Duration.ofSeconds(120);
    /** How often a blocked check is interrupted, once per second, to make it end. */
    private static final int INTERRUPTS = 30;

    /** One run of the program under test. */
    @JmcIgnoreInstrumentation
    @FunctionalInterface
    private interface Body {
        /** Runs the program once. */
        void run() throws InterruptedException;
    }

    /** The configuration of a check under the named strategy; an invalid one fails the row. */
    private static JmcCheckerConfiguration configuration(String strategy) {
        try {
            return new JmcCheckerConfiguration.Builder()
                    .strategyType(strategy)
                    .numIterations(ITERATIONS)
                    .seed(1L)
                    .build();
        } catch (JmcInvalidConfigurationException e) {
            throw new AssertionError("invalid configuration", e);
        }
    }

    /**
     * Checks the program under the named strategy; all iterations must run and end without an
     * error.
     */
    private static void checkProgram(String strategy, Body body) {
        int[] ended = new int[1];
        JmcCheckerConfiguration config = configuration(strategy);
        JmcFunctionalTestTarget target =
                new JmcFunctionalTestTarget(
                        "NotifyCountProgram",
                        () -> {
                            try {
                                body.run();
                            } catch (InterruptedException e) {
                                throw new IllegalStateException(e);
                            }
                            ended[0]++;
                        });
        runWithinLimit(config, target);
        assertEquals(ITERATIONS, ended[0], "iterations that ended");
    }

    /**
     * Runs the check on a thread of its own and fails if it does not end within {@link #LIMIT}. A
     * blocked check is interrupted and its end awaited: the checker then ends the iteration and
     * the run, after which the threads of the program can no longer act on a later check. One
     * interrupt can get lost in a scheduling step, hence the repetition.
     */
    private static void runWithinLimit(
            JmcCheckerConfiguration config, JmcFunctionalTestTarget target) {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread checker =
                new Thread(
                        () -> {
                            try {
                                new JmcModelChecker(config).check(target);
                            } catch (Throwable t) {
                                failure.set(t);
                            }
                        },
                        "notify-count-checker");
        checker.setDaemon(true);
        checker.start();
        try {
            checker.join(LIMIT.toMillis());
            if (checker.isAlive()) {
                for (int i = 0; i < INTERRUPTS && checker.isAlive(); i++) {
                    checker.interrupt();
                    checker.join(1000L);
                }
                fail(
                        "the check did not end within "
                                + LIMIT
                                + (checker.isAlive() ? " and could not be stopped" : ""));
            }
        } catch (InterruptedException e) {
            checker.interrupt();
            throw new IllegalStateException(e);
        }
        if (failure.get() != null) {
            throw new AssertionError("the check failed: " + failure.get(), failure.get());
        }
    }

    /**
     * Checks the program with the given number of waiters and one {@code notifyAll}, or one {@code
     * notify} per waiter, and the wake-ups of its iterations.
     */
    private static void check(String strategy, int waiters, boolean all) {
        Set<Integer> orders = new TreeSet<>();
        checkProgram(strategy, () -> iteration(waiters, all, orders));
        int required = waiters > 1 ? 2 : 1;
        assertTrue(
                orders.size() >= required,
                "at least " + required + " orders of the wake-ups expected, seen: " + orders);
    }

    /**
     * Runs the program once, checks that each waiter woke up once, and adds the order of the
     * wake-ups to {@code orders} if all waiters waited when they were notified.
     */
    private static void iteration(int waiters, boolean all, Set<Integer> orders)
            throws InterruptedException {
        int[] seen = new int[2];
        NotifyCountProgram program = new NotifyCountProgram(waiters);
        if (all) {
            program.oneNotifyAll(seen);
        } else {
            program.oneNotifyPerWaiter(seen);
        }
        assertEachOnce(waiters, seen[1]);
        if (seen[0] == waiters) {
            orders.add(seen[1]);
        }
    }

    /** The digits of {@code order} are the numbers from 1 to {@code waiters}, each once. */
    private static void assertEachOnce(int waiters, int order) {
        int[] count = new int[10];
        for (int rest = order; rest > 0; rest /= 10) {
            count[rest % 10]++;
        }
        for (int number = 0; number < count.length; number++) {
            int expected = number >= 1 && number <= waiters ? 1 : 0;
            assertEquals(
                    expected, count[number], "wake-ups of waiter " + number + " in " + order);
        }
    }

    /** Checks the program in which two threads begin to wait after the first was notified. */
    private static void checkLaterWaiters(String strategy) {
        checkProgram(strategy, () -> new NotifyCountProgram(3).laterWaitersAfterANotify());
    }

    /** A notifyAll wakes one waiter, under random. */
    @Test
    public void notifyAllWakesOneWaiterRandom() {
        check("random", 1, true);
    }

    /** A notifyAll wakes one waiter, under pct. */
    @Test
    public void notifyAllWakesOneWaiterPct() {
        check("pct", 1, true);
    }

    /** A notifyAll wakes two waiters, each once and in differing orders, under random. */
    @Test
    public void notifyAllWakesTwoWaitersRandom() {
        check("random", 2, true);
    }

    /** A notifyAll wakes two waiters, each once and in differing orders, under pct. */
    @Test
    public void notifyAllWakesTwoWaitersPct() {
        check("pct", 2, true);
    }

    /** A notifyAll wakes three waiters, each once and in differing orders, under random. */
    @Test
    public void notifyAllWakesThreeWaitersRandom() {
        check("random", 3, true);
    }

    /** A notifyAll wakes three waiters, each once and in differing orders, under pct. */
    @Test
    public void notifyAllWakesThreeWaitersPct() {
        check("pct", 3, true);
    }

    /** Two notifies wake two waiters, each once and in differing orders, under random. */
    @Test
    public void twoNotifiesWakeTwoWaitersRandom() {
        check("random", 2, false);
    }

    /** Two notifies wake two waiters, each once and in differing orders, under pct. */
    @Test
    public void twoNotifiesWakeTwoWaitersPct() {
        check("pct", 2, false);
    }

    /**
     * The first waiter must still be able to wake up after a second notify, made when two more
     * threads wait: only then does the join of the first thread end in every iteration, under
     * random. The precise rule is pinned by the rows of the unit test TrackWaitNotifyCountTest.
     */
    @Test
    public void laterWaitersLeaveTheEarlierNotifyToItsWaiterRandom() {
        checkLaterWaiters("random");
    }

    /**
     * The first waiter must still be able to wake up after a second notify, made when two more
     * threads wait: only then does the join of the first thread end in every iteration, under
     * pct. The precise rule is pinned by the rows of the unit test TrackWaitNotifyCountTest.
     */
    @Test
    public void laterWaitersLeaveTheEarlierNotifyToItsWaiterPct() {
        checkLaterWaiters("pct");
    }
}
