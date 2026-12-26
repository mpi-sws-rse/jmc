package org.mpi_sws.jmc.mp.cutoff;

import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.safe;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.unknown;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.unsafe;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.BAD;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.TOUCHED;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.hold;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.obs;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.M;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.goodCalls;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.one;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.proc;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.require;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.swallow;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.LifecycleAccess;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Limits;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Result;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.V;
import org.mpi_sws.jmc.mp.cutoff.VerdictCases.Code;
import org.mpi_sws.jmc.mp.cutoff.VerdictCases.Msg;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Cases after the second code review of commit 4. Expected results from the two reports and the rulings of the lead,
 * written before the repairs were read; the conventions are those of {@link VerdictCases}.
 *
 * <pre>
 * MAIN     Ruling: main is marked like a process, so a call of the API on main that does not return normally makes the
 *          run UNKNOWN, also if the initialiser swallows the exception, whatever the processes do.
 *   G1     Main is interrupted, so the wait in the first spawn fails, which it does not in the model.
 *          "else": the handler leaves out process p2, which fails in the model: a wrong SAFE is possible.
 *          "more": the handler adds a process that fails and does not exist in the model: a wrong UNSAFE is possible.
 *          Expected for both UNKNOWN; "ordered" with the order of the threads that gives the wrong verdict without the
 *          marks ({@link LifecycleOrder}), "free" without control, five times. In "free" the interrupted wait can
 *          also return normally: if process p1 and the scheduler are faster than main, the wait is over before main
 *          begins it, and the JDK then does not look at the interrupt flag. No call has failed then, so the verdict is
 *          that of the model: "more" SAFE, "else" UNSAFE, or UNKNOWN if the flag hits the second spawn.
 *          "fails", "returns": the same with one of the two ends of that wait forced ({@link LifecycleWaitOrder}), so
 *          that the verdict is known. In "fails"/"more" a scheduling step has failed when main spawns again, so the
 *          runtime makes no further step: that call must be refused at once, since a wait in it would never end.
 *   other  A null role, a null body, a second start, each before a good process and before one that fails.
 *          Without the marks these give SAFE and UNSAFE in every order, since the failed call has no effect.
 *   clean  The same shapes without a failed call, and with an exception of the program's own: SAFE and UNSAFE.
 *   flag   The initialiser returns with the interrupt flag set: no call failed before, so UNKNOWN or the verdict of the
 *          model, not the other one.
 * LINK     Ruling: a LinkageError is never a failure of the program: UNKNOWN whatever is declared. Options that name it
 *          or a subclass are refused. With Error or Throwable declared, another subclass of Error is UNSAFE.
 * FLAG     A body ends with the interrupt flag set: this is no failure, and the end event must still wake the scheduler
 *          (a queue whose put can be interrupted): SAFE, or UNSAFE if the body threw; at once.
 * MARKS    A call that fails after its entry leaves callOpen set, so a mark cleared in a finally is found. tid: the
 *          process object is of an earlier iteration; then an assertion: UNKNOWN(TOOL), but UNSAFE with the mutant.
 *          self, checkpoint: the epoch was moved. For these two the mark itself is read.
 *          A checkpoint after the closure is no call at all (D11): it returns, and no mark is set.
 *          "active": every allowed operation, checkpoint included, in a cutoff run: both marks clear after each.
 * EXHAUST  Exhaustion that the engine declared at another time than in the initIteration that ends the check does not
 *          count: the engine then ends the check by ok() alone, so never SAFE.
 * </pre>
 */
final class MainCases {

    private static final String[] MARKED = {"TOOL", "HARNESS"};

    private MainCases() {}

    static List<LifecycleCase> all() {
        List<LifecycleCase> l = new ArrayList<>();
        l.addAll(interruptedMainOrdered());
        l.addAll(interruptedMainFails());
        l.addAll(interruptedMainReturns());
        l.addAll(interruptedMain());
        l.addAll(swallowedOnMain());
        l.addAll(cleanMain());
        l.addAll(linkageErrors());
        l.addAll(syncLinkage());
        l.addAll(interruptFlag());
        l.addAll(marks());
        l.addAll(exhaustionElsewhere());
        return l;
    }

    private static void fails() {
        throw new AssertionError("the process fails");
    }

    // ------------------------------------------------------------------ MAIN

    private static String interruptedSpawnName(boolean more) {
        return "main/interrupted-spawn-" + (more ? "more" : "else");
    }

    /** G1 in the order that gives the wrong verdict without the marks: no other outcome depends on the time. */
    static List<LifecycleCase> interruptedMainOrdered() {
        List<LifecycleCase> l = new ArrayList<>();
        // the control: a good run reaches every place at which the order of the two cases below is made
        LifecycleCase control = safe("main/interrupted-spawn-order-control").observes("hook-process-2-yields",
                "hook-process-2-paused", "hook-step-after-init", "hook-step-later");
        l.add(control.driver(() -> {
            LifecycleOrder order = LifecycleOrder.recording();
            control.init(() -> {
                proc("p1", () -> { });
                order.initReturns();
            });
            LifecycleCase.Result r = LifecycleAdapter.run(control);
            order.observeHooks();
            return r;
        }));
        for (boolean more : new boolean[] {false, true}) {
            LifecycleCase ordered = unknown(interruptedSpawnName(more) + "/ordered", MARKED)
                    .observes("call-failed", "order-reached", "text-yielding", "text-running");
            l.add(ordered.driver(() -> {
                LifecycleOrder order = LifecycleOrder.install();
                ordered.init(interruptedSpawn(order, more));
                LifecycleCase.Result r = LifecycleAdapter.run(ordered);
                order.observeTexts();
                return r;
            }));
        }
        return l;
    }

    /**
     * G1 in the order that comes. The reason is left open: besides TOOL it can be SCHEDULER. The wake-up of process 2
     * may come while init runs, when main has no future any more; that step fails, no other step follows, and a poll of
     * the caller before init returns reports it first. The first latch wins (R7), and the verdict is UNKNOWN either
     * way.
     *
     * <p>Whether the call fails is a race too, so it is not required here ({@link #interruptedMainFails} forces
     * it), but the verdict is judged by what happened: see {@link #judgeFree}.
     */
    static List<LifecycleCase> interruptedMain() {
        List<LifecycleCase> l = new ArrayList<>();
        for (boolean more : new boolean[] {false, true}) {
            for (int i = 1; i <= 5; i++) {
                LifecycleCase free = unknown(interruptedSpawnName(more) + "/free-" + i)
                        .accepts(V.UNKNOWN, more ? V.SAFE : V.UNSAFE).init(interruptedSpawn(null, more));
                l.add(free.driver(() -> {
                    LifecycleCase.Result r = LifecycleAdapter.run(free);
                    judgeFree(r.verdict(), more);
                    return r;
                }));
            }
        }
        // no call has failed when init returns; main's next wait, in JMC, is hit
        for (boolean bad : new boolean[] {false, true}) {
            l.add(unknown("main/returns-interrupted/" + (bad ? "failing" : "good"))
                    .accepts(bad ? V.UNSAFE : V.SAFE, V.UNKNOWN).init(() -> {
                        proc("p", bad ? MainCases::fails : VerdictCases::goodCalls);
                        Thread.currentThread().interrupt();
                    }));
        }
        return l;
    }

    /**
     * The first spawn of a free case has failed, and then only UNKNOWN is right, or returned. Then "more" makes no
     * other call and must be SAFE; in "else" the flag can still hit the second spawn, so UNKNOWN is right besides
     * UNSAFE.
     */
    private static void judgeFree(V verdict, boolean more) {
        boolean failed = LifecycleObs.seen().contains("call-failed");
        if (failed == LifecycleObs.seen().contains("call-returned")) {
            obs(BAD + "first-spawn-neither-failed-nor-returned");
        }
        if (failed && verdict != V.UNKNOWN) {
            obs(BAD + "verdict-" + verdict + "-after-a-failed-call");
        }
        if (!failed && more && verdict != V.SAFE) {
            obs(BAD + "verdict-" + verdict + "-without-a-failed-call");
        }
    }

    /** G1 with the wait of the first spawn failing in every run. */
    static List<LifecycleCase> interruptedMainFails() {
        LifecycleCase otherwise = unknown(interruptedSpawnName(false) + "/fails", "TOOL", "SCHEDULER")
                .observes("process-2-held", "call-failed");
        otherwise.driver(() -> {
            LifecycleWaitOrder order = LifecycleWaitOrder.fails();
            return LifecycleAdapter.run(otherwise.init(() -> failingSpawn(order)));
        });
        LifecycleCase more = unknown(interruptedSpawnName(true) + "/fails", "TOOL", "SCHEDULER")
                .observes("process-2-held", "call-failed", "step-failed", "second-call-refused");
        more.driver(() -> {
            LifecycleWaitOrder order = LifecycleWaitOrder.fails();
            return LifecycleAdapter.run(more.init(() -> {
                failingSpawn(order);
                order.awaitFailedStep();
                try {
                    proc("p2", MainCases::fails);
                    obs(BAD + "second-call-returned");
                } catch (RuntimeException e) {
                    // the text tells this refusal from that of an event after a latched verdict
                    if ("a call of the API failed before in the initialiser".equals(e.getMessage())) {
                        obs("second-call-refused");
                    }
                    throw e;
                }
            }));
        });
        return List.of(otherwise, more);
    }

    private static void failingSpawn(LifecycleWaitOrder order) {
        Thread.currentThread().interrupt();
        try {
            proc("p1", () -> { });
            obs(BAD + "call-returned");
        } catch (RuntimeException e) {
            obs("call-failed");
        }
        order.release();
    }

    /** G1 with every wait of the initialiser over before it begins: no call fails, and the flag stays set. */
    static List<LifecycleCase> interruptedMainReturns() {
        LifecycleCase otherwise = unsafe(interruptedSpawnName(false) + "/returns", AssertionError.class)
                .observes("main-held-until-resumed", "call-returned", "main-held-until-resumed", "call-returned");
        otherwise.driver(() -> {
            LifecycleWaitOrder order = LifecycleWaitOrder.returns();
            return LifecycleAdapter.run(otherwise.init(() -> {
                order.initBegins();
                Thread.currentThread().interrupt();
                returningSpawn("p1", () -> { });
                returningSpawn("p2", MainCases::fails);
                order.initReturns();
            }));
        });
        LifecycleCase more = safe(interruptedSpawnName(true) + "/returns")
                .observes("main-held-until-resumed", "call-returned");
        more.driver(() -> {
            LifecycleWaitOrder order = LifecycleWaitOrder.returns();
            return LifecycleAdapter.run(more.init(() -> {
                order.initBegins();
                Thread.currentThread().interrupt();
                returningSpawn("p1", () -> { });
                order.initReturns();
            }));
        });
        return List.of(otherwise, more);
    }

    private static void returningSpawn(String role, Code body) {
        proc(role, body);
        obs("call-returned");
        if (!Thread.currentThread().isInterrupted()) {
            obs(BAD + "interrupt-flag-lost");
        }
    }

    private static Runnable interruptedSpawn(LifecycleOrder order, boolean more) {
        return () -> {
            Thread.currentThread().interrupt();
            try {
                proc("p1", () -> { });
            } catch (RuntimeException e) {
                obs("call-failed");
                if (order != null) {
                    hold("process-2-before-its-yield", order::reached);
                    obs("order-reached");
                }
                if (more) {
                    proc("p2", MainCases::fails);
                }
                if (order != null) {
                    order.initReturns();
                }
                return;
            }
            obs("call-returned");
            if (!more) {
                proc("p2", MainCases::fails);
            }
        };
    }

    static List<LifecycleCase> swallowedOnMain() {
        List<LifecycleCase> l = new ArrayList<>();
        swallowed(l, "create-null-role", () -> MpProcess.create(null));
        swallowed(l, "spawn-null-role", () -> MpProcess.spawn(null, () -> { }));
        swallowed(l, "spawn-null-body", () -> MpProcess.spawn("x", null));
        swallowed(l, "start-null-body", () -> {
            MpProcess.Pending q = MpProcess.create("q");
            try {
                q.start(null);
            } finally {
                q.start(VerdictCases::goodCalls);
            }
        });
        swallowed(l, "start-twice", () -> {
            MpProcess.Pending q = MpProcess.create("q");
            q.start(VerdictCases::goodCalls);
            q.start(() -> obs(BAD + "second-body-ran"));
        });
        // a creation that is refused, whatever the call then does
        for (boolean bad : new boolean[] {false, true}) {
            l.add(unknown("main/refused-daemon/" + (bad ? "failing" : "good")).init(() -> {
                try {
                    MpProcess.spawnDaemon(() -> obs(BAD + "daemon-ran"));
                } catch (RuntimeException e) {
                    obs("threw");
                }
                proc("p", bad ? MainCases::fails : VerdictCases::goodCalls);
            }));
        }
        AtomicInteger runs = new AtomicInteger();
        l.add(unknown("main/swallowed-in-iteration-2", MARKED).iterations(3).observes("call-failed").init(() -> {
            if (runs.incrementAndGet() == 2) {
                swallow(() -> MpProcess.create(null));
            }
            proc("p", VerdictCases::goodCalls);
        }));
        l.add(unknown("main/escaping", "TOOL", "HARNESS", "INIT_FAILED").init(() -> {
            proc("p", () -> obs(BAD + "body-ran"));
            MpProcess.create(null);
        }));
        return l;
    }

    private static void swallowed(List<LifecycleCase> l, String name, Code call) {
        for (boolean bad : new boolean[] {false, true}) {
            l.add(unknown("main/" + name + "/" + (bad ? "failing" : "good"), MARKED).observes("call-failed")
                    .init(() -> {
                        swallow(call);
                        // good calls after it do not take the mark away
                        MpProcess.self();
                        proc("p", bad ? MainCases::fails : VerdictCases::goodCalls);
                    }));
        }
    }

    static List<LifecycleCase> cleanMain() {
        List<LifecycleCase> l = new ArrayList<>();
        for (boolean bad : new boolean[] {false, true}) {
            String n = "main/clean/" + (bad ? "failing" : "good");
            l.add((bad ? unsafe(n, AssertionError.class) : safe(n).iterations(3)).init(() -> {
                require(MpProcess.self().raw() == 1L);
                MpProcess.Pending q = MpProcess.create("q");
                require(q.tid().raw() == 2L);
                require(q.start(VerdictCases::goodCalls).tid().raw() == 2L);
                try {
                    throw new IllegalStateException("the program's own");
                } catch (IllegalStateException e) {
                    MpProcess.checkpoint(1);
                }
                require(Nondet.chooseIndex(1) == 0);
                MpProcess.assume(true);
                proc("p", bad ? MainCases::fails : VerdictCases::goodCalls);
                MpProcess.spawn(VerdictCases::goodCalls);
            }));
        }
        return l;
    }

    // ------------------------------------------------------------------ LINK

    /** An Error of the program that is no LinkageError. */
    static final class ProgramError extends Error {
        private static final long serialVersionUID = 1L;
    }

    /** A class of the program whose initialiser fails. */
    static final class BadInitialiser {
        static final int VALUE = Integer.parseInt("no number");
    }

    static List<LifecycleCase> linkageErrors() {
        List<LifecycleCase> l = new ArrayList<>();
        for (Class<? extends Throwable> kind : List.of(AssertionError.class, Error.class, Throwable.class)) {
            String n = "kinds/linkage-declared-" + kind.getSimpleName() + "/";
            thrown(l, n + "LinkageError", kind, LinkageError::new);
            thrown(l, n + "NoClassDefFoundError", kind, () -> new NoClassDefFoundError("com/example/Missing"));
            thrown(l, n + "UnsatisfiedLinkError", kind, () -> new UnsatisfiedLinkError("no such library"));
            thrown(l, n + "ExceptionInInitializerError", kind, () -> new ExceptionInInitializerError("text"));
            l.add(unknown(n + "a-failing-initialiser").failures(kind).init(one(() -> {
                goodCalls();
                obs(BAD + "value-" + BadInitialiser.VALUE);
            })));
            if (kind != AssertionError.class) {
                l.add(unsafe(n + "another-Error", ProgramError.class).failures(kind).init(one(() -> {
                    goodCalls();
                    throw new ProgramError();
                })));
            }
        }
        for (Class<? extends Throwable> kind : List.of(LinkageError.class, NoClassDefFoundError.class,
                ExceptionInInitializerError.class, UnsatisfiedLinkError.class)) {
            refusedOption(l, kind.getSimpleName(), List.of(kind));
        }
        refusedOption(l, "among-others", List.of(IllegalStateException.class, NoSuchMethodError.class));
        return l;
    }

    private static void thrown(List<LifecycleCase> l, String name, Class<? extends Throwable> declared,
                               java.util.function.Supplier<LinkageError> error) {
        l.add(unknown(name).failures(declared).init(one(() -> {
            goodCalls();
            throw error.get();
        })));
    }

    private static void refusedOption(List<LifecycleCase> l, String name, List<Class<? extends Throwable>> kinds) {
        LifecycleCase c = LifecycleCase.refused("kinds/linkage-option-refused/" + name)
                .init(() -> obs(BAD + "init-ran"));
        c.failures = kinds;
        l.add(c.driver(() -> {
            try {
                return LifecycleAdapter.run(c);
            } catch (IllegalArgumentException e) {
                return Result.refused(String.valueOf(e.getMessage()));
            }
        }));
    }

    // ------------------------------------------------------------------ FLAG

    static List<LifecycleCase> interruptFlag() {
        List<LifecycleCase> l = new ArrayList<>();
        for (int n : new int[] {1, 3}) {
            l.add(safe("flag/returns-" + n + "-processes").iterations(3).observes("flag-set").init(() -> {
                for (int i = 0; i < n; i++) {
                    proc("p" + i, () -> {
                        goodCalls();
                        flag();
                    });
                }
            }));
        }
        l.add(safe("flag/without-an-event").iterations(3).observes("flag-set").init(() -> {
            proc("a", MainCases::flag);
            proc("b", VerdictCases::goodCalls);
        }));
        l.add(unsafe("flag/throws", AssertionError.class).observes("flag-set").init(one(() -> {
            goodCalls();
            flag();
            fails();
        })));
        return l;
    }

    private static void flag() {
        Thread.currentThread().interrupt();
        obs(Thread.currentThread().isInterrupted() ? "flag-set" : BAD + "flag-not-set");
    }

    // ------------------------------------------------------------------ MARKS

    static List<LifecycleCase> marks() {
        List<LifecycleCase> l = new ArrayList<>();
        AtomicReference<MpProcess.Pending> kept = new AtomicReference<>();
        l.add(unknown("marks/tid-fails-after-entry", "TOOL").iterations(2).observes("call-failed", "open-true")
                .init(() -> {
                    MpProcess.Pending old = kept.get();
                    MpProcess.Pending q = MpProcess.create("q");
                    kept.set(q);
                    q.start(() -> {
                        if (old != null) {
                            swallow(old::tid);
                            obs("open-" + LifecycleAccess.callOpen());
                            fails();
                        }
                    });
                }));
        l.add(unknown("marks/self-fails-after-entry", "TOOL", "LEFTOVER").observes("call-failed", "open-true")
                .init(one(() -> {
                    MpThread.newEpoch();
                    swallow(MpProcess::self);
                    obs("open-" + LifecycleAccess.callOpen());
                })));
        l.add(unknown("marks/checkpoint-fails-after-entry", "TOOL", "LEFTOVER").observes("call-failed", "open-true")
                .init(one(() -> {
                    MpThread.newEpoch();
                    swallow(() -> MpProcess.checkpoint(1));
                    obs("open-" + LifecycleAccess.callOpen());
                })));
        l.add(checkpointAfterClosure());
        l.add(safe("marks/active").iterations(2).observes("all-clear").init(activeMarks()));
        return l;
    }

    /** The run is over, so a checkpoint has no effect (DESIGN-A 2.1, "Active run", and D11): no throw and no mark. */
    private static LifecycleCase checkpointAfterClosure() {
        CountDownLatch verdictGiven = new CountDownLatch(1);
        CountDownLatch looked = new CountDownLatch(1);
        Limits limits = new Limits(30_000, 2_000, 1_000);
        LifecycleCase c = unknown("marks/checkpoint-after-closure", "TIME").endsByLimit(limits, 2_000)
                .observes("returned", "no-mark").init(one(() -> {
                    verdictGiven.await();
                    try {
                        MpProcess.checkpoint(1);
                        obs("returned");
                    } catch (Throwable t) {
                        obs(BAD + "checkpoint-threw-after-closure");
                    }
                    boolean marked = LifecycleAccess.callOpen() || LifecycleAccess.callFailed();
                    obs(marked ? BAD + "marked-after-closure" : "no-mark");
                    looked.countDown();
                }));
        c.maxMs += 5_000;
        return c.driver(() -> {
            Result r = LifecycleAdapter.run(c);
            verdictGiven.countDown();
            looked.await(5, java.util.concurrent.TimeUnit.SECONDS);
            return r;
        });
    }

    private static Runnable activeMarks() {
        return () -> {
            MpProcess.Pending other = MpProcess.create("other");
            MpProcess.Handle h = other.start(() -> { });
            proc("p", () -> {
                Tid me = MpProcess.self();
                clear("self");
                other.tid();
                clear("pending-tid");
                h.tid();
                clear("handle-tid");
                MpProcess.checkpoint(1);
                clear("checkpoint");
                Channel.send(M, me, new Msg(1));
                clear("send");
                Channel.recv(M);
                clear("recv");
                Channel.tryRecv(M);
                clear("tryRecv");
                Nondet.chooseIndex(2);
                clear("chooseIndex");
                Nondet.choose(List.of(1, 2));
                clear("choose");
                Nondet.chooseBoolean();
                clear("chooseBoolean");
                MpProcess.assume(true);
                clear("assume-true");
                JmcAssert.check(true);
                clear("JmcAssert");
                obs("all-clear");
            });
        };
    }

    private static void clear(String after) {
        if (LifecycleAccess.callOpen() || LifecycleAccess.callFailed()) {
            obs(BAD + "marked-after-" + after);
        }
    }

    // ------------------------------------------------------------------ EXHAUST

    static List<LifecycleCase> exhaustionElsewhere() {
        List<LifecycleCase> l = new ArrayList<>();
        for (String at : List.of("NEXT_TASK", "RESET", "TEARDOWN")) {
            l.add(unknown("exhaustion/declared-in-" + at, "ENGINE", "INCOMPLETE").iterations(5)
                    .fault("EXHAUSTED_IN_" + at).init(one(VerdictCases::goodCalls)));
        }
        return l;
    }

    // ------------------------------------------------------------------ used by BoundaryCases.linkage

    /**
     * A class of JMC that is first loaded by a process, outside every call, and cannot be loaded; Throwable is
     * declared. The program has no failure. UNKNOWN; or SAFE if the tool had loaded the class before, so that nothing
     * failed.
     */
    static List<LifecycleCase> syncLinkage() {
        List<LifecycleCase> l = new ArrayList<>();
        record Use(String name, Code code) {}
        for (Use u : List.of(
                new Use("Mutex.Lock", () -> new org.mpi_sws.jmc.api.mp.sync.Mutex.Lock(Tid.of(2))),
                new Use("Notify.NotifyOne", () -> new org.mpi_sws.jmc.api.mp.sync.Notify.NotifyOne(Tid.of(2))),
                new Use("AtomicInteger.Op",
                        () -> new org.mpi_sws.jmc.api.mp.sync.AtomicInteger.Op(Tid.of(2), 0, 1, 2)))) {
            l.add(BoundaryCases.loadFails("linkage/sync-" + u.name(), () -> { }, u.code()));
        }
        return l;
    }

    static void noteLinkage(Throwable t) {
        obs(TOUCHED + "by-" + t.getClass().getSimpleName());
    }
}
