package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.strategies.state.StateReviewTest.UNREACHABLE;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.check;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.expectError;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.minus;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.probe;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.recordedInconsistent;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runMust;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runStateRaw;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.sync.AtomicBoolean;
import org.mpi_sws.jmc.api.mp.sync.AtomicInteger;
import org.mpi_sws.jmc.api.mp.sync.AtomicReference;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.api.mp.sync.Notify;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateReviewTest.Prog;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.MustRun;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The message-passing sync objects ({@code Mutex}, {@code AtomicInteger}, {@code AtomicBoolean},
 * {@code AtomicReference}, {@code Notify}) under the explicit-state strategy.
 *
 * <p><b>How the numbers are derived.</b> Each object is one daemon that serves requests one at a time, and a
 * caller waits for the reply. The only choice in an execution is the order in which each daemon takes the
 * requests it accepts: each such order is one execution graph, and one terminal state (the traces of the
 * daemons differ). A daemon left at its receive does not make an execution blocked.
 *
 * <p>With big steps and no store every path is executed to its end, so the number of terminal executions is
 * the number of orders of the <em>deliveries</em> (a daemon reads a request, a caller reads a reply). Below,
 * {@code D<-x} is the daemon reading x and {@code t<-x} a caller reading x. Deliveries of independent chains
 * interleave freely: chains of lengths m and n give C(m+n, n) orders.
 *
 * <p>The programs share nothing but the objects: no plain variable is written by one process and read by
 * another. Main awaits every process before it reads a result.
 */
class StateSyncTest {

    /**
     * A program that ends without an error, always in the same class.
     *
     * @param prog the program
     * @param blocked whether every execution ends blocked (otherwise every one ends complete)
     * @param graphs its distinct execution graphs, which is also its number of terminal states
     * @param paths its terminal executions with big steps and no store
     */
    record Derived(Prog prog, boolean blocked, int graphs, int paths) {}

    static final Options BIG_OFF = options(Granularity.BIG_STEP, Store.OFF);
    static final Options BIG_VALUE = options(Granularity.BIG_STEP, Store.VALUE);
    static final Options EVENT_FINE = options(Granularity.EVENT, Store.FINE);
    static final Options EVENT_VALUE = options(Granularity.EVENT, Store.VALUE);

    // ------------------------------------------------------------------ helpers

    static void require(boolean cond, String what) {
        if (!cond) {
            throw new AssertionError(what);
        }
    }

    /** Spawns the bodies as processes t1, t2, ... and awaits them in that order. */
    static void all(Runnable... bodies) {
        List<MpProcess.Handle> hs = new ArrayList<>();
        for (int i = 0; i < bodies.length; i++) {
            String name = "t" + (i + 1);
            hs.add(MpProcess.spawn(name, probe(name, bodies[i])));
        }
        for (MpProcess.Handle h : hs) {
            h.await();
        }
    }

    static String label(Prog p, Options o) {
        return p.name() + " " + o.granularity() + "/" + o.store();
    }

    /**
     * Runs {@code d} under {@code o}: exhausted without an error, every terminal state of the derived class,
     * the derived numbers of graphs, terminal states and (without a store) terminal executions, and every
     * recorded graph consistent.
     */
    static StateRun noError(Derived d, Options o, List<String> f) throws Exception {
        String label = label(d.prog(), o);
        StateRun r = check(label, d.prog(), o, Set.of(d.blocked() ? "complete:[blocked]" : "complete:[complete]"),
                null, f);
        System.out.println("SYNC " + r.describe());
        Set<?> right = d.blocked() ? r.blocked() : r.complete();
        Set<?> other = d.blocked() ? r.complete() : r.blocked();
        if (right.size() != d.graphs() || !other.isEmpty()) {
            f.add(label + ": " + right.size() + " graphs of the derived class and " + other.size()
                    + " of the other, derived " + d.graphs() + " and 0; " + r.describe());
        }
        if (r.keys().size() != d.graphs()) {
            f.add(label + ": " + r.keys().size() + " terminal states, derived " + d.graphs() + "; " + r.describe());
        }
        Search q = r.s().search();
        long ends = q.completeTerminals() + q.blockedTerminals();
        long derivedEnds = o.store() == Store.OFF ? d.paths() : d.graphs();
        if (ends != derivedEnds) {
            f.add(label + ": " + ends + " terminal executions, derived " + derivedEnds + "; " + r.describe());
        }
        recordedInconsistent(r).forEach(x -> f.add(label + ": inconsistent recorded graph: " + x));
        return r;
    }

    /** Both big-step modes, and the graph sets of the run without a store against those of {@code must}. */
    static void bigStepsAndMust(Derived d, List<String> f) throws Exception {
        StateRun s = noError(d, BIG_OFF, f);
        noError(d, BIG_VALUE, f);
        MustRun m = runMust(d.prog().name() + " must", d.prog().body().get());
        System.out.println("SYNC " + m.describe());
        if (m.thrown() != null || !m.s().exhausted()) {
            f.add(m.label() + ": did not finish cleanly; " + m.describe());
        }
        if (!m.complete().equals(s.complete())) {
            f.add(d.prog().name() + ": complete graphs differ: must " + m.complete().size() + ", state "
                    + s.complete().size() + "; only in must " + minus(m.complete(), s.complete())
                    + "; only in state " + minus(s.complete(), m.complete()));
        }
        if (!m.blocked().equals(s.blocked())) {
            f.add(d.prog().name() + ": blocked graphs differ: must " + m.blocked().size() + ", state "
                    + s.blocked().size() + "; only in must " + minus(m.blocked(), s.blocked())
                    + "; only in state " + minus(s.blocked(), m.blocked()));
        }
    }

    static void bigStepsAndMust(Derived... programs) throws Exception {
        List<String> f = new ArrayList<>();
        for (Derived d : programs) {
            bigStepsAndMust(d, f);
        }
        report(f);
    }

    static void noErrorIn(Options o, Derived... programs) throws Exception {
        List<String> f = new ArrayList<>();
        for (Derived d : programs) {
            noError(d, o, f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ 1. mutual exclusion

    static final String LOST_UPDATE = "lost update";

    /** Two processes each read the counter and then write it plus one, inside the lock or without it. */
    static Prog counter(boolean locked) {
        return new Prog(locked ? "counter with a mutex" : "counter without a mutex", () -> () -> {
            Mutex m = locked ? Mutex.create() : null;
            AtomicInteger c = AtomicInteger.create(0);
            Runnable body = () -> {
                if (locked) {
                    m.lock();
                }
                int v = c.get();
                c.set(v + 1);
                if (locked) {
                    m.unlock();
                }
            };
            all(body, body);
            int v = c.get();
            require(v == 2, LOST_UPDATE + ": final value " + v);
        });
    }

    /**
     * The free mutex takes L1 or L2 (2 choices). Say L1. While t1 holds the lock the mutex refuses L2, so t1's
     * get and set are the only requests to the counter, and t2 then reads 1 and writes 2: the final value is 2
     * in every execution, and each of the 2 grant orders fixes the graph. 2 complete graphs, 0 blocked.
     *
     * <p>Paths: from {@code M<-L1} up to {@code M<-U1} each delivery enables only the next. Then
     * {@code t1<-reply} (1 delivery) is independent of t2's chain {@code M<-L2, t2<-, C<-get, t2<-, C<-set, t2<-,
     * M<-U2, t2<-} (8): C(9, 1) = 9 orders. Main's final get comes alone. 2 x 9 = 18.
     */
    static Derived mutualExclusion() {
        return new Derived(counter(true), false, 2, 18);
    }

    /** No error; see {@link #mutualExclusion()}; equal graph sets under {@code must}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mutex_noLostUpdate_bigStep() throws Exception {
        bigStepsAndMust(mutualExclusion());
    }

    /** No error, 2 terminal states; see {@link #mutualExclusion()}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mutex_noLostUpdate_eventFine() throws Exception {
        noErrorIn(EVENT_FINE, mutualExclusion());
    }

    /** No error, 2 terminal states; see {@link #mutualExclusion()}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mutex_noLostUpdate_eventValue() throws Exception {
        noErrorIn(EVENT_VALUE, mutualExclusion());
    }

    // ------------------------------------------------------------------ 2. the lost update

    static void lostUpdateIn(Options... modes) throws Exception {
        List<String> f = new ArrayList<>();
        Prog p = counter(false);
        for (Options o : modes) {
            StateRun r = check(label(p, o), p, o, Set.of("error"), LOST_UPDATE + ": final value 1", f);
            System.out.println("SYNC " + r.describe());
        }
        report(f);
    }

    /**
     * Without the lock the counter may take get1, get2 and then both sets: both processes read 0 and write 1,
     * and main reads 1. No execution gives another wrong value: the set taken last wrote its reader's value plus
     * one, and that reader read 0 or 1. So: ERROR with main's assertion and the value 1, and a path that replays
     * to it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noMutex_lostUpdateFound_bigStep() throws Exception {
        lostUpdateIn(BIG_OFF, BIG_VALUE);
    }

    /** As {@link #noMutex_lostUpdateFound_bigStep()}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noMutex_lostUpdateFound_eventFine() throws Exception {
        lostUpdateIn(EVENT_FINE);
    }

    /** As {@link #noMutex_lostUpdateFound_bigStep()}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void noMutex_lostUpdateFound_eventValue() throws Exception {
        lostUpdateIn(EVENT_VALUE);
    }

    // ------------------------------------------------------------------ 3. one winner

    /**
     * Two compare-and-sets, 0 to 1 and 0 to 2; a winner adds one to a second register W. The register A takes one
     * of the two first (2 orders): that one succeeds and the other fails, so W receives one increment and then
     * main's get: 1. Main's gets come alone. 2 complete graphs, 0 blocked.
     *
     * <p>Paths: after {@code A<-first}, the winner's chain {@code t<-true, W<-add, t<-} (3) and the loser's
     * {@code A<-second, t<-false} (2) are independent: C(5, 2) = 10 orders. 2 x 10 = 20.
     */
    static Derived casRace() {
        return new Derived(new Prog("compare-and-set race", () -> () -> {
            AtomicInteger a = AtomicInteger.create(0);
            AtomicInteger wins = AtomicInteger.create(0);
            all(() -> {
                if (a.compareAndSet(0, 1)) {
                    wins.getAndIncrement();
                }
            }, () -> {
                if (a.compareAndSet(0, 2)) {
                    wins.getAndIncrement();
                }
            });
            int w = wins.get();
            require(w == 1, w + " winners");
            int v = a.get();
            require(v == 1 || v == 2, "final value " + v);
        }), false, 2, 20);
    }

    /** One winner in every execution; the graph sets equal {@code must}'s; see {@link #casRace()}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cas_oneWinner_bigStep_equalsMust() throws Exception {
        bigStepsAndMust(casRace());
    }

    /** One winner in every execution, 2 terminal states; see {@link #casRace()}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cas_oneWinner_eventFine() throws Exception {
        noErrorIn(EVENT_FINE, casRace());
    }

    /** One winner in every execution, 2 terminal states; see {@link #casRace()}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void cas_oneWinner_eventValue() throws Exception {
        noErrorIn(EVENT_VALUE, casRace());
    }

    // ------------------------------------------------------------------ 4. a process that waits forever

    /**
     * t1 waits for a notification nobody sends. The daemon takes the wait and answers nothing; t1, not a daemon,
     * stays at its receive: the execution is blocked, which is not an error. Main's await does not return, so
     * main never finishes and no lifecycle rule applies to it. 1 blocked graph, 1 path.
     */
    static Derived neverNotified() {
        return new Derived(new Prog("notified without a notifyOne", () -> () -> {
            Notify n = Notify.create();
            all(n::notified);
            throw new AssertionError(UNREACHABLE + ": main after an await of a process that waits forever");
        }), true, 1, 1);
    }

    /**
     * t1 notifies once, t2 waits twice; t2's second wait is sent after the first returned. The daemon takes N W W
     * or W N W; one notification serves one wait, so the second wait stays: 2 blocked graphs, 0 complete.
     *
     * <p>Paths: N first: {@code t1<-ack} (1) beside {@code N<-W, t2<-, N<-W} (3): C(4, 1) = 4. W first, then N
     * (the only request left): {@code t1<-ack} (1) beside {@code t2<-, N<-W} (2): C(3, 1) = 3. Together 7.
     */
    static Derived oneNotifyTwoWaits() {
        return new Derived(new Prog("one notifyOne, two waits", () -> () -> {
            Notify n = Notify.create();
            all(n::notifyOne, () -> {
                n.notified();
                n.notified();
            });
            throw new AssertionError(UNREACHABLE + ": main after an await of a process that waits forever");
        }), true, 2, 7);
    }

    /**
     * Two processes lock and never unlock. The mutex grants one of them (2 choices), which finishes; held, it
     * never takes the other's request, so the other waits forever: 2 blocked graphs, 0 complete. Each grant is
     * followed by one delivery only (the grant's reply): 2 paths.
     */
    static Derived neverReleased() {
        return new Derived(new Prog("mutex never released", () -> () -> {
            Mutex m = Mutex.create();
            all(m::lock, m::lock);
            throw new AssertionError(UNREACHABLE + ": main after an await of a process that waits forever");
        }), true, 2, 2);
    }

    /**
     * Every execution blocked, no error, nothing after main's awaits executed, and the blocked graphs of
     * {@code must}; see {@link #neverNotified()}, {@link #oneNotifyTwoWaits()}, {@link #neverReleased()}.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void waitsForever_isBlocked_bigStep_equalsMust() throws Exception {
        bigStepsAndMust(neverNotified(), oneNotifyTwoWaits(), neverReleased());
    }

    /** As {@link #waitsForever_isBlocked_bigStep_equalsMust()}, every step a decision. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void waitsForever_isBlocked_eventFine() throws Exception {
        noErrorIn(EVENT_FINE, neverNotified(), oneNotifyTwoWaits(), neverReleased());
    }

    /** As {@link #waitsForever_isBlocked_bigStep_equalsMust()}, every step a decision, value identity. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void waitsForever_isBlocked_eventValue() throws Exception {
        noErrorIn(EVENT_VALUE, neverNotified(), oneNotifyTwoWaits(), neverReleased());
    }

    // ------------------------------------------------------------------ 5. main without runMain

    /**
     * One process increments a register, main awaits it and reads 1. The register is a daemon, and here main is
     * the whole program, not run through {@code MpProcess.runMain}, so main's final request is never raised. The
     * lifecycle rules make this an error when main finishes, which it does in every execution: ERROR with the
     * rule's message in every mode, and a path that replays to it. The same body run through {@code runMain} is
     * the control: 1 complete graph, 1 path (one request at a time).
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void withoutRunMain_isLifecycleError() throws Exception {
        List<String> f = new ArrayList<>();
        Prog p = new Prog("register and one process", () -> () -> {
            AtomicInteger a = AtomicInteger.create(0);
            all(a::getAndIncrement);
            int v = a.get();
            require(v == 1, "final value " + v);
        });
        for (Options o : List.of(BIG_OFF, BIG_VALUE, EVENT_FINE, EVENT_VALUE)) {
            StateRun r = runStateRaw(label(p, o) + " without runMain", p.body().get(), o);
            System.out.println("SYNC " + r.describe());
            f.addAll(expectError(r, p.body().get(), true, o,
                    "daemons were spawned but main did not end through MpProcess.runMain", null));
            noError(new Derived(p, false, 1, 1), o, f);
        }
        report(f);
    }

    // ------------------------------------------------------------------ the other objects

    /**
     * Two {@code getAndSet(true)} on false; who reads false adds one to W. As {@link #casRace()}: the order at the
     * register decides, one process reads false. 2 complete graphs, 20 paths.
     */
    static Derived booleanRace() {
        return new Derived(new Prog("getAndSet race", () -> () -> {
            AtomicBoolean b = AtomicBoolean.create(false);
            AtomicInteger wins = AtomicInteger.create(0);
            Runnable body = () -> {
                if (!b.getAndSet(true)) {
                    wins.getAndIncrement();
                }
            };
            all(body, body);
            int w = wins.get();
            require(w == 1, w + " winners");
            require(b.get(), "final value false");
        }), false, 2, 20);
    }

    /**
     * Two compare-and-sets from {@code null} to different values; the winner adds one to W. As {@link #casRace()}:
     * 2 complete graphs, 20 paths. The messages carry {@code null} operands and nested messages.
     */
    static Derived referenceRace() {
        return new Derived(new Prog("reference compare-and-set race", () -> () -> {
            AtomicReference<Msg> r = AtomicReference.create(null);
            AtomicInteger wins = AtomicInteger.create(0);
            all(() -> {
                if (r.compareAndSet(null, new Msg(1))) {
                    wins.getAndIncrement();
                }
            }, () -> {
                if (r.compareAndSet(null, new Msg(2))) {
                    wins.getAndIncrement();
                }
            });
            int w = wins.get();
            require(w == 1, w + " winners");
            Msg v = r.get();
            require(new Msg(1).equals(v) || new Msg(2).equals(v), "final value " + v);
        }), false, 2, 20);
    }

    /**
     * One {@code notifyOne}, one wait. The daemon takes N first (the permit is stored and the wait consumes it) or
     * W first (the notification wakes it): 2 complete graphs, 0 blocked.
     *
     * <p>Paths: N first: {@code t1<-ack} (1) beside {@code N<-W, t2<-} (2): 3. W first, then N: {@code t1<-ack}
     * beside {@code t2<-}: 2. Together 5.
     */
    static Derived notifyOnce() {
        return new Derived(new Prog("one notifyOne, one wait", () -> () -> {
            Notify n = Notify.create();
            all(n::notifyOne, n::notified);
        }), false, 2, 5);
    }

    /** See {@link #booleanRace()}, {@link #referenceRace()}, {@link #notifyOnce()}; graph sets equal {@code must}'s. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void otherObjects_bigStep_equalsMust() throws Exception {
        bigStepsAndMust(booleanRace(), referenceRace(), notifyOnce());
    }
}
