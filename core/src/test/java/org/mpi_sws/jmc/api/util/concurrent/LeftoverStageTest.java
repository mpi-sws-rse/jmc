package org.mpi_sws.jmc.api.util.concurrent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.LeftoverSupport;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Stages of {@link JmcCompletableFuture} and the older-object rule: a stage run by a leftover pool
 * task keeps no exit (it stays incomplete); a stage that uses a thread object of an earlier
 * iteration is completed with the refusal.
 */
class LeftoverStageTest {

    private final AtomicReference<JmcExecutorService> pool = new AtomicReference<>();

    private void shutdownPool() {
        JmcExecutorService p = pool.get();
        if (p != null) {
            p.shutdown();
        }
    }

    /** Runs one iteration in which a stage made by {@code make} is parked at main's end. */
    private CompletableFuture<?> parkedStage(Function<RecStrategy, CompletableFuture<?>> make) {
        RecStrategy s = RecStrategy.withoutExecutors();
        AtomicReference<CompletableFuture<?>> stage = new AtomicReference<>();
        assertNull(LeftoverSupport.runCheck(1, s, i -> {
            pool.set(new JmcExecutorService(1));
            stage.set(make.apply(s));
        }));
        long deadline = System.currentTimeMillis() + 2_000L;
        while (!stage.get().isDone() && System.currentTimeMillis() < deadline) {
            Thread.onSpinWait();
        }
        return stage.get();
    }

    @Test
    @Timeout(120)
    void supplyStageOfALeftoverTaskStaysIncomplete() {
        try {
            CompletableFuture<?> d = parkedStage(s -> JmcCompletableFuture.asyncSupplyStage(pool.get(), () -> {
                s.preferMain = true;
                LeftoverSupport.parkedRead();
                return 1;
            }));
            assertFalse(d.isDone(), "the stage was completed: " + d);
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void runStageOfALeftoverTaskStaysIncomplete() {
        try {
            CompletableFuture<?> d = parkedStage(s -> JmcCompletableFuture.asyncRunStage(pool.get(), () -> {
                s.preferMain = true;
                LeftoverSupport.parkedRead();
            }));
            assertFalse(d.isDone(), "the stage was completed: " + d);
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void asyncRunnableOfALeftoverTaskLeavesItsFutureIncomplete() {
        try {
            CompletableFuture<?> d = parkedStage(s -> {
                JmcCompletableFuture<Integer> f = new JmcCompletableFuture<>();
                pool.get().submit(new JmcCompletableFuture.JmcAsyncRunnable<>(() -> {
                    s.preferMain = true;
                    LeftoverSupport.parkedRead();
                    return 1;
                }, f));
                return f;
            });
            assertFalse(d.isDone(), "the future was completed: " + d);
        } finally {
            shutdownPool();
        }
    }

    @Test
    @Timeout(120)
    void stageUsingAnOldThreadObjectIsCompletedWithTheRefusal() {
        RecStrategy s = new RecStrategy();
        AtomicReference<JmcThread> old = new AtomicReference<>();
        AtomicReference<String> outcome = new AtomicReference<>("none");
        assertNull(LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                for (int k = 0; k < 20; k++) {
                    JmcRuntime.addNewTask();
                }
                old.set(new JmcThread(() -> {}));
                return;
            }
            CompletableFuture<Integer> d = JmcCompletableFuture.asyncSupplyStage(new JmcExecutorService(1), () -> {
                try {
                    old.get().join1();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                return 1;
            });
            for (int k = 0; k < 1000 && !d.isDone(); k++) {
                LeftoverSupport.parkedRead();
            }
            try {
                d.get();
                outcome.set("completed");
            } catch (ExecutionException e) {
                outcome.set(e.getCause() instanceof IllegalStateException
                        && String.valueOf(e.getCause().getMessage()).contains("earlier iteration or check")
                        ? "refused" : "failed " + e.getCause());
            } catch (InterruptedException e) {
                outcome.set("interrupted");
            }
        }));
        assertEquals("refused", outcome.get());
        assertTrue(s.eventsNaming(1, old.get().getTaskId()).isEmpty(),
                "events naming the old id: " + s.eventsNaming(1, old.get().getTaskId()));
    }
}
