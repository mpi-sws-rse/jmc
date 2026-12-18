package org.mpi_sws.jmc.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.util.concurrent.JmcExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcFuture;
import org.mpi_sws.jmc.api.util.concurrent.JmcScheduledExecutorService;
import org.mpi_sws.jmc.api.util.concurrent.JmcScheduledFuture;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.runtime.LeftoverSupport.RecStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A thread object or future created in iteration 0 and used by a current thread in iteration 1 is
 * refused with {@link IllegalStateException}; nothing is posted under its old id. Iteration 0 takes
 * a run of ids first, so that the old id is not taken again in iteration 1.
 */
class LeftoverOldObjectTest {

    private static final int SPARE_IDS = 20;

    private final AtomicReference<JmcThread> old = new AtomicReference<>();
    private final AtomicReference<JmcFuture<Integer>> oldFuture = new AtomicReference<>();
    private final List<String> rec = Collections.synchronizedList(new ArrayList<>());

    /** Iteration 0: takes the spare ids, then makes the old objects (neither started nor run). */
    private void makeOldObjects() {
        for (int k = 0; k < SPARE_IDS; k++) {
            JmcRuntime.addNewTask();
        }
        old.set(new JmcThread(() -> rec.add("old body ran")));
        oldFuture.set(new JmcFuture<>(() -> 1, JmcRuntime.addNewTask()));
    }

    private Long oldId() {
        return old.get().getTaskId();
    }

    private Long oldFutureId() {
        return oldFuture.get().getTaskId();
    }

    private static boolean refused(Throwable t) {
        return t instanceof IllegalStateException
                && String.valueOf(t.getMessage()).contains("earlier iteration or check");
    }

    private static void assertRefused(Throwable t) {
        assertTrue(refused(LeftoverSupport.root(t)), "not refused: " + t);
    }

    private static void assertNoEventNaming(RecStrategy s, Long id) {
        assertTrue(s.eventsNaming(1, id).isEmpty(), "events naming the old id: " + s.eventsNaming(1, id));
    }

    private void joinOld() {
        try {
            old.get().join1();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String outcome(Future<?> f) {
        try {
            f.get();
            return "completed";
        } catch (ExecutionException e) {
            return refused(e.getCause()) ? "refused" : "failed " + e.getCause();
        } catch (Exception e) {
            return "get threw " + e;
        }
    }

    @Test
    @Timeout(120)
    void startByMainFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                old.get().start();
            }
        });
        assertRefused(result);
        assertNoEventNaming(s, oldId());
    }

    @Test
    @Timeout(120)
    void joinInAThreadBodyIsRefused() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                JmcThread cur = new JmcThread(() -> {
                    try {
                        old.get().join1();
                        rec.add("joined");
                    } catch (IllegalStateException e) {
                        rec.add(refused(e) ? "refused" : "other " + e);
                    } catch (InterruptedException e) {
                        rec.add("interrupted");
                    }
                });
                cur.start();
                try {
                    cur.join1();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        assertNull(result);
        assertEquals(List.of("refused"), new ArrayList<>(rec));
        assertNoEventNaming(s, oldId());
    }

    @Test
    @Timeout(120)
    void poolTasksUsingAnOldObjectAreRefused() {
        RecStrategy s = new RecStrategy();
        List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
                return;
            }
            JmcExecutorService p = new JmcExecutorService(1);
            Callable<Object> callable = () -> {
                joinOld();
                return null;
            };
            Runnable runnable = this::joinOld;
            outcomes.add("submit(Callable) " + outcome(p.submit(callable)));
            outcomes.add("submit(Runnable, T) " + outcome(p.submit(runnable, "r")));
            outcomes.add("submit(Runnable) " + outcome(p.submit(runnable)));
            try {
                outcomes.add("invokeAll " + outcome(p.invokeAll(List.of(callable)).get(0)));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            p.execute(runnable);
        });
        assertNull(result);
        assertEquals(List.of("submit(Callable) refused", "submit(Runnable, T) refused",
                "submit(Runnable) refused", "invokeAll refused"), new ArrayList<>(outcomes));
        assertNoEventNaming(s, oldId());
    }

    @Test
    @Timeout(120)
    void currentThreadObjectRunAsATaskPostsNothingForTheOldObject() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
                return;
            }
            JmcExecutorService p = new JmcExecutorService(1);
            p.execute(new JmcThread(this::joinOld));
        });
        assertNull(result, "result of the check");
        assertNoEventNaming(s, oldId());
    }

    @Test
    @Timeout(120)
    void futureAroundAnOldThreadObjectFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                new JmcFuture<>(old.get());
            }
        });
        assertRefused(result);
    }

    @Test
    @Timeout(120)
    void futureWithAResultAroundAnOldThreadObjectFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                new JmcFuture<>(old.get(), "r");
            }
        });
        assertRefused(result);
    }

    @Test
    @Timeout(120)
    void scheduledFutureAroundAnOldThreadObjectFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                new JmcScheduledFuture<>(old.get(), "r");
            }
        });
        assertRefused(result);
    }

    @Test
    @Timeout(120)
    void scheduledFutureWithoutAResultAroundAnOldThreadObjectFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                new JmcScheduledFuture<>(old.get());
            }
        });
        assertRefused(result);
    }

    @Test
    @Timeout(120)
    void inlineRunByMainFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                old.get().run();
            }
        });
        assertRefused(result);
        assertNoEventNaming(s, oldId());
    }

    @Test
    @Timeout(120)
    void threadAroundAnOldObjectPostsNothingForIt() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                JmcThread w = new JmcThread(old.get());
                w.start();
                try {
                    w.join1();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        assertNull(result);
        assertNoEventNaming(s, oldId());
        assertTrue(rec.isEmpty(), "records: " + rec);
    }

    @Test
    @Timeout(120)
    void scheduledOldObjectIsRefused() {
        RecStrategy s = new RecStrategy();
        List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
                return;
            }
            JmcScheduledExecutorService p = new JmcScheduledExecutorService(1);
            outcomes.add(outcome(p.schedule((Runnable) old.get(), 0L, TimeUnit.MILLISECONDS)));
        });
        assertNull(result);
        assertEquals(List.of("refused"), new ArrayList<>(outcomes));
        assertNoEventNaming(s, oldId());
    }

    @Test
    @Timeout(120)
    void runOfAnOldFutureByMainFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                oldFuture.get().run();
            }
        });
        assertRefused(result);
        assertNoEventNaming(s, oldFutureId());
    }

    @Test
    @Timeout(120)
    void oldFutureRunByAPoolIsRefused() {
        RecStrategy s = new RecStrategy();
        List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
                return;
            }
            JmcExecutorService p = new JmcExecutorService(1);
            outcomes.add(outcome(p.submit(oldFuture.get())));
            p.execute(oldFuture.get());
        });
        assertNull(result);
        assertEquals(List.of("refused"), new ArrayList<>(outcomes));
        assertNoEventNaming(s, oldFutureId());
    }

    @Test
    @Timeout(120)
    void getOfAnOldFutureByMainFailsTheCheck() {
        RecStrategy s = new RecStrategy();
        Throwable result = LeftoverSupport.runCheck(2, s, i -> {
            if (i == 0) {
                makeOldObjects();
            } else {
                try {
                    oldFuture.get().get();
                } catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException("get failed", e);
                }
            }
        });
        assertRefused(result);
        assertNoEventNaming(s, oldFutureId());
    }
}
