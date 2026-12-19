package org.mpi_sws.jmc.mp.must;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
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
import org.mpi_sws.jmc.strategies.must.MustStrategy;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Observation: a receive guard that fails a {@code JmcAssert.check}, with assertion summarising on, evaluated (a) on
 * the receiver's own thread, (b) on a later sender's thread, (c) on the scheduler thread. Prints, per path, the
 * threads that evaluated the guard, the events the strategy saw (with the FINISH flags), and the outcome.
 */
class GuardAssertionPathsTest {

    static final CommunicationModel M = CommunicationModel.P2P;

    /** Every guard evaluation and strategy event, in order, with the thread it ran on. */
    static final List<String> LOG = Collections.synchronizedList(new ArrayList<>());

    static void guardSaw(Value v) {
        LOG.add("guard(" + v.n() + ") on " + Thread.currentThread().getName());
    }

    /** (a): r takes message 1, then its guarded receive finds message 2 already there. */
    static void pathA() {
        MpProcess.Handle r = MpProcess.spawn("r", () -> {
            Channel.recv(M);
            Channel.recv(M, m -> {
                guardSaw((Value) m);
                JmcAssert.check(false, "guard a");
                return true;
            });
        });
        MpProcess.Handle s = MpProcess.spawn("s", () -> {
            Channel.send(M, r.tid(), new Value(1));
            Channel.send(M, r.tid(), new Value(2));
        });
        r.await();
        s.await();
    }

    /**
     * (b): s0 (spawned before r) sends 1 and r takes it; s2's later send of 2 makes the guard be evaluated on 2 (the
     * revisit condition), on s2's thread.
     */
    static void pathB() {
        Tid[] rt = new Tid[1];
        MpProcess.Handle s0 = MpProcess.spawn("s0", () -> Channel.send(M, rt[0], new Value(1)));
        MpProcess.Handle r = MpProcess.spawn("r", () -> Channel.recv(M, m -> {
            guardSaw((Value) m);
            JmcAssert.check(((Value) m).n() != 2, "guard b");
            return true;
        }));
        rt[0] = r.tid();
        MpProcess.Handle s2 = MpProcess.spawn("s2", () -> Channel.send(M, r.tid(), new Value(2)));
        s0.await();
        r.await();
        s2.await();
    }

    /** (c): r parks (nothing to read); s sends; nothing runs, and the parked loop re-tests r's guard. */
    static void pathC() {
        MpProcess.Handle r = MpProcess.spawn("r", () -> Channel.recv(M, m -> {
            guardSaw((Value) m);
            JmcAssert.check(false, "guard c");
            return true;
        }));
        MpProcess.Handle s = MpProcess.spawn("s", () -> Channel.send(M, r.tid(), new Value(1)));
        r.await();
        s.await();
    }

    static String describe(JmcRuntimeEvent e) {
        String s = e.getType() + " task " + e.getTaskId() + " on " + Thread.currentThread().getName();
        if (e.getType() == JmcRuntimeEvent.Type.FINISH_EVENT
                || e.getType() == JmcRuntimeEvent.Type.MP_ASSERT_FAILED_EVENT) {
            s += " " + e.getParams();
        }
        return s;
    }

    static final class MustRecorder extends MustStrategy {
        MustRecorder(String path) {
            super(1L, path);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
            LOG.add("event " + describe(event));
            super.updateEvent(event);
        }
    }

    static final class RandomRecorder extends MpRandomSchedulingStrategy {
        RandomRecorder(String path) {
            super(1L, path);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
            LOG.add("event " + describe(event));
            super.updateEvent(event);
        }
    }

    static void observe(String label, Runnable body, boolean must) {
        LOG.clear();
        String path = "build/test-results/guard-assertion-paths/" + label;
        SchedulingStrategy s;
        if (must) {
            MustRecorder m = new MustRecorder(path);
            m.setAssertionsAsErr(true);
            s = m;
        } else {
            RandomRecorder r = new RandomRecorder(path);
            r.setAssertionsAsErr(true);
            s = r;
        }
        Throwable thrown = null;
        try {
            JmcCheckerConfiguration config = new JmcCheckerConfiguration.Builder()
                    .strategyType(must ? "must" : "mp-random")
                    .strategyConstructor(c -> s)
                    .numIterations(must ? 10000 : 5)
                    .seed(1L)
                    .reportPath(path)
                    .build();
            new JmcModelChecker(config).check(new JmcFunctionalTestTarget(label, body::run));
        } catch (Throwable t) {
            thrown = t;
        }
        StringBuilder b = new StringBuilder("=== " + label + "\n");
        synchronized (LOG) {
            for (String l : LOG) {
                b.append("  ").append(l).append('\n');
            }
        }
        b.append("  thrown: ").append(thrown).append('\n');
        if (s instanceof MustStrategy m) {
            b.append("  failureKind ").append(m.failureKind()).append(", iterations ").append(m.iterations())
                    .append('\n');
        }
        System.out.println(b);
    }

    @Test
    void observeMust() {
        observe("must-a", GuardAssertionPathsTest::pathA, true);
        observe("must-b", GuardAssertionPathsTest::pathB, true);
        observe("must-c", GuardAssertionPathsTest::pathC, true);
    }

    @Test
    void observeMpRandom() {
        observe("random-a", GuardAssertionPathsTest::pathA, false);
        observe("random-b", GuardAssertionPathsTest::pathB, false);
        observe("random-c", GuardAssertionPathsTest::pathC, false);
    }
}
