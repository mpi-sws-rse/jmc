package org.mpi_sws.jmc.api.mp.sync;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.summary.Tag;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.util.List;

/**
 * The sync objects under {@code must}: distinct complete and blocked graphs, each count derived by hand before the
 * run (below each test), with optimality (iterations = complete + blocked) and exhaustion. The programs check their
 * own outcomes with {@code AssertionError}s, which fail the run.
 *
 * <p>Every object's operations go to its one daemon, and each graph is fixed by the order in which the daemon takes
 * the requests it accepts; the derivations count those orders.
 */
class SyncTest {

    record Run(MustStrategy s, JmcModelCheckerReport report, Throwable thrown) {}

    static Run must(String name, Runnable body) {
        String path = "build/test-results/sync/" + name;
        MustStrategy s = new MustStrategy(1L, path);
        JmcModelCheckerReport report = null;
        Throwable thrown = null;
        try {
            JmcCheckerConfiguration c = new JmcCheckerConfiguration.Builder().strategyType("must")
                    .strategyConstructor(x -> s).numIterations(10000).seed(1L).reportPath(path).build();
            report = new JmcModelChecker(c).check(new JmcFunctionalTestTarget(name, () -> MpProcess.runMain(body)));
        } catch (Throwable t) {
            thrown = t;
        }
        System.out.println("SYNC " + name + " complete=" + s.distinctCompleteGraphs() + " blocked="
                + s.distinctBlockedGraphs() + " iterations=" + s.iterations() + " exhausted=" + s.exhausted()
                + " error=" + (report == null ? "-" : report.getErrorMessage()) + " thrown=" + thrown);
        return new Run(s, report, thrown);
    }

    static void counts(String name, Runnable body, int complete, int blocked) {
        Run r = must(name, body);
        assertNull(r.thrown(), "the run threw");
        assertNull(r.report().getErrorMessage(), "the program failed");
        assertEquals(complete, r.s().distinctCompleteGraphs(), "distinct complete graphs");
        assertEquals(blocked, r.s().distinctBlockedGraphs(), "distinct blocked graphs");
        assertEquals(complete + blocked, r.s().iterations(), "iterations == complete + blocked");
        assertTrue(r.s().exhausted(), "exhausted");
    }

    static void check(boolean cond, String what) {
        if (!cond) {
            throw new AssertionError(what);
        }
    }

    /** Spawns the bodies as processes t1, t2, ... and awaits them all. */
    static void all(Runnable... bodies) {
        List<MpProcess.Handle> hs = new java.util.ArrayList<>();
        for (int i = 0; i < bodies.length; i++) {
            hs.add(MpProcess.spawn("t" + (i + 1), bodies[i]));
        }
        for (MpProcess.Handle h : hs) {
            h.await();
        }
    }

    /** The harness sees a program's own check: a failing {@code check} in a process fails the run. */
    @Test
    void harness_detectsFailingCheck() {
        Run r = must("harness-detects", () -> {
            AtomicInteger a = AtomicInteger.create(0);
            all(a::getAndIncrement, a::getAndIncrement);
            check(a.get() == 3, "final 3 (wrong on purpose)");
        });
        assertTrue(r.thrown() != null || r.report().getErrorMessage() != null, "a failing check must fail the run");
    }

    // ---------------------------------------------------------------- Mutex

    static void lockers(int n, boolean fifo) {
        Mutex m = fifo ? Mutex.create(org.mpi_sws.jmc.mp.events.CommunicationModel.P2P, true) : Mutex.create();
        int[] counter = {0};
        Runnable locker = () -> {
            m.lock();
            counter[0]++;
            m.unlock();
        };
        Runnable[] bodies = new Runnable[n];
        java.util.Arrays.fill(bodies, locker);
        all(bodies);
        check(counter[0] == n, "counter " + counter[0]);
    }

    /**
     * Two lockers, as TraceForge's tests/sync/mutex.rs:62. The daemon, free, takes one of the two pending
     * {@code Lock}s (2 choices); held, it takes only the holder's {@code Unlock} (the other {@code Lock} is refused by
     * the guard, so it is never an alternative); free again, the remaining {@code Lock}, then its {@code Unlock}.
     * 2 complete, 0 blocked.
     */
    @Test
    void mutex_twoLockers_2() {
        counts("mutex-two", () -> lockers(2, false), 2, 0);
    }

    /** As above with three lockers: the grant orders, 3! = 6 complete. */
    @Test
    void mutex_threeLockers_6() {
        counts("mutex-three", () -> lockers(3, false), 6, 0);
    }

    /**
     * {@code fifo}: the daemon takes every request. First receive: L1 or L2 (2). Say L1 (granted). Next: L2 or U1,
     * both possible (2): L2 then U1 grants t2 at the unlock; U1 then L2 grants t2 at once. Then U2. 2 x 2 = 4.
     */
    @Test
    void mutex_twoLockersFifo_4() {
        counts("mutex-two-fifo", () -> lockers(2, true), 4, 0);
    }

    /**
     * t1 locks and unlocks, t2 tries. Free: the daemon takes L1 or T2. T2 first: t2 holds; held, the guard takes
     * U2 only (L1 waits); then L1, U1: 1 execution. L1 first: held; pending T2 and, after the grant, U1 (2 orders):
     * T2 then U1 (try fails), or U1 then T2 (try succeeds, then U2). 3 complete; the try succeeds in 2.
     */
    @Test
    void mutex_tryLock_3() {
        counts("mutex-try", () -> {
            Mutex m = Mutex.create();
            all(() -> {
                m.lock();
                m.unlock();
            }, () -> {
                if (m.tryLock()) {
                    m.unlock();
                }
            });
        }, 3, 0);
    }

    /**
     * {@code fifo} grant order: three lockers each record the ticket of their grant (the position of their
     * {@code Lock} among those the daemon took), in the order they hold the lock. FIFO makes the list increasing in
     * every execution; when two {@code Lock}s are queued behind a holder (the daemon takes L, L, L before the first
     * unlock), a LIFO queue would grant ticket 2 before 1 and fail. The complete count is not asserted; no execution
     * may be blocked (a stranded locker would skip the order check).
     */
    @Test
    void mutex_fifoGrantOrder() {
        Run r = must("mutex-fifo-order", () -> {
            Mutex m = Mutex.create(org.mpi_sws.jmc.mp.events.CommunicationModel.P2P, true);
            List<Integer> order = new java.util.ArrayList<>();
            Runnable locker = () -> {
                int t = m.lockTicket();
                order.add(t);
                m.unlock();
            };
            all(locker, locker, locker);
            check(order.equals(List.of(0, 1, 2)), "grant order " + order);
        });
        assertNull(r.thrown(), "the run threw");
        assertNull(r.report().getErrorMessage(), "the program failed");
        assertTrue(r.s().exhausted(), "exhausted");
        assertEquals(0, r.s().distinctBlockedGraphs(), "no locker is ever stranded");
        assertEquals(r.s().distinctCompleteGraphs(), r.s().iterations(), "iterations == complete");
    }

    /** An unlock by a process that does not hold the lock throws; one request, 1 execution. */
    @Test
    void mutex_unlockNotHeld_throws() {
        counts("mutex-not-held", () -> {
            Mutex m = Mutex.create();
            boolean[] thrown = {false};
            all(() -> {
                try {
                    m.unlock();
                } catch (IllegalMonitorStateException e) {
                    thrown[0] = true;
                }
            });
            check(thrown[0], "unlock by a non-holder did not throw");
        }, 1, 0);
    }

    // ---------------------------------------------------------------- atomics

    /**
     * Two compare-and-sets 0 to 1 (TraceForge's tests/sync/atomic.rs:50): the daemon takes one first (2 orders);
     * exactly one succeeds. Main's {@code get} after both comes alone. 2 complete.
     */
    @Test
    void atomic_twoCas_2() {
        counts("atomic-two-cas", () -> {
            AtomicInteger a = AtomicInteger.create(0);
            boolean[] ok = new boolean[2];
            all(() -> ok[0] = a.compareAndSet(0, 1), () -> ok[1] = a.compareAndSet(0, 1));
            check(ok[0] ^ ok[1], "exactly one CAS succeeds");
            check(a.get() == 1, "value 1");
        }, 2, 0);
    }

    /**
     * A ladder: t1 CAS(0,1), t2 CAS(1,2), t2 reads the witness with compareAndExchange. Orders: t1 first (both
     * succeed, final 2) or t2 first (t2 sees 0 and fails, t1 succeeds, final 1). 2 complete.
     */
    @Test
    void atomic_casLadder_2() {
        counts("atomic-ladder", () -> {
            AtomicInteger a = AtomicInteger.create(0);
            boolean[] ok1 = {false};
            int[] seen2 = {-1};
            all(() -> ok1[0] = a.compareAndSet(0, 1), () -> seen2[0] = a.compareAndExchange(1, 2));
            check(ok1[0], "t1's CAS always succeeds");
            int v = a.get();
            check(seen2[0] == 1 ? v == 2 : (seen2[0] == 0 && v == 1), "witness " + seen2[0] + ", final " + v);
        }, 2, 0);
    }

    /** Two getAndIncrement: 2 orders; the old values are 0 and 1, the final value 2. */
    @Test
    void atomic_getAndIncrement_2() {
        counts("atomic-inc", () -> {
            AtomicInteger a = AtomicInteger.create(0);
            int[] old = new int[2];
            all(() -> old[0] = a.getAndIncrement(), () -> old[1] = a.getAndIncrement());
            check((old[0] == 0 && old[1] == 1) || (old[0] == 1 && old[1] == 0), "old values 0 and 1");
            check(a.get() == 2, "final 2");
        }, 2, 0);
    }

    /** Two getAndSet(true) on false: 2 orders; exactly one reads false. */
    @Test
    void atomicBoolean_getAndSet_2() {
        counts("atomic-bool", () -> {
            AtomicBoolean b = AtomicBoolean.create(false);
            boolean[] old = new boolean[2];
            all(() -> old[0] = b.getAndSet(true), () -> old[1] = b.getAndSet(true));
            check(old[0] ^ old[1], "exactly one reads false");
            check(b.get(), "final true");
        }, 2, 0);
    }

    /** A value for {@link AtomicReference}. */
    @Tag("SyncTestVal")
    record Val(int v) implements MpMessage {}

    /** Two CAS(null, Val(i)) on a reference: 2 orders; one succeeds, compared by value. */
    @Test
    void atomicReference_twoCas_2() {
        counts("atomic-ref", () -> {
            AtomicReference<Val> r = AtomicReference.create(null);
            boolean[] ok = new boolean[2];
            all(() -> ok[0] = r.compareAndSet(null, new Val(1)), () -> ok[1] = r.compareAndSet(null, new Val(2)));
            check(ok[0] ^ ok[1], "exactly one CAS succeeds");
            Val v = r.get();
            check(v.equals(new Val(ok[0] ? 1 : 2)), "final " + v);
            check(r.compareAndSet(new Val(v.v()), new Val(3)), "CAS by an equal value");
        }, 2, 0);
    }

    // ---------------------------------------------------------------- Notify

    /**
     * t1 notifies once, t2 waits once. The daemon takes the notify first (permit stored, the wait consumes it) or
     * the wait first (the notify wakes it): 2 complete, 0 blocked.
     */
    @Test
    void notify_beforeOrAfterWait_2() {
        counts("notify-one", () -> {
            Notify n = Notify.create();
            all(n::notifyOne, n::notified);
        }, 2, 0);
    }

    /**
     * t1 notifies twice, t2 waits twice (its second wait is sent after the first returns; t1's two requests in
     * order). Daemon orders: NNWW (one permit: the second wait blocks), NWNW, NWWN, WNNW, WNWN (complete); WWNN is
     * impossible. 4 complete, 1 blocked: the permit does not accumulate.
     */
    @Test
    void notify_permitDoesNotAccumulate_4_1() {
        counts("notify-permit", () -> {
            Notify n = Notify.create();
            all(() -> {
                n.notifyOne();
                n.notifyOne();
            }, () -> {
                n.notified();
                n.notified();
            });
        }, 4, 1);
    }

    /**
     * FIFO wake-up: two waiters wait once each, one {@code notifyOne}. The daemon takes the three requests in any of
     * 3! = 6 orders; in each, one waiter stays blocked: 0 complete, 6 blocked. The woken waiter's wait is always
     * ticket 0 (the first wait taken): N first, the first wait consumes the permit; W N W, the notify wakes the only
     * waiter; W W N, FIFO wakes ticket 0, where LIFO would wake ticket 1 and fail the check.
     */
    @Test
    void notify_fifoWake_0_6() {
        counts("notify-fifo", () -> {
            Notify n = Notify.create();
            Runnable waiter = () -> check(n.notifiedTicket() == 0, "woken out of order");
            all(n::notifyOne, waiter, waiter);
        }, 0, 6);
    }

    /** One notify, two waits: NWW and WNW each leave the second wait blocked. 0 complete, 2 blocked. */
    @Test
    void notify_oneNotifyTwoWaits_0_2() {
        counts("notify-short", () -> {
            Notify n = Notify.create();
            all(n::notifyOne, () -> {
                n.notified();
                n.notified();
            });
        }, 0, 2);
    }
}
