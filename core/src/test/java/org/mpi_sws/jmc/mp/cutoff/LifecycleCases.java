package org.mpi_sws.jmc.mp.cutoff;

import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.refused;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.safe;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.unknown;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.unsafe;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.BAD;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.hold;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.obs;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.sleep;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.M;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.goodCalls;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.one;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.proc;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.LifecycleAccess;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.OneCheck;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.ForgedExit;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.Mode;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Limits;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Result;
import org.mpi_sws.jmc.mp.cutoff.VerdictCases.Msg;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Programs and expected results of the lifecycle (DESIGN-A.md 4.2, 4.3 and 6, commit 4), derived by hand from the
 * design before the implementation was read. The conventions are those of {@link VerdictCases}. All cases, also those
 * of {@link VerdictCases}, are found by name with {@link #byName}.
 *
 * <pre>
 * HISTORY  The three counterexamples.
 *   A  a stuck process under a handler for RuntimeException, or Throwable, around its loop. Nothing is thrown into
 *      it during the iteration, so the handler is not reached before the reset: SAFE (4.3: blocked gives no verdict).
 *      A handler for Throwable inside the loop: after the reset the loop spins for ever: UNKNOWN(CLEANUP), section 9.
 *   B  a finally block that throws an AssertionError after the stop of a stuck process: it runs after the end of the
 *      iteration was decided, so it is a leftover: SAFE. In the initialiser the stop is the refused await:
 *      UNKNOWN, never UNSAFE.
 *      A thread that finds itself left over between that decision and the reset ends silently as well: SAFE.
 *   C  a finally block that loops for ever: the threads are joined under one deadline: UNKNOWN(CLEANUP) within
 *      2 x drainMillis, with one iteration and with three; the JVM ends although the thread still loops.
 * INIT     init creates and starts, nothing else. Await (also a second one after a swallowed refusal), send, receive,
 *          choice, assume(false), daemon, a process not started: UNKNOWN, at once. The second await throws too,
 *          and so does an await after a refusal that was only latched, by a call that returned (a daemon created).
 *          Every throwable of init is UNKNOWN(INIT_FAILED), also the signals of the engine: HaltTaskException must not
 *          count as the end of an iteration and HaltCheckerException.ok() not as the end of the check.
 *          No creation at all, a choice with one option, a checkpoint: SAFE.
 *          No body statement runs before init has returned; none at all if init fails.
 * DRAIN    clean-up shorter than drainMillis: SAFE. Five processes that clean up for 0.6 x drainMillis each, one after
 *          the other: one common deadline, so UNKNOWN(CLEANUP); at the same time: SAFE. "staggered": all begin at the
 *          reset, and the i-th created one needs i x 0.6 x drainMillis; again UNKNOWN(CLEANUP), but a wait with a
 *          deadline of its own for each thread, in the order of creation, would never last longer than 0.6 x
 *          drainMillis. The thread that made the last scheduling step, that of the process that ended last, belongs
 *          to the final drain: if it does not end, UNKNOWN(CLEANUP), and the certificate misses the threads and nothing
 *          else.
 * TIME     a loop in init or in a body: UNKNOWN(TIME), not before the limit of the phase, not after the bound of 4.2.
 * ONCE     one run per JVM: a second one, a concurrent one, one from inside the program, one after an ordinary check
 *          that reached the runtime: IllegalStateException; the first result is unchanged. A call during the run is a
 *          limit of it: UNKNOWN(REFUSED) in place of SAFE. Inside a process an exception that is not caught is an
 *          undeclared failure.
 * MANY     1,000 iterations of a program with two processes: SAFE, all process threads ended.
 * EVENTS   The checker ends an execution after 100,000 events, or the number in jmc.maxEvents. This limit is not one of
 *          DESIGN-A, whose only one is the budget of the cutoff engine: the verdict is that without it.
 * </pre>
 *
 * <p>For every SAFE case the parent also requires that no noted process thread is alive, that the certificate misses
 * nothing (4.2), and that each iteration is counted, as complete, or as blocked in the cases marked {@code stuck}:
 * those in which a process waits for ever (4.3; no creation at all: complete, section 6).
 */
final class LifecycleCases {

    /** Drain limit of 2 s, all other limits long. */
    private static final Limits DRAIN = new Limits(30_000, 30_000, 2_000);
    /** Iteration limit of 2 s. */
    private static final Limits ITERATION = new Limits(30_000, 2_000, 1_000);

    private LifecycleCases() {}

    static LifecycleCase byName(String name) {
        return all().stream().filter(c -> c.name.equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no case " + name));
    }

    static List<LifecycleCase> all() {
        List<LifecycleCase> l = new ArrayList<>();
        l.addAll(VerdictCases.normal());
        l.addAll(VerdictCases.genuine());
        l.addAll(VerdictCases.kinds());
        l.addAll(VerdictCases.outside());
        l.addAll(VerdictCases.inside());
        l.addAll(VerdictCases.shapes());
        l.addAll(VerdictCases.traces());
        for (Mode m : Mode.values()) {
            l.addAll(VerdictCases.hostile(m, LifecycleCase.Debug.OFF));
        }
        l.addAll(VerdictCases.hostile(Mode.THROWS, LifecycleCase.Debug.BEFORE));
        l.addAll(VerdictCases.hostile(Mode.THROWS, LifecycleCase.Debug.DURING));
        l.addAll(VerdictCases.hostile(Mode.LOOPS, LifecycleCase.Debug.DURING));
        l.addAll(VerdictCases.control());
        for (boolean send : new boolean[] {false, true}) {
            l.addAll(VerdictCases.broken(send, true));
            l.addAll(VerdictCases.broken(send, false));
        }
        l.addAll(VerdictCases.refusedInProcess());
        l.addAll(VerdictCases.startedByProcess());
        l.addAll(VerdictCases.direct());
        l.addAll(VerdictCases.caller());
        l.addAll(history());
        l.addAll(initialiser());
        l.addAll(drain());
        l.addAll(drainStaggered());
        l.addAll(drainLastStep());
        l.addAll(time());
        l.addAll(once());
        l.addAll(many());
        l.addAll(events());
        l.addAll(FaultCases.all());
        l.addAll(BoundaryCases.all());
        l.addAll(MainCases.all());
        return l;
    }

    // ------------------------------------------------------------------ HISTORY

    static List<LifecycleCase> history() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(safe("history/A-catch-RuntimeException-around-loop").iterations(3).stuck().observes("served")
                .init(served(() -> {
            try {
                while (true) {
                    Channel.recv(M);
                    obs("served");
                }
            } catch (RuntimeException e) {
                obs(BAD + "stopped-by-an-exception");
            }
        })));
        l.add(safe("history/A-catch-Throwable-around-loop").iterations(3).stuck().observes("served").init(served(() -> {
            try {
                while (true) {
                    Channel.recv(M);
                    obs("served");
                }
            } catch (Throwable t) {
                obs("left-after-the-end");
            }
        })));
        LifecycleCase spin = unknown("history/A-catch-Throwable-inside-loop", "CLEANUP").init(served(() -> {
            while (true) {
                try {
                    Channel.recv(M);
                    obs("served");
                } catch (Throwable t) {
                    Thread.onSpinWait();
                }
            }
        }));
        l.add(spin.endsByLimit(DRAIN, DRAIN.drain()));
        l.add(safe("history/B-finally-throws-assertion").iterations(3).stuck().observes("cleanup").init(served(() -> {
            try {
                while (true) {
                    Channel.recv(M);
                }
            } finally {
                obs("cleanup");
                throwAssertion();
            }
        })));
        l.add(safe("history/B-catch-then-assertion").iterations(3).stuck().observes("cleanup").init(served(() -> {
            try {
                Channel.recv(M);
                Channel.recv(M);
            } catch (Throwable t) {
                obs("cleanup");
                throw new AssertionError("in place of the stop", t);
            }
        })));
        l.add(safe("history/B-finally-throws-own-ThreadExit").iterations(3).stuck().observes("cleanup")
                .init(served(() -> {
            try {
                Channel.recv(M);
                Channel.recv(M);
            } catch (Throwable t) {
                obs("cleanup");
                throw new ForgedExit();
            }
        })));
        l.add(unknown("history/B-init-finally-throws-assertion").init(() -> {
            MpProcess.Handle h = proc("p", () -> { });
            try {
                h.await();
                obs(BAD + "await-returned");
            } finally {
                throwAssertion();
            }
        }));
        for (int n : new int[] {1, 3}) {
            l.add(unknown("history/C-cleanup-loops-" + n, "CLEANUP").iterations(n).observes("cleanup")
                    .init(served(() -> {
                        try {
                            while (true) {
                                Channel.recv(M);
                            }
                        } finally {
                            obs("cleanup");
                            LifecycleObs.loopForever();
                        }
                    })).endsByLimit(DRAIN, DRAIN.drain()));
        }
        // clean-up that calls JMC: each call ends the leftover thread, nothing reaches the next iteration
        l.add(safe("history/cleanup-calls-JMC").iterations(3).stuck().observes("cleanup").init(served(() -> {
            try {
                Channel.recv(M);
                Channel.recv(M);
            } finally {
                obs("cleanup");
                Channel.send(M, Tid.of(2), new Msg(9));
                obs(BAD + "send-of-a-leftover-returned");
            }
        })));
        // a swallowed exit, then a normal return, after the end of the iteration
        l.add(safe("history/epoch-moved-in-cleanup").iterations(1).stuck().observes("cleanup").init(served(() -> {
            try {
                Channel.recv(M);
                Channel.recv(M);
            } catch (Throwable t) {
                obs("cleanup");
                MpThread.newEpoch();
            }
        })));
        // the evidence that the iteration has ended is there from the decision on, not only from the reset on
        l.add(safe("history/left-over-before-the-reset").observes("left-over", "delivery-given-up")
                .jvmArgs(LeftoverBeforeReset.JVM_ARGUMENT).init(() -> {
                    LeftoverBeforeReset.install();
                    proc("p", () -> { });
                }));
        return l;
    }

    /** Process 2 is the server; process 3 sends it one message. */
    private static Runnable served(VerdictCases.Code server) {
        return () -> {
            proc("server", server);
            proc("client", () -> Channel.send(M, Tid.of(2), new Msg(1)));
        };
    }

    private static void throwAssertion() {
        throw new AssertionError("in place of the stop");
    }

    // ------------------------------------------------------------------ INIT

    static List<LifecycleCase> initialiser() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(unknown("init/await").init(() -> {
            proc("p", () -> { }).await();
            obs(BAD + "await-returned");
        }));
        l.add(unknown("init/await-twice-swallowed").observes("threw-1", "threw-2").init(() -> {
            MpProcess.Handle h = proc("p", () -> { });
            for (int i = 1; i <= 2; i++) {
                try {
                    h.await();
                    obs(BAD + "await-returned");
                } catch (Throwable t) {
                    obs("threw-" + i);
                }
            }
        }));
        // a verdict is latched by the send; the await after it must throw as well
        l.add(unknown("init/await-after-other-refusal").observes("threw").init(() -> {
            MpProcess.Handle h = proc("p", () -> { });
            try {
                MpProcess.create("never-started");
                MpProcess.spawnDaemon(() -> { });
            } catch (Throwable t) {
                obs("daemon-threw");
            }
            try {
                h.await();
                obs(BAD + "await-returned");
            } catch (Throwable t) {
                obs("threw");
            }
        }));
        // the creation of a daemon is refused by the latch alone: no call has failed when the await comes
        l.add(unknown("init/await-after-latched-refusal", "REFUSED").observes("latched", "threw").init(() -> {
            MpProcess.Handle h = proc("p", () -> { });
            MpProcess.createDaemon();
            obs(LifecycleBridge.latched() ? "latched" : BAD + "daemon-not-refused");
            try {
                h.await();
                obs(BAD + "await-returned");
            } catch (Throwable t) {
                obs("threw");
            }
        }));
        inInit(l, "send", () -> Channel.send(M, Tid.of(2), new Msg(1)));
        inInit(l, "recv", () -> Channel.recv(M));
        inInit(l, "tryRecv", () -> Channel.tryRecv(M));
        inInit(l, "choose", () -> Nondet.chooseIndex(2));
        inInit(l, "assume-false", () -> MpProcess.assume(false));
        inInit(l, "daemon", () -> MpProcess.spawnDaemon(() -> { }));
        inInit(l, "create-without-start", () -> MpProcess.create("q"));
        inInit(l, "new-MpThread", () -> new MpThread(() -> { }));
        inInit(l, "runMain", () -> MpProcess.runMain(() -> { }));

        failingInit(l, "assertion", () -> new AssertionError("init"));
        failingInit(l, "state", () -> new IllegalStateException("init"));
        failingInit(l, "task-blocked", () -> HaltTaskException.blocked(1L));
        failingInit(l, "re-execution", HaltExecutionException::reexecutionNeeded);
        failingInit(l, "execution-ok", HaltExecutionException::ok);
        failingInit(l, "checker-ok", HaltCheckerException::ok);
        failingInit(l, "checker-timeout", HaltCheckerException::timeout);
        failingInit(l, "thread-exit", ForgedExit::new);

        l.add(safe("init/nothing").iterations(3).init(() -> { }));
        l.add(safe("init/no-event-calls").init(() -> {
            VerdictCases.require(Nondet.chooseIndex(1) == 0);
            MpProcess.assume(true);
            MpProcess.checkpoint(5);
            proc("p", VerdictCases::goodCalls);
        }));
        AtomicBoolean returned = new AtomicBoolean();
        l.add(safe("init/bodies-wait").observes("body", "body", "body").init(() -> {
            for (int i = 0; i < 3; i++) {
                proc("p" + i, () -> {
                    obs(returned.get() ? "body" : BAD + "body-before-init-returned");
                    goodCalls();
                });
                sleep(300);
            }
            returned.set(true);
        }));
        // number of processes different in the second iteration
        AtomicInteger runs = new AtomicInteger();
        l.add(unknown("init/inventory-changes").iterations(3).init(() -> {
            proc("p", () -> { });
            if (runs.incrementAndGet() == 2) {
                proc("q", () -> { });
            }
        }));
        AtomicInteger roleRuns = new AtomicInteger();
        l.add(unknown("init/role-changes").iterations(3).init(() ->
                proc("p" + roleRuns.incrementAndGet(), () -> { })));
        AtomicInteger emptyRuns = new AtomicInteger();
        l.add(unknown("init/creation-missing").iterations(3).init(() -> {
            if (emptyRuns.incrementAndGet() != 2) {
                proc("p", () -> { });
            }
        }));
        return l;
    }

    /** A refused call in init: UNKNOWN, also if the call returns, or its exception is swallowed. */
    private static void inInit(List<LifecycleCase> l, String name, VerdictCases.Code call) {
        l.add(unknown("init/" + name).init(() -> {
            proc("p", () -> { });
            try {
                call.run();
            } catch (Throwable t) {
                obs("threw");
            }
        }));
    }

    private static void failingInit(List<LifecycleCase> l, String name,
                                    java.util.function.Supplier<Throwable> failure) {
        l.add(unknown("init/throws-" + name, "INIT_FAILED").init(() -> {
            proc("p", () -> obs(BAD + "body-ran"));
            VerdictCases.<RuntimeException>sneaky(failure.get());
        }));
    }

    // ------------------------------------------------------------------ DRAIN

    static List<LifecycleCase> drain() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(safe("drain/short-cleanup").iterations(2).stuck().observes("cleaned").init(cleaners(1, 600, false))
                .endsByLimit(DRAIN, 0));
        l.add(safe("drain/five-at-once").stuck().observes("cleaned").init(cleaners(5, 1_200, false))
                .endsByLimit(DRAIN, 0));
        // 5 x 1.2 s, one after the other, against 2 s in all
        l.add(unknown("drain/five-in-a-row", "CLEANUP").observes("cleaned").init(cleaners(5, 1_200, true))
                .endsByLimit(DRAIN, DRAIN.drain()));
        return l;
    }

    static List<LifecycleCase> drainStaggered() {
        List<LifecycleCase> l = new ArrayList<>();
        // all at the same time, for 1.2, 2.4, 3.6, 4.8 and 6 s; threads are waited for in the order of creation
        l.add(unknown("drain/five-staggered", "CLEANUP").stuck().observes("cleaned")
                .init(staggeredCleaners(5, 1_200)).endsByLimit(DRAIN, DRAIN.drain()));
        return l;
    }

    static List<LifecycleCase> drainLastStep() {
        List<LifecycleCase> l = new ArrayList<>();
        // Reported by the wait at the end of the iteration, so the engine is not asked again whether it is exhausted.
        l.add(unknown("drain/last-step-thread-stays", "CLEANUP").observes("last-step-held")
                .missing(true, "exhausted", "completion", "threads").init(() -> {
                    // the only process: its end makes the step that ends the last iteration
                    LifecycleAccess.afterHarness(() -> {
                        obs("last-step-held");
                        LifecycleObs.loopForever();
                    });
                    proc("p", VerdictCases::goodCalls);
                }).endsByLimit(DRAIN, DRAIN.drain()));
        return l;
    }

    private static Runnable staggeredCleaners(int n, long step) {
        return () -> {
            for (int i = 1; i <= n; i++) {
                long millis = i * step;
                proc("p" + i, () -> {
                    try {
                        Channel.recv(M);
                    } finally {
                        sleep(millis);
                        obs("cleaned");
                    }
                });
            }
        };
    }

    private static Runnable cleaners(int n, long millis, boolean oneAfterTheOther) {
        return () -> {
            Object lock = new Object();
            for (int i = 0; i < n; i++) {
                proc("p" + i, () -> {
                    try {
                        Channel.recv(M);
                    } finally {
                        if (oneAfterTheOther) {
                            synchronized (lock) {
                                sleep(millis);
                            }
                        } else {
                            sleep(millis);
                        }
                        obs("cleaned");
                    }
                });
            }
        };
    }

    // ------------------------------------------------------------------ TIME

    static List<LifecycleCase> time() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(unknown("time/init-loops", "TIME").endsByLimit(ITERATION, ITERATION.iteration())
                .init(LifecycleObs::loopForever));
        l.add(unknown("time/body-loops", "TIME").endsByLimit(ITERATION, ITERATION.iteration())
                .init(one(() -> {
                    goodCalls();
                    LifecycleObs.loopForever();
                })));
        l.add(unknown("time/body-sleeps", "TIME").endsByLimit(ITERATION, ITERATION.iteration())
                .init(one(() -> new CountDownLatch(1).await())));
        AtomicInteger runs = new AtomicInteger();
        l.add(unknown("time/third-iteration-loops", "TIME").iterations(5)
                .endsByLimit(ITERATION, ITERATION.iteration()).init(one(() -> {
                    if (runs.incrementAndGet() == 3) {
                        LifecycleObs.loopForever();
                    }
                })));
        // every iteration makes progress within its limit: the length of the run has no limit
        l.add(safe("time/many-short-iterations").iterations(5).endsByLimit(ITERATION, 3_000).init(one(() -> {
            goodCalls();
            sleep(800);
        })));
        return l;
    }

    // ------------------------------------------------------------------ ONCE

    private static final String ATTEMPT = "SAFE would hold only under a limit: the thread \"";
    private static final String ATTEMPTED = "\" tried to begin a cutoff run during this check; if the program of this"
            + " check has started that thread, what the thread does in the program is not covered";

    static List<LifecycleCase> once() {
        List<LifecycleCase> l = new ArrayList<>();
        Runnable good = one(VerdictCases::goodCalls);
        l.add(safe("once/second-call").observes("refused").driver(() -> {
            LifecycleCase c = safe("inner").init(good);
            Result first = LifecycleAdapter.run(c);
            refusedCall();
            return first;
        }));
        l.add(unsafe("once/second-call-after-unsafe", AssertionError.class).observes("refused").driver(() -> {
            LifecycleCase c = safe("inner").init(one(() -> {
                throw new AssertionError();
            }));
            Result first = LifecycleAdapter.run(c);
            refusedCall();
            return first;
        }));
        l.add(safe("once/eight-callers").observes("one-ran").jvmArgs("-Djmc.reset.threadWaitMillis=60000")
                .driver(LifecycleCases::eightCallers));
        l.add(unknown("once/another-caller-during-the-run", "REFUSED").detail(ATTEMPT + "other-caller" + ATTEMPTED)
                .observes("refused").driver(LifecycleCases::anotherCallerDuringTheRun));
        l.add(refused("once/after-ordinary-check").driver(() -> {
            ordinaryCheck();
            return LifecycleAdapter.run(safe("inner").init(() -> obs(BAD + "second-run-ran")));
        }));
        // The next and from-init-caught were SAFE before an attempt was a limit of the check that runs. That was too
        // much: the program did something that JMC refused, and swallowed the refusal. JMC does the same for a check
        // inside the program of a check: caught or not, the outer check ends with "not supported: a check inside the
        // program of another check" (OneCheckTest.insideACheck*).
        l.add(unknown("once/from-a-process-caught", "REFUSED").detail(ATTEMPT).detailEnd(ATTEMPTED).observes("refused")
                .init(one(() -> {
                    goodCalls();
                    refusedCall();
                    goodCalls();
                })));
        LifecycleCase u = unknown("once/from-a-process-uncaught", "UNDECLARED_FAILURE").init(one(() ->
                LifecycleAdapter.run(safe("inner").init(() -> obs(BAD + "second-run-ran")))));
        u.failureClass = IllegalStateException.class.getName();
        l.add(u);
        l.add(unknown("once/from-init-caught", "REFUSED").detail(ATTEMPT + "jmc-cutoff-check" + ATTEMPTED)
                .observes("refused").init(() -> {
                    refusedCall();
                    proc("p", VerdictCases::goodCalls);
                }));
        return l;
    }

    /** A call of the tool that must be refused by an IllegalStateException, without running its program. */
    private static void refusedCall() {
        try {
            LifecycleAdapter.run(safe("inner").init(() -> obs(BAD + "second-run-ran")));
            obs(BAD + "second-run-accepted");
        } catch (IllegalStateException e) {
            obs("refused");
        }
    }

    /**
     * Eight threads call at once. No check can begin before seven of them have been refused, since this thread has the
     * right to run checks. So no attempt comes during the check, and it has no limit.
     */
    private static Result eightCallers() throws Exception {
        OneCheck.Hold hold = OneCheck.hold();
        CyclicBarrier together = new CyclicBarrier(8);
        AtomicInteger ran = new AtomicInteger();
        AtomicInteger refusals = new AtomicInteger();
        AtomicReference<Result> result = new AtomicReference<>();
        List<Thread> callers = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            Thread t = new Thread(() -> {
                try {
                    together.await();
                    result.set(LifecycleAdapter.run(safe("inner").init(one(() -> {
                        ran.incrementAndGet();
                        goodCalls();
                    }))));
                } catch (IllegalStateException e) {
                    refusals.incrementAndGet();
                } catch (Exception e) {
                    obs(BAD + "caller-" + e.getClass().getSimpleName());
                }
            });
            callers.add(t);
            t.start();
        }
        while (callers.stream().filter(Thread::isAlive).count() > 1) {
            sleep(5);
        }
        hold.close();
        for (Thread t : callers) {
            t.join();
        }
        obs(ran.get() == 1 && refusals.get() == 7 ? "one-ran" : BAD + "ran-" + ran + "-refused-" + refusals);
        return result.get();
    }

    /** A thread that is older than the run calls while the process of the run waits for it. */
    private static Result anotherCallerDuringTheRun() {
        AtomicBoolean began = new AtomicBoolean();
        Thread other = new Thread(() -> {
            hold("the-run-began", began::get);
            refusedCall();
        }, "other-caller");
        other.start();
        return LifecycleAdapter.run(safe("inner").init(one(() -> {
            goodCalls();
            began.set(true);
            hold("the-other-caller-ended", () -> !other.isAlive());
        })));
    }

    private static void ordinaryCheck() throws Exception {
        new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType("mp-random").numIterations(1).seed(1L)
                .reportPath("build/test-results/cutoff-lifecycle/ordinary").build())
                .check(new JmcFunctionalTestTarget("ordinary", () -> MpProcess.spawn(() -> { }).await()));
    }

    // ------------------------------------------------------------------ MANY

    static List<LifecycleCase> many() {
        return List.of(safe("many/thousand-iterations").iterations(1_000).within(240_000).init(() -> {
            proc("a", () -> {
                VerdictCases.require(MpProcess.self().raw() == 2L);
                Channel.send(M, Tid.of(3), new Msg(1));
            });
            proc("b", () -> {
                VerdictCases.require(MpProcess.self().raw() == 3L);
                VerdictCases.require(Channel.recv(M).equals(new Msg(1)));
            });
        }));
    }

    // ------------------------------------------------------------------ EVENTS

    private static final int OVER_THE_CHECKER = 100_050;

    private static Runnable manyReceives(int n, boolean fails) {
        return one(() -> {
            for (int i = 0; i < n; i++) {
                VerdictCases.require(Channel.tryRecv(M).isEmpty());
            }
            obs("all-received");
            if (fails) {
                throw new AssertionError();
            }
        });
    }

    static List<LifecycleCase> events() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(safe("events/more-than-the-checker-allows/good").observes("all-received")
                .init(manyReceives(OVER_THE_CHECKER, false)));
        l.add(unsafe("events/more-than-the-checker-allows/failing", AssertionError.class).observes("all-received")
                .init(manyReceives(OVER_THE_CHECKER, true)));
        // The cutoff engine itself, with a smaller limit of the checker: its test of every prefix takes a time that is
        // quadratic in the events. All 100 fit into the budget; 60 do not hold them.
        String checker = "-Djmc.maxEvents=50";
        LifecycleCase fits = safe("events/cutoff-engine/fits").observes("all-received").jvmArgs(checker);
        l.add(fits.driver(() -> LifecycleAdapter.runCutoffEngine(fits.init(manyReceives(100, false)), 100)));
        LifecycleCase budget = unknown("events/cutoff-engine/budget", "BUDGET").jvmArgs(checker);
        l.add(budget.driver(() -> LifecycleAdapter.runCutoffEngine(budget.init(manyReceives(100, false)), 60)));
        return l;
    }

}
