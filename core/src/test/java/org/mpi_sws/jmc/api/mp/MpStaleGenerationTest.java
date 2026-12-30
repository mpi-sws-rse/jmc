package org.mpi_sws.jmc.api.mp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.util.concurrent.JmcThread;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.RuntimeTestAccess;
import org.mpi_sws.jmc.strategies.mp.MpRandomSchedulingStrategy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A process thread of an iteration that is over, seen by the runtime's own checks: such a thread is left over (its
 * generation is older than the runtime's), so every runtime entry it makes ends it with the runtime's thread exit,
 * also when it calls the runtime directly, not through this package.
 *
 * <p>Most tests use the holding run of {@link MpStaleLifecycleTest}: a run that fails while a process, the holder, is
 * parked; the holder's {@code finally} runs an action, under the test's control, after the next run has started.
 * The next run here uses a recording strategy, so that every event the holder's thread posts to it is seen.
 */
class MpStaleGenerationTest {

    private static final String REPORT_PATH = "build/test-results/mp-stale-generation";
    private static final CommunicationModel M = CommunicationModel.ASYN;
    private static final long BOUND_S = 10L;
    private static final String FAILURE = "stale-generation deliberate failure";

    private static final java.util.concurrent.ExecutorService POOL =
            java.util.concurrent.Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "stale-generation-check");
                t.setDaemon(true);
                return t;
            });

    record Ready(int v) implements MpMessage {}

    record Never(int v) implements MpMessage {}

    /** The mp-random strategy, recording the thread of every event posted to it. */
    static final class Recorder extends MpRandomSchedulingStrategy {
        final List<Thread> threads = Collections.synchronizedList(new ArrayList<>());
        final List<JmcRuntimeEvent.Type> types = Collections.synchronizedList(new ArrayList<>());
        /** Runs at the start of every iteration reset, before the strategy's own reset; may be null. */
        volatile Runnable beforeReset;

        Recorder(long seed, String path) {
            super(seed, path);
        }

        @Override
        public void updateEvent(JmcRuntimeEvent event) throws HaltTaskException, HaltExecutionException {
            threads.add(Thread.currentThread());
            types.add(event.getType());
            super.updateEvent(event);
        }

        @Override
        public void resetIteration(int iteration) {
            Runnable hook = beforeReset;
            if (hook != null) {
                hook.run();
            }
            super.resetIteration(iteration);
        }

        List<JmcRuntimeEvent.Type> postedBy(Thread t) {
            List<JmcRuntimeEvent.Type> out = new ArrayList<>();
            synchronized (threads) {
                for (int i = 0; i < threads.size(); i++) {
                    if (threads.get(i) == t) {
                        out.add(types.get(i));
                    }
                }
            }
            return out;
        }
    }

    static Future<JmcModelCheckerReport> start(String name, int iterations, Recorder s, Runnable body) {
        return POOL.submit(() -> new JmcModelChecker(new JmcCheckerConfiguration.Builder()
                .strategyConstructor(c -> s).numIterations(iterations).reportPath(REPORT_PATH).build())
                .check(new JmcFunctionalTestTarget(name, body::run)));
    }

    static String outcome(Future<JmcModelCheckerReport> f) {
        try {
            JmcModelCheckerReport r = f.get(60, TimeUnit.SECONDS);
            return "total " + r.getTotalIterations() + " blocked " + r.getBlockedIterations();
        } catch (TimeoutException e) {
            return "TIMEOUT";
        } catch (ExecutionException e) {
            return "failed: " + MpStaleLifecycleTest.chain(e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    static String name(Throwable t) {
        return t == null ? null : t.getClass().getSimpleName();
    }

    /**
     * Runs the holding run, then a recorded next run (a round trip, 3 iterations); the holder's {@code finally} runs
     * {@code h.action} once the next run's main has started. Returns what was seen, and the holder's process in
     * {@code self}.
     */
    static List<String> staleActionRecorded(MpStaleLifecycleTest.Hold h, AtomicReference<MpThread> self)
            throws Exception {
        Runnable action = h.action;
        h.action = () -> {
            self.set(MpThread.current());
            action.run();
        };
        h.unknownToTheNextRun = true;
        MpStaleLifecycleTest.holdingRunFails(h, false);
        assertTrue(h.inFinally.await(BOUND_S, TimeUnit.SECONDS), "the stale holder is in its finally");
        Recorder next = new Recorder(11L, REPORT_PATH + "/next");
        CountDownLatch point = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        Future<JmcModelCheckerReport> run2 = start("stale-generation-next", 3, next, () -> {
            point.countDown();
            MpStaleLifecycleTest.awaitQuietly(go);
            MpStaleLifecycleTest.pingPong();
        });
        List<String> seen = new ArrayList<>();
        seen.add("next run's main reached the point: " + point.await(BOUND_S, TimeUnit.SECONDS));
        h.release.countDown();
        h.thread.join(BOUND_S * 1000L);
        seen.add("holder alive: " + h.thread.isAlive());
        seen.add("action returned: " + h.actionReturned);
        seen.add("action threw: " + name(h.actionThrew));
        go.countDown();
        seen.add("next run: " + outcome(run2));
        seen.add("events of the holder's thread in the next run: " + next.postedBy(h.thread));
        MpThread p = self.get();
        seen.add("holder's failure: " + (p == null ? "no process" : name(p.failure())));
        return seen;
    }

    static final List<String> EXITS = List.of("next run's main reached the point: true", "holder alive: false",
            "action returned: false", "action threw: LeftoverThreadExit", "next run: total 3 blocked 0",
            "events of the holder's thread in the next run: []", "holder's failure: null");

    /**
     * Test 1: a stale process calls the runtime directly ({@code JmcRuntime.yield()}, which pauses the current task
     * and wakes the scheduler). Derived: the call ends the thread with the runtime's exit before it pauses anything,
     * the next run sees no event from it and completes. Mutant: the process does not carry its generation.
     */
    @Test
    void test1_staleProcess_directRuntimeCall_exits() throws Exception {
        assumeTrue(!MpThread.virtualThreads(), "platform-thread variant; test2 is the virtual-thread one");
        MpStaleLifecycleTest.Hold h = new MpStaleLifecycleTest.Hold();
        h.action = JmcRuntime::yield;
        List<String> seen = staleActionRecorded(h, new AtomicReference<>());
        System.out.println("STALE-GEN test1 " + seen);
        assertEquals(EXITS, seen);
    }

    /**
     * Test 2: test 1 with process bodies on virtual threads (run by {@code testVirtualThreads} on JDK 21). The thread
     * that runs the process is not the process object. Mutant: the leftover test reads only the thread's class.
     */
    @Test
    void test2_staleProcess_directRuntimeCall_exits_virtualThreads() throws Exception {
        assumeTrue(MpThread.virtualThreads(), "virtual-thread variant: needs -Djmc.mp.virtualThreads=true on JDK 21"
                + " (task testVirtualThreads)");
        MpStaleLifecycleTest.Hold h = new MpStaleLifecycleTest.Hold();
        h.action = JmcRuntime::yield;
        List<String> seen = staleActionRecorded(h, new AtomicReference<>());
        System.out.println("STALE-GEN test2 " + seen);
        assertEquals(EXITS, seen);
    }

    /**
     * Test 4: a stale process calls a JMC API that is not this package's: it constructs a {@code JmcThread}, whose
     * constructor takes a task id. Derived: the runtime's exit ends the thread, and the harness ends it silently: no
     * failure recorded, no event. Mutant: the harness treats the runtime's exit as a failure of the body.
     */
    @Test
    void test4_staleProcess_jmcThreadApi_harnessSilent() throws Exception {
        MpStaleLifecycleTest.Hold h = new MpStaleLifecycleTest.Hold();
        h.action = () -> new JmcThread(() -> {});
        List<String> seen = staleActionRecorded(h, new AtomicReference<>());
        System.out.println("STALE-GEN test4 " + seen);
        assertEquals(EXITS, seen);
    }

    // ------------------------------------------------------------------ test 3: a direct run() inside a process

    record Ping(Tid from) implements MpMessage {}

    /**
     * Test 3: a process runs another process object directly ({@code run()}, not {@code start()}): one created in an
     * earlier iteration, whose harness returns at once. Afterwards the outer process goes on in its own iteration
     * (it sends and parks), and once that iteration is over its direct runtime call ends it. Derived: the holding
     * iteration fails with the deliberate failure; the holder's action ends with the runtime's exit. Mutant: the
     * carried generation is not restored after the inner {@code run()} (the outer process then carries the inner
     * one's, older, and is ended inside its own iteration).
     */
    @Test
    void test3_directRunInsideProcess_restoresCarriedGeneration() throws Exception {
        AtomicReference<MpThread> stash = new AtomicReference<>();
        AtomicInteger invocation = new AtomicInteger();
        MpStaleLifecycleTest.Hold h = new MpStaleLifecycleTest.Hold();
        AtomicReference<String> afterInner = new AtomicReference<>();
        h.action = JmcRuntime::yield;
        Recorder holding = new Recorder(7L, REPORT_PATH + "/holding3");
        Future<JmcModelCheckerReport> run1 = start("stale-generation-direct-run", 2, holding, () -> {
            if (invocation.getAndIncrement() == 0) {
                MpProcess.spawn("stash", () -> stash.set(MpThread.current())).await();
                return;
            }
            final Tid main = MpProcess.self();
            MpProcess.spawn("holder", () -> {
                h.thread = Thread.currentThread();
                MpThread me = MpThread.current();
                stash.get().run();
                afterInner.set("current is the holder: " + (MpThread.current() == me));
                try {
                    Channel.send(M, main, new Ready(0));
                    Channel.recv(M, Never.class);
                } finally {
                    h.inFinally.countDown();
                    MpStaleLifecycleTest.awaitQuietly(h.release);
                    try {
                        h.action.run();
                        h.actionReturned = true;
                    } catch (RuntimeException | Error e) {
                        h.actionThrew = e;
                        throw e;
                    }
                }
            });
            Channel.recv(M, Ready.class);
            MpProcess.spawn("failer", () -> {
                throw new IllegalStateException(FAILURE);
            }).await();
        });
        List<String> seen = new ArrayList<>();
        String o1 = outcome(run1);
        seen.add("holding run failed deliberately: " + o1.contains(FAILURE));
        seen.add(String.valueOf(afterInner.get()));
        boolean inFinally = h.inFinally.await(BOUND_S, TimeUnit.SECONDS);
        seen.add("holder reached its finally: " + inFinally);
        h.release.countDown();
        if (h.thread != null) {
            h.thread.join(BOUND_S * 1000L);
            seen.add("holder alive: " + h.thread.isAlive());
        }
        seen.add("action threw: " + name(h.actionThrew));
        System.out.println("STALE-GEN test3 " + seen + " holding run: " + o1);
        assertEquals(List.of("holding run failed deliberately: true", "current is the holder: true",
                "holder reached its finally: true", "holder alive: false", "action threw: LeftoverThreadExit"), seen);
    }

    // ------------------------------------------------------------------ point 1: the window before the epoch moves

    /**
     * The window between the runtime's generation moving on and the strategy's epoch moving on (both at the start of
     * the iteration reset, the generation first). A test hook at the start of the strategy's reset wakes the parked
     * holder off its turn and waits until its thread has ended. The holder's body catches whatever its receive
     * throws and returns. Derived: the holder posts no event after the wake (no {@code FINISH_EVENT} into an
     * iteration that is over), its thread ends without an uncaught throwable, and no failure is recorded. Mutant:
     * the harness tests only the epoch before it raises the end of the process, together with no catch of the exit
     * in {@code run()}: either one alone still ends the thread silently here (the end event's runtime call throws the
     * exit, which {@code run()} catches; or it is not reached), so only both together are caught.
     */
    @Test
    void window_generationMovedEpochNot_caughtExitRaisesNoFinish() throws Exception {
        Recorder holding = new Recorder(7L, REPORT_PATH + "/window");
        AtomicReference<MpThread> holder = new AtomicReference<>();
        AtomicReference<Thread> holderThread = new AtomicReference<>();
        AtomicReference<Throwable> caught = new AtomicReference<>();
        AtomicReference<Throwable> uncaught = new AtomicReference<>();
        AtomicInteger eventsBeforeWake = new AtomicInteger(-1);
        List<String> hookSeen = Collections.synchronizedList(new ArrayList<>());
        holding.beforeReset = () -> {
            MpThread p = holder.get();
            Thread t = holderThread.get();
            if (p == null || t == null || eventsBeforeWake.get() >= 0) {
                return;
            }
            eventsBeforeWake.set(holding.postedBy(t).size());
            hookSeen.add("woken: " + RuntimeTestAccess.wake(p.getTaskId()));
            try {
                t.join(BOUND_S * 1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            hookSeen.add("holder ended in the window: " + !t.isAlive());
        };
        Future<JmcModelCheckerReport> run = start("stale-generation-window", 1, holding, () -> {
            final Tid main = MpProcess.self();
            MpProcess.spawn("holder", () -> {
                holder.set(MpThread.current());
                Thread.currentThread().setUncaughtExceptionHandler((th, e) -> uncaught.set(e));
                holderThread.set(Thread.currentThread());
                try {
                    Channel.send(M, main, new Ready(0));
                    Channel.recv(M, Never.class);
                } catch (Throwable e) {
                    caught.set(e);
                }
            });
            Channel.recv(M, Ready.class);
            MpProcess.spawn("failer", () -> {
                throw new IllegalStateException(FAILURE);
            }).await();
        });
        String o = outcome(run);
        List<String> seen = new ArrayList<>(hookSeen);
        Thread t = holderThread.get();
        List<JmcRuntimeEvent.Type> all = t == null ? List.of() : holding.postedBy(t);
        int before = Math.max(0, eventsBeforeWake.get());
        seen.add("events of the holder after the wake: " + all.subList(Math.min(before, all.size()), all.size()));
        seen.add("holder caught: " + name(caught.get()));
        seen.add("uncaught on the holder's thread: " + name(uncaught.get()));
        MpThread p = holder.get();
        seen.add("holder's failure: " + (p == null ? "no process" : name(p.failure())));
        System.out.println("STALE-GEN window " + seen + " run: " + o);
        assertTrue(o.contains(FAILURE), "the run fails deliberately: " + o);
        assertEquals(List.of("woken: true", "holder ended in the window: true",
                "events of the holder after the wake: []", "holder caught: LeftoverThreadExit",
                "uncaught on the holder's thread: null", "holder's failure: null"), seen);
    }

    // ------------------------------------------------------------------ C: exitIfStale on either counter

    /**
     * C: in the window of the test above, the woken holder catches the exit and then constructs a daemon process. The
     * construction's own check ({@code exitIfStale}) runs before it counts the daemon and before any runtime call.
     * Derived: the construction ends with {@code Stale} and the daemon count is unchanged. Mutant: {@code
     * exitIfStale} tests the epoch only (the runtime's exit then comes later, from the task id, after the count).
     */
    @Test
    void c_window_constructionStopsBeforeItCounts() throws Exception {
        Recorder holding = new Recorder(7L, REPORT_PATH + "/c-window");
        AtomicReference<MpThread> holder = new AtomicReference<>();
        AtomicReference<Thread> holderThread = new AtomicReference<>();
        AtomicReference<Throwable> construction = new AtomicReference<>();
        AtomicInteger countChange = new AtomicInteger(-1);
        AtomicInteger done = new AtomicInteger();
        holding.beforeReset = () -> {
            MpThread p = holder.get();
            Thread t = holderThread.get();
            if (p == null || t == null || done.getAndIncrement() > 0) {
                return;
            }
            RuntimeTestAccess.wake(p.getTaskId());
            try {
                t.join(BOUND_S * 1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        Future<JmcModelCheckerReport> run = start("stale-generation-c", 1, holding, () -> {
            final Tid main = MpProcess.self();
            MpProcess.spawn("holder", () -> {
                holder.set(MpThread.current());
                holderThread.set(Thread.currentThread());
                try {
                    Channel.send(M, main, new Ready(0));
                    Channel.recv(M, Never.class);
                } catch (Throwable e) {
                    int before = MpThread.daemonsCreated();
                    try {
                        new MpThread(() -> {}, true);
                    } catch (Throwable c) {
                        construction.set(c);
                    }
                    countChange.set(MpThread.daemonsCreated() - before);
                }
            });
            Channel.recv(M, Ready.class);
            MpProcess.spawn("failer", () -> {
                throw new IllegalStateException(FAILURE);
            }).await();
        });
        String o = outcome(run);
        List<String> seen = List.of("construction threw: " + name(construction.get()),
                "daemon count change: " + countChange.get());
        System.out.println("STALE-GEN c " + seen + " run: " + o);
        assertTrue(o.contains(FAILURE), "the run fails deliberately: " + o);
        assertEquals(List.of("construction threw: Stale", "daemon count change: 0"), seen);
    }

    // ------------------------------------------------------------------ point 3: only the tear-down moves on

    /**
     * Point 3: a replay whose run fails skips the iteration reset, so only the tear-down moves the runtime's
     * generation; the strategy's epoch stays. A process parked at the tear-down is woken by the task manager's reset.
     * Derived: its receive ends with the runtime's exit, it posts nothing after the wake, and its thread ends without
     * an uncaught throwable. Mutant: the process's checks test the epoch only and it carries no generation.
     */
    @Test
    void point3_replayTearDownOnly_processExits() throws Exception {
        Recorder s = new Recorder(7L, REPORT_PATH + "/replay");
        AtomicReference<Thread> holderThread = new AtomicReference<>();
        AtomicReference<Throwable> caught = new AtomicReference<>();
        AtomicReference<Throwable> uncaught = new AtomicReference<>();
        AtomicInteger atWake = new AtomicInteger(-1);
        CountDownLatch ended = new CountDownLatch(1);
        Runnable body = () -> {
            final Tid main = MpProcess.self();
            MpProcess.spawn("holder", () -> {
                holderThread.set(Thread.currentThread());
                Thread.currentThread().setUncaughtExceptionHandler((th, e) -> {
                    uncaught.set(e);
                });
                try {
                    Channel.send(M, main, new Ready(0));
                    Channel.recv(M, Never.class);
                } catch (Throwable e) {
                    caught.set(e);
                } finally {
                    atWake.set(s.postedBy(Thread.currentThread()).size());
                    ended.countDown();
                }
            });
            Channel.recv(M, Ready.class);
            MpProcess.spawn("failer", () -> {
                throw new IllegalStateException(FAILURE);
            }).await();
        };
        Future<?> replay = POOL.submit(() -> {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> s).numIterations(1)
                    .reportPath(REPORT_PATH + "/replay").build())
                    .replay(new JmcFunctionalTestTarget("stale-generation-replay", body::run));
            return null;
        });
        String o;
        try {
            replay.get(60, TimeUnit.SECONDS);
            o = "returned";
        } catch (ExecutionException e) {
            o = "failed: " + MpStaleLifecycleTest.chain(e.getCause());
        } catch (TimeoutException e) {
            o = "TIMEOUT";
        }
        List<String> seen = new ArrayList<>();
        seen.add("holder left its receive: " + ended.await(BOUND_S, TimeUnit.SECONDS));
        Thread t = holderThread.get();
        if (t != null) {
            t.join(BOUND_S * 1000L);
            seen.add("holder alive: " + t.isAlive());
            List<JmcRuntimeEvent.Type> all = s.postedBy(t);
            int w = Math.max(0, atWake.get());
            seen.add("events of the holder after the wake: " + all.subList(Math.min(w, all.size()), all.size()));
        }
        seen.add("holder caught: " + name(caught.get()));
        seen.add("uncaught on the holder's thread: " + name(uncaught.get()));
        System.out.println("STALE-GEN point3 " + seen + " replay: " + o);
        assertEquals(List.of("holder left its receive: true", "holder alive: false",
                "events of the holder after the wake: []", "holder caught: LeftoverThreadExit",
                "uncaught on the holder's thread: null"), seen);
    }

    /**
     * Point 3, a process object: a pending process (made by {@code MpProcess.create}, not started) in a replay whose
     * run fails is of an earlier generation, though the epoch has not moved. A later check's main starts it. Derived:
     * the start is refused as of an earlier execution, so the later run fails with that message (it does not hang on
     * a harness that ends at once, and the process does not run under the old task id). Mutant: the pending process's
     * check tests the epoch only, together with no check of the process object in {@code MpThread.start()}: either
     * check alone refuses the start with the same message, so only both removed are caught.
     */
    @Test
    void point3_pendingFromFailedReplay_refusedInTheNextCheck() throws Exception {
        AtomicReference<MpProcess.Pending> pending = new AtomicReference<>();
        Recorder s = new Recorder(7L, REPORT_PATH + "/replay-pending");
        Future<?> replay = POOL.submit(() -> {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> s).numIterations(1)
                    .reportPath(REPORT_PATH + "/replay-pending").build())
                    .replay(new JmcFunctionalTestTarget("stale-generation-replay-pending", () -> {
                        pending.set(MpProcess.create("late"));
                        MpProcess.spawn("failer", () -> {
                            throw new IllegalStateException(FAILURE);
                        }).await();
                    }));
            return null;
        });
        replay.get(60, TimeUnit.SECONDS);
        Recorder next = new Recorder(11L, REPORT_PATH + "/after-replay");
        String o = outcome(start("stale-generation-after-replay", 1, next, () -> pending.get().start(() -> {})));
        System.out.println("STALE-GEN point3-pending pending made: " + (pending.get() != null) + " next run: " + o);
        assertTrue(pending.get() != null, "the replay made the pending process");
        assertTrue(o.contains("belongs to an earlier execution"), "the start must be refused: " + o);
    }

    /**
     * Point 3, a process object's identifier: as above, but the later check's main asks the pending process for its
     * {@code tid()} instead of starting it. Derived: the call is refused as of an earlier execution (the id is a task
     * id of the failed replay, not one of this run). Mutant: the pending process's check tests the epoch only; no
     * other check guards {@code tid()}, so the call returns an id and the run passes.
     */
    @Test
    void point3_pendingTidFromFailedReplay_refusedInTheNextCheck() throws Exception {
        AtomicReference<MpProcess.Pending> pending = new AtomicReference<>();
        Recorder s = new Recorder(7L, REPORT_PATH + "/replay-pending-tid");
        Future<?> replay = POOL.submit(() -> {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> s).numIterations(1)
                    .reportPath(REPORT_PATH + "/replay-pending-tid").build())
                    .replay(new JmcFunctionalTestTarget("stale-generation-replay-pending-tid", () -> {
                        pending.set(MpProcess.create("late"));
                        MpProcess.spawn("failer", () -> {
                            throw new IllegalStateException(FAILURE);
                        }).await();
                    }));
            return null;
        });
        replay.get(60, TimeUnit.SECONDS);
        Recorder next = new Recorder(11L, REPORT_PATH + "/after-replay-tid");
        String o = outcome(start("stale-generation-after-replay-tid", 1, next, () -> pending.get().tid()));
        System.out.println("STALE-GEN point3-pending-tid pending made: " + (pending.get() != null) + " next run: " + o);
        assertTrue(pending.get() != null, "the replay made the pending process");
        assertTrue(o.contains("belongs to an earlier execution"), "the id must be refused: " + o);
    }

    /**
     * Point 3, the public start: as above, with a process object made by {@code new MpThread(body, role)} in the
     * failed replay and started by the next check's main through {@code MpThread.start()}. Derived: the start is
     * refused as of an earlier execution. Mutant: {@code start()} does not check the process object itself (the
     * starter then waits for ever on a harness that ends at once).
     */
    @Test
    void point3_unstartedThreadFromFailedReplay_refusedInTheNextCheck() throws Exception {
        AtomicReference<MpThread> old = new AtomicReference<>();
        Recorder s = new Recorder(7L, REPORT_PATH + "/replay-thread");
        Future<?> replay = POOL.submit(() -> {
            new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyConstructor(c -> s).numIterations(1)
                    .reportPath(REPORT_PATH + "/replay-thread").build())
                    .replay(new JmcFunctionalTestTarget("stale-generation-replay-thread", () -> {
                        old.set(new MpThread(() -> {}, "late"));
                        MpProcess.spawn("failer", () -> {
                            throw new IllegalStateException(FAILURE);
                        }).await();
                    }));
            return null;
        });
        replay.get(60, TimeUnit.SECONDS);
        Recorder next = new Recorder(11L, REPORT_PATH + "/after-replay-thread");
        String o = outcome(start("stale-generation-after-replay-thread", 1, next, () -> old.get().start()));
        System.out.println("STALE-GEN point3-thread made: " + (old.get() != null) + " next run: " + o);
        assertTrue(old.get() != null, "the replay made the process object");
        assertTrue(o.contains("belongs to an earlier execution"), "the start must be refused: " + o);
    }
}
