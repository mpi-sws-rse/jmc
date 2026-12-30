package org.mpi_sws.jmc.api.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.checkpoint.CheckpointRecorder;
import org.mpi_sws.jmc.mp.checkpoint.RunScopedRecorder;
import org.mpi_sws.jmc.runtime.RuntimeTestAccess;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * {@code MpProcess.checkpoint} on the thread of an iteration that is over (plan/ind/cav/DESIGN-A.md 2.1, steps 3 and
 * 5, and "a stale thread ends here only if the mode is on"). Derived before the implementation was read.
 *
 * <p>The first two tests use the holding run of {@link MpStaleLifecycleTest}: a process of a failed run calls
 * {@code checkpoint} in its {@code finally} while the next run is in its main body. Expected:
 * <ul>
 *   <li>next run uses checkpoints: the call throws {@link MpThread.Stale}, the package's own exit (not the runtime's
 *       {@code LeftoverThreadExit}, which a call without step 3 would meet), and the next run gets no event of it;
 *   <li>next run does not: the call returns.
 * </ul>
 * In both, the holder's thread ends and the next run completes: 3 iterations, 0 blocked. The start of the next run is
 * told nothing of the holder ({@code Hold.unknownToTheNextRun}): it would wait for it before its main begins.
 */
@Timeout(value = 180, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class CheckpointStaleTest {

    private static final String REPORT = "build/test-results/checkpoint-stale";
    private static final String DONE = "checkpoint-stale deliberate end";

    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "checkpoint-stale");
        t.setDaemon(true);
        return t;
    });

    private static Future<JmcModelCheckerReport> start(CheckpointRecorder s, int iterations, Runnable body) {
        return POOL.submit(() -> new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random")
                .strategyConstructor(c -> s).numIterations(iterations).seed(11L).reportPath(REPORT).build())
                .check(new JmcFunctionalTestTarget("checkpoint-stale", body::run)));
    }

    private static void staleCall(boolean uses, boolean returned, String threw) throws Exception {
        staleCall(new CheckpointRecorder(uses, 11L, REPORT), returned, threw);
    }

    private static void staleCall(CheckpointRecorder next, boolean returned, String threw) throws Exception {
        MpStaleLifecycleTest.Hold h = new MpStaleLifecycleTest.Hold();
        CountDownLatch go = new CountDownLatch(1);
        try {
            staleCall(h, go, next, returned, threw);
        } finally {
            // A holder or a run that goes on would make the next tests of this JVM fail too.
            h.release.countDown();
            go.countDown();
        }
    }

    private static void staleCall(MpStaleLifecycleTest.Hold h, CountDownLatch go, CheckpointRecorder next,
            boolean returned, String threw) throws Exception {
        h.unknownToTheNextRun = true;
        h.action = () -> MpProcess.checkpoint("stale");
        MpStaleLifecycleTest.holdingRunFails(h, false);
        assertTrue(h.inFinally.await(10, TimeUnit.SECONDS), "the stale holder is in its finally");
        CountDownLatch point = new CountDownLatch(1);
        Future<JmcModelCheckerReport> run = start(next, 3, () -> {
            point.countDown();
            MpStaleLifecycleTest.awaitQuietly(go);
            MpStaleLifecycleTest.pingPong();
        });
        assertTrue(point.await(10, TimeUnit.SECONDS), "the next run's main reached the point");
        h.release.countDown();
        h.thread.join(10_000L);
        final boolean alive = h.thread.isAlive();
        go.countDown();
        MpStaleLifecycleTest.Outcome o = MpStaleLifecycleTest.await(run);
        assertEquals(null, o.failure(), "the next run");
        assertEquals(List.of(false, returned, threw), List.of(alive, h.actionReturned,
                h.actionThrew == null ? "none" : h.actionThrew.getClass().getSimpleName()),
                "holder alive, call returned, call threw");
        assertEquals(List.of(3, 0), List.of(o.report().getTotalIterations(), o.report().getBlockedIterations()),
                "iterations, blocked iterations of the next run");
        assertEquals(0, next.checkpoints().size(), "checkpoint events in the next run");
    }

    @Test
    void staleCall_nextRunUsesCheckpoints_endsTheThread() throws Exception {
        staleCall(true, false, "Stale");
    }

    @Test
    void staleCall_nextRunDoesNot_returns() throws Exception {
        staleCall(false, true, "none");
    }

    /**
     * Transport only: the strategy records no refusal, so its run succeeds. DESIGN-A 2.1: the refusal (step 2) comes
     * before the stale check (step 3). A stale thread that the next run's strategy takes to be inside an evaluation
     * gets {@code HaltExecutionException}, not {@link MpThread.Stale}. Its iteration is over all the same: it ends
     * without an event, and the next run completes.
     */
    @Test
    void staleCall_insideEvaluation_isRefused() throws Exception {
        CheckpointRecorder next = new CheckpointRecorder(true, 11L, REPORT) {
            @Override
            protected boolean evaluating() {
                return true;
            }
        };
        staleCall(next, false, "HaltExecutionException");
        assertEquals(1, next.asks().size(), "questions");
    }

    /**
     * D11 of Revision 4: after tear-down the call is a no-op also for a stale thread. The holding run itself uses
     * checkpoints and has ended; no other run starts. Expected: the call returns, the thread ends, no event.
     */
    @Test
    void staleCall_afterTearDown_returns() throws Exception {
        MpStaleLifecycleTest.Hold h = new MpStaleLifecycleTest.Hold();
        h.action = () -> MpProcess.checkpoint("stale");
        CheckpointRecorder s = new RunScopedRecorder(7L, REPORT);
        MpStaleLifecycleTest.Outcome o =
                MpStaleLifecycleTest.await(start(s, 1, MpStaleLifecycleTest.holding(h, false)));
        assertTrue(String.valueOf(o.failure()).contains("deliberate failure"), "the holding run fails: " + o);
        assertTrue(h.inFinally.await(10, TimeUnit.SECONDS), "the stale holder is in its finally");
        h.release.countDown();
        h.thread.join(10_000L);
        assertEquals(List.of(false, true, "none"), List.of(h.thread.isAlive(), h.actionReturned,
                h.actionThrew == null ? "none" : h.actionThrew.getClass().getSimpleName()),
                "holder alive, call returned, call threw");
        assertEquals(0, s.checkpoints().size(), "checkpoint events");
    }

    /**
     * Step 5: the iteration ends while the event is being delivered. The strategy moves the epoch during the delivery
     * of the process's checkpoint, as the start of an iteration reset does. Expected: one event, then the call throws
     * {@link MpThread.Stale}. The strategy runs the process before main's start call returns; the stale process
     * raises no end event, so the test wakes main, which ends the run with {@link #DONE}.
     */
    @Test
    void iterationEndsDuringDelivery_endsTheThread() throws Exception {
        CheckpointRecorder s = new CheckpointRecorder(true, 11L, REPORT) {
            @Override
            protected void onCheckpoint() {
                MpThread.newEpoch();
            }

            @Override
            protected long chooseTask(List<Long> runnable) {
                return runnable.stream().mapToLong(Long::longValue).max().orElseThrow();
            }
        };
        CountDownLatch called = new CountDownLatch(1);
        String[] seen = {null};
        Thread[] process = {null};
        Future<JmcModelCheckerReport> run = start(s, 1, () -> {
            MpProcess.spawn("p", () -> {
                process[0] = Thread.currentThread();
                try {
                    MpProcess.checkpoint("in flight");
                    seen[0] = "returned";
                } catch (RuntimeException | Error e) {
                    seen[0] = e.getClass().getSimpleName();
                    throw e;
                } finally {
                    called.countDown();
                }
            });
            throw new IllegalStateException(DONE);
        });
        assertTrue(called.await(30, TimeUnit.SECONDS), "the process made its call");
        process[0].join(10_000L);
        // Main is parked only if the process ended without an end event; otherwise it goes on by itself.
        RuntimeTestAccess.wake(1L);
        MpStaleLifecycleTest.Outcome o = MpStaleLifecycleTest.await(run);
        assertEquals("Stale", seen[0], "what the call did");
        assertEquals(1, s.checkpoints().size(), "checkpoint events");
        assertTrue(String.valueOf(o.failure()).contains(DONE), "the run ended as planned: " + o);
    }
}
