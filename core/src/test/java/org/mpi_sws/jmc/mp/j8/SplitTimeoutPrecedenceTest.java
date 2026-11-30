package org.mpi_sws.jmc.mp.j8;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.mp.fixtures.apps.A3Lock;
import org.mpi_sws.jmc.strategies.must.split.SplitCoordinator;

/**
 * A fail marker published before the coordinator sees its deadline pass ends the run as that failure, not as a
 * timeout: a failed run exports nothing, a timed-out one exports its committed items, so the order of the two checks
 * decides whether a failure's partial results are exported.
 *
 * <p>Set-up: {@code A3Lock:fifo,3,1}, {@code --k 1}, two workers, five items, a 20 s timeout. The faults: {@code
 * hang:0:0} (the worker that takes item 0 sleeps), {@code delay:3:0} (item 3 starts 2 s late, so that polls run
 * while it is assigned and not yet failed: it has 4 iterations, which end within one poll) and {@code fail:3:0}
 * (item 3 throws, a non-retryable fail marker {@code fail-3.0.json}). The liveness seam, called inside the coordinator's poll, holds the first call made after
 * item 3 was handed out ({@code assigned/3.0.json}) until that marker exists and then until 21 s after its own first
 * call: the deadline (set before the first poll, 20 s) has then passed and the marker is present at the same next
 * poll. The seam reports every worker alive, so no death branch looks at
 * the marker first; the abort kills the workers.
 *
 * <p>Expected: the failure is the marker's ("fail marker fail-3.0.json: … injected semantic failure in item 3"),
 * {@code timedOut} is false; checking the deadline first would report "timed out with … items committed" instead.
 */
class SplitTimeoutPrecedenceTest {

    @Test
    void failMarkerAndPassedDeadlineAtOnePoll_reportTheFailure_notATimeout() throws Exception {
        Path dir = Files.createTempDirectory("split-precedence");
        String tag = "precedence-" + System.nanoTime();
        AtomicBoolean held = new AtomicBoolean(false);
        AtomicBoolean markerSeen = new AtomicBoolean(false);
        AtomicLong firstCall = new AtomicLong(0);
        Predicate<Process> liveness = p -> {
            firstCall.compareAndSet(0, System.currentTimeMillis());
            // Hold once item 3 has been handed out (so its worker runs on while the coordinator waits here): until
            // its fail marker exists, then until the deadline has passed.
            if (Files.exists(dir.resolve("assigned").resolve("3.0.json")) && held.compareAndSet(false, true)) {
                try {
                    long until = System.currentTimeMillis() + 120_000L;
                    while (!Files.exists(dir.resolve("fail-3.0.json")) && System.currentTimeMillis() < until) {
                        Thread.sleep(50);
                    }
                    markerSeen.set(Files.exists(dir.resolve("fail-3.0.json")));
                    long wake = firstCall.get() + 21_000L;
                    while (System.currentTimeMillis() < wake) {
                        Thread.sleep(Math.max(1, wake - System.currentTimeMillis()));
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            // Every worker is reported alive, so that no process death leads the poll into the marker check of the
            // death path: the next top-of-loop check alone decides between the marker and the deadline.
            return true;
        };
        SplitCoordinator.Result r;
        try {
            A3Lock a3 = J8Round06Test.a3();
            r = SplitCoordinator.run(new SplitCoordinator.Config(J8Round06Test.A3 + "|p2p", a3,
                    a3.rolesInSpawnOrder(), a3.visibleRoles(), 1, 2, 20, dir, (x, id) -> {
                        List<String> c = J8Round06Test.realWorker(x, id, J8Round06Test.A3, tag);
                        List<String> out = new ArrayList<>(c.subList(0, 1));
                        out.add("-Djmc.split.fault=hang:0:0,delay:3:0,fail:3:0");
                        out.addAll(c.subList(1, c.size()));
                        return out;
                    }, false, liveness));
        } finally {
            ProcessHandle.allProcesses().forEach(p -> p.info().commandLine().ifPresent(c -> {
                if (c.contains("-Dj8.tag=" + tag) && p.isAlive()) {
                    p.destroyForcibly();
                }
            }));
        }
        assertTrue(held.get(), "the liveness seam never saw item 3 handed out");
        assertTrue(markerSeen.get(), "item 3's fail marker did not appear within 120 s");
        assertNotNull(r.failure(), "the run did not fail");
        assertFalse(r.timedOut(), "reported as a timeout: " + r.failure());
        assertTrue(r.failure().startsWith("fail marker fail-3.0.json: "), r.failure());
        assertTrue(r.failure().contains("injected semantic failure in item 3"), r.failure());
    }
}
