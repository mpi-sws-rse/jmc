package org.mpi_sws.jmc.mp.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.mp.cli.AssertionsAsErrTest.Value;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;
import org.mpi_sws.jmc.strategies.mp.MpFailureKind;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;
import org.mpi_sws.jmc.strategies.must.MustStrategy;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * A receive guard that fails a {@code JmcAssert.check}, with failed assertions summarised, is the guard's fault on
 * every thread that evaluates it: no process raises a failed-assertion event for it, and no process's end reports it
 * as its own failed assertion. Under {@code must}, the guard is evaluated (a) on the receiver's own thread, at its
 * receive; (b) on a later sender's thread, when its send re-tests a receive already in the graph; (c) on the thread
 * of another process whose scheduling step re-tests a parked receive (here the sender's, at its end). Under {@code
 * mp-random}, on the receiver's or a sender's thread.
 */
class GuardAssertionPathsTest {

    static final CommunicationModel M = CommunicationModel.P2P;

    /** What the strategy saw, in order: an event or a guard evaluation, with the thread it ran on. */
    record Rec(String kind, JmcRuntimeEvent.Type type, Long task, String thread, Object assertion,
            Object caughtAssertion, Object failure) {}

    static final List<Rec> LOG = Collections.synchronizedList(new ArrayList<>());

    /** The thread of path (c)'s sender s, in the last iteration that ran it. */
    static volatile Thread senderOfC;

    static boolean guardFails(int n, int failing, String message) {
        LOG.add(new Rec("guard", null, null, Thread.currentThread().getName(), null, null, null));
        JmcAssert.check(n != failing, message);
        return true;
    }

    /** (a): r takes message 1, then its guarded receive finds message 2 already there. */
    static void pathA() {
        MpProcess.Handle r = MpProcess.spawn("r", () -> {
            Channel.recv(M);
            Channel.recv(M, m -> guardFails(((Value) m).n(), 2, "guard a"));
        });
        MpProcess.Handle s = MpProcess.spawn("s", () -> {
            Channel.send(M, r.tid(), new Value(1));
            Channel.send(M, r.tid(), new Value(2));
        });
        r.await();
        s.await();
    }

    /** As (a), but r catches the guard's error and returns normally. */
    static void pathACaught() {
        MpProcess.Handle r = MpProcess.spawn("r", () -> {
            Channel.recv(M);
            try {
                Channel.recv(M, m -> guardFails(((Value) m).n(), 2, "guard a"));
            } catch (AssertionError e) {
                // The program swallows its guard's error.
                LOG.add(new Rec("caught", null, null, Thread.currentThread().getName(), null, null, null));
            }
        });
        MpProcess.Handle s = MpProcess.spawn("s", () -> {
            Channel.send(M, r.tid(), new Value(1));
            Channel.send(M, r.tid(), new Value(2));
        });
        r.await();
        s.await();
    }

    /**
     * (b): s0 (spawned before r) sends 1 and r takes it; s2's later send of 2 makes its backward revisits test r's
     * guard on 2, on s2's thread.
     */
    static void pathB() {
        Tid[] rt = new Tid[1];
        MpProcess.Handle s0 = MpProcess.spawn("s0", () -> Channel.send(M, rt[0], new Value(1)));
        MpProcess.Handle r = MpProcess.spawn("r", () -> Channel.recv(M, m -> guardFails(((Value) m).n(), 2,
                "guard b")));
        rt[0] = r.tid();
        MpProcess.Handle s2 = MpProcess.spawn("s2", () -> Channel.send(M, r.tid(), new Value(2)));
        s0.await();
        r.await();
        s2.await();
    }

    /** (c): r parks (nothing to read); s sends and ends; the step of s's end re-tests r's guard. */
    static void pathC() {
        MpProcess.Handle r = MpProcess.spawn("r", () -> Channel.recv(M, m -> guardFails(((Value) m).n(), 1,
                "guard c")));
        MpProcess.Handle s = MpProcess.spawn("s", () -> {
            senderOfC = Thread.currentThread();
            Channel.send(M, r.tid(), new Value(1));
        });
        r.await();
        s.await();
    }

    static Rec record(JmcRuntimeEvent e) {
        Map<String, Object> p = e.getParams() == null ? Map.of() : e.getParams();
        return new Rec("event", e.getType(), e.getTaskId(), Thread.currentThread().getName(), p.get("assertion"),
                p.get("caughtAssertion"), p.get("failure"));
    }

    static final class MustRecorder extends MustStrategy {
        MustRecorder(String path) {
            super(1L, path);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
            LOG.add(record(event));
            super.updateEvent(event);
        }
    }

    static final class RandomRecorder extends MpRandomSchedulingStrategy {
        RandomRecorder(long seed, String path) {
            super(seed, path);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
            LOG.add(record(event));
            super.updateEvent(event);
        }
    }

    record Outcome(List<Rec> log, Throwable thrown, SchedulingStrategy strategy) {
        List<Rec> events(JmcRuntimeEvent.Type type) {
            return log.stream().filter(r -> r.type() == type).toList();
        }

        /** The thread of the first guard evaluation that failed its check (the last one logged). */
        String guardThread() {
            List<Rec> g = log.stream().filter(r -> r.kind().equals("guard")).toList();
            return g.get(g.size() - 1).thread();
        }

        /** The task whose events ran on {@code thread}, or {@code null} if none did. */
        Long taskOn(String thread) {
            return log.stream().filter(r -> r.kind().equals("event") && r.thread().equals(thread) && r.task() != null)
                    .map(Rec::task).findFirst().orElse(null);
        }

        @Override
        public String toString() {
            StringBuilder b = new StringBuilder();
            log.forEach(r -> b.append("\n  ").append(r));
            return b.append("\n  thrown: ").append(thrown).toString();
        }
    }

    static Outcome run(String label, Runnable body, SchedulingStrategy s, int iterations) {
        LOG.clear();
        String path = "build/test-results/guard-assertion-paths/" + label;
        Throwable thrown = null;
        try {
            JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                    .strategyType(s instanceof MustStrategy ? "must" : "mp-random")
                    .strategyConstructor(c -> s)
                    .numIterations(iterations)
                    .seed(1L)
                    .reportPath(path)
                    .build();
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(label, body::run));
        } catch (Throwable t) {
            thrown = t;
        }
        List<Rec> log;
        synchronized (LOG) {
            log = List.copyOf(LOG);
        }
        return new Outcome(log, thrown, s);
    }

    static Outcome must(String label, Runnable body) {
        MustRecorder s = new MustRecorder("build/test-results/guard-assertion-paths/" + label);
        s.setAssertionsAsErr(true);
        return run(label, body, s, 10000);
    }

    /**
     * The guard fault under {@code must}: no failed-assertion event; no process ends with its own failed assertion;
     * the fault is of kind {@code PROCESS}; the iteration stops there (one iteration).
     */
    static void assertGuardFault(Outcome o) {
        assertTrue(o.events(JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT).isEmpty(), "no failed-assertion event" + o);
        for (Rec f : o.events(JmcRuntimeEvent.Type.FINISH_EVENT)) {
            assertFalse(Boolean.TRUE.equals(f.assertion()) || Boolean.TRUE.equals(f.caughtAssertion()),
                    "no process ends with its own failed assertion" + o);
        }
        assertNotNull(o.thrown(), "the run fails" + o);
        MustStrategy m = (MustStrategy) o.strategy();
        assertEquals(MpFailureKind.PROCESS, m.failureKind(), o.toString());
        assertEquals(1, m.iterations(), "the iteration stops at the guard fault" + o);
    }

    @Test
    void must_receiversOwnThread() {
        Outcome o = must("must-a", GuardAssertionPathsTest::pathA);
        assertEquals(2L, o.taskOn(o.guardThread()), "evaluated on r's thread" + o);
        assertGuardFault(o);
    }

    @Test
    void must_laterSendersThread() {
        Outcome o = must("must-b", GuardAssertionPathsTest::pathB);
        assertEquals(4L, o.taskOn(o.guardThread()), "evaluated on s2's thread" + o);
        assertGuardFault(o);
    }

    @Test
    @Timeout(120)
    void must_parkedReceiveRetestedInAnotherProcesssStep() throws Exception {
        senderOfC = null;
        Outcome o = must("must-c", GuardAssertionPathsTest::pathC);
        assertEquals(3L, o.taskOn(o.guardThread()), "evaluated on s's thread" + o);
        assertGuardFault(o);
        // s raises its end event before the step that re-tests r's guard, so that event's flags are fixed before
        // the guard runs; what s would carry is its remembered assertion.
        assertTrue(senderOfC instanceof MpThread, "s ran on a process thread" + o);
        Field f = MpThread.class.getDeclaredField("reportedAssertion");
        f.setAccessible(true);
        assertNull(f.get(senderOfC), "s remembers no reported assertion" + o);
        String thrown = String.valueOf(o.thrown());
        assertTrue(thrown.contains("the receive guard of process") && thrown.contains("(task 2)"),
                "Must's guard fault against the receiver r" + o);
    }

    @Test
    void must_caughtByTheReceiver_stillAGuardFault() {
        Outcome o = must("must-a-caught", GuardAssertionPathsTest::pathACaught);
        assertEquals(2L, o.taskOn(o.guardThread()), "evaluated on r's thread" + o);
        assertTrue(o.log().stream().anyMatch(r -> r.kind().equals("caught")), "r caught the guard's error" + o);
        assertGuardFault(o);
        assertTrue(String.valueOf(o.thrown()).contains("the receive guard of process"), o.toString());
    }

    /**
     * Under {@code mp-random}, over several seeds (the guard runs on the receiver's or a sender's thread): no
     * failed-assertion event, so the run fails with the guard's own error, not with a re-entrant event of the guard.
     */
    @Test
    void mpRandom_noEventOnAnyThread() {
        int onReceiver = 0;
        int onSender = 0;
        for (long seed = 1; seed <= 20; seed++) {
            for (boolean a : new boolean[] {true, false}) {
                RandomRecorder s = new RandomRecorder(seed, "build/test-results/guard-assertion-paths/random");
                s.setAssertionsAsErr(true);
                Outcome o = run("random-" + (a ? "a" : "c") + "-" + seed, a ? GuardAssertionPathsTest::pathA
                        : GuardAssertionPathsTest::pathC, s, 5);
                assertTrue(o.events(JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT).isEmpty(), o.toString());
                assertNotNull(o.thrown(), o.toString());
                assertFalse(String.valueOf(o.thrown()).contains("instrumented access"), o.toString());
                assertTrue(String.valueOf(o.thrown()).contains(a ? "guard a" : "guard c"), o.toString());
                assertEquals(MpFailureKind.PROCESS, s.failureKind(), o.toString());
                for (Rec f : o.events(JmcRuntimeEvent.Type.FINISH_EVENT)) {
                    assertFalse(Boolean.TRUE.equals(f.assertion()) || Boolean.TRUE.equals(f.caughtAssertion()),
                            "no process ends with its own failed assertion" + o);
                }
                Long t = o.taskOn(o.guardThread());
                if (t != null && t == 2L) {
                    onReceiver++;
                } else if (t != null) {
                    onSender++;
                }
            }
        }
        assertTrue(onReceiver > 0 && onSender > 0, "both threads seen: receiver " + onReceiver + ", sender "
                + onSender);
    }

    /** Under {@code mp-random}, a guard error the receiver catches still fails the run as the receiver's guard fault. */
    @Test
    void mpRandom_caughtByTheReceiver_stillAGuardFault() {
        int evaluated = 0;
        for (long seed = 1; seed <= 20; seed++) {
            RandomRecorder s = new RandomRecorder(seed, "build/test-results/guard-assertion-paths/random-caught");
            s.setAssertionsAsErr(true);
            Outcome o = run("random-a-caught-" + seed, GuardAssertionPathsTest::pathACaught, s, 5);
            if (o.log().stream().noneMatch(r -> r.kind().equals("caught"))) {
                // The guard ran on a sender's thread (or not at all): the receiver caught nothing.
                continue;
            }
            assertEquals(2L, o.taskOn(o.guardThread()), "caught by r, so evaluated on r's thread" + o);
            evaluated++;
            assertTrue(o.events(JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT).isEmpty(), o.toString());
            assertTrue(String.valueOf(o.thrown()).contains("the receive guard of process"), o.toString());
            assertEquals(MpFailureKind.PROCESS, s.failureKind(), o.toString());
        }
        assertTrue(evaluated > 0, "in some seed, r caught its guard's error");
    }
}
