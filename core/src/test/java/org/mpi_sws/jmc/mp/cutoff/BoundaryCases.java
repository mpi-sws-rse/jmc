package org.mpi_sws.jmc.mp.cutoff;

import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.neverUnsafe;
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

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.LifecycleAccess;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Symbolic;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Debug;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Limits;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Result;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.V;
import org.mpi_sws.jmc.mp.cutoff.VerdictCases.Code;
import org.mpi_sws.jmc.mp.cutoff.VerdictCases.Msg;
import org.mpi_sws.jmc.mp.cutoff.VerdictCases.Then;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.TaskManager;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Cases added after the two code reviews of commit 4. Expected results derived from DESIGN-A.md and the rulings of the
 * lead, before the repairs were written; the conventions are those of {@link VerdictCases}.
 *
 * <pre>
 * FORMAT    No program object is formatted, compared or hashed by the tool before the verdict (4.5, "Trusted
 *           termination"; mutant "program text formatted before the latch"). The program looks whether that happened:
 *           "if (touched) fail" never fails in the model: SAFE; "if (!touched) fail" always does: UNSAFE. With a
 *           verdict SAFE or UNSAFE nothing was touched. BEFORE, the debug log is on before the run: refused. DURING, it
 *           is switched on after the begin of the run: the same exact verdicts, since an event has no program text.
 * LINKAGE   The first load of a class of JMC inside a process fails. No program here has a failure of its own, so
 *           UNSAFE is wrong; SAFE is wrong if a call has failed. Refused, UNKNOWN, or SAFE without a failed call.
 * SELF      self() is the id of the claimed process of the calling thread (4.5, table; R3). A thread that JMC did not
 *           start is refused: UNKNOWN(CALLER), and gets no id. Main is task 1: it gets 1, or a refusal.
 * ENDING    The engine ends the iteration while a process that was started has not run its body: UNKNOWN(ENGINE),
 *           since 4.1 runs every process to its next request first.
 * EXHAUST   A declared exhaustion followed by an iteration that starts normally: the later end without a declaration
 *           is not the end of the work: UNKNOWN(ENGINE) or (INCOMPLETE).
 * BOUND     limits below one poll; see LifecycleRunTest.
 * CHOICE    As for receives: another object than the committed one, or no commit: UNKNOWN(DELIVERY), also for an
 *           object that is equal by equals, which is not called (L27).
 * KIND      The committed answer reaches the process but has the wrong type, or is bottom for a blocking receive: the
 *           call fails after a good confirmation: UNKNOWN(TOOL) (L23).
 * WAIT      Interrupt, or completion from outside, in a choice and in the first yield (L13, L31). The engine breaks the
 *           wait in a step of main or of another process, which goes on when the victim has acted. In the first yield
 *           the body does not
 *           run. In "late" the iteration is ended and reset before the victim returns from its wait.
 * CLOSURE   Callbacks after the end of the run are refused, do not reach the engine, change no verdict (L10); a process
 *           whose body ends, or calls JMC, after the verdict ends by itself.
 * REUSE     The first run failed before the runtime was set up, so nothing but the flag of 4.2 refuses the second.
 * RACES     L20. The end of an iteration, a choice, a failure and the tear-down at the time limit, in two orders. After
 *           the latch: UNKNOWN(TIME), and nothing replaces it. As soon as the limit has passed, before or after the
 *           next poll: UNKNOWN(TIME) or the verdict without the limit, five times each. Never a hang.
 * </pre>
 */
final class BoundaryCases {

    private static final Limits ITERATION = new Limits(30_000, 2_000, 1_000);
    private static final Limits TEARDOWN = new Limits(30_000, 30_000, 2_000);

    private BoundaryCases() {}

    static List<LifecycleCase> all() {
        List<LifecycleCase> l = new ArrayList<>();
        for (Debug d : Debug.values()) {
            l.addAll(formatting(d));
        }
        l.addAll(linkage());
        l.addAll(self());
        l.addAll(endings());
        l.addAll(exhaustion());
        l.addAll(shortLimits());
        l.addAll(choiceDeliveries());
        l.addAll(wrongKinds());
        l.addAll(brokenChoice());
        l.addAll(brokenFirstYield());
        l.addAll(directInInit());
        l.addAll(closure());
        l.addAll(reuse());
        l.addAll(races());
        return l;
    }

    // ------------------------------------------------------------------ FORMAT

    /** Whether a method of a program object was called that the program does not call. Local to one process. */
    static final class Touch {
        private final String what;
        private boolean touched;

        Touch(String what) {
            this.what = what;
        }

        void by(String method) {
            touched = true;
            obs(TOUCHED + what + "-" + method);
        }

        /** Fails if the object was touched, or, for the mirror, if it was not. */
        void test(boolean mirror) {
            if (touched != mirror) {
                throw new AssertionError();
            }
        }
    }

    /** A program object that is a message, a guard, a list and a body; it notes each formatting and comparison. */
    static class Probe implements MpMessage, Runnable, Predicate<MpMessage> {
        final Touch touch;
        final Code body;

        Probe(Touch touch, Code body) {
            this.touch = touch;
            this.body = body;
        }

        Probe(Touch touch) {
            this(touch, () -> { });
        }

        @Override
        public boolean test(MpMessage m) {
            return true;
        }

        @Override
        public void run() {
            VerdictCases.raw(body);
        }

        @Override
        public String toString() {
            touch.by("toString");
            return "probe";
        }

        @Override
        public boolean equals(Object o) {
            touch.by("equals");
            return this == o;
        }

        @Override
        public int hashCode() {
            touch.by("hashCode");
            return 1;
        }
    }

    /** A list of two options. */
    static final class ProbeList extends AbstractList<Integer> {
        private final Touch touch;

        ProbeList(Touch touch) {
            this.touch = touch;
        }

        @Override
        public Integer get(int i) {
            return i;
        }

        @Override
        public int size() {
            return 2;
        }

        @Override
        public String toString() {
            touch.by("toString");
            return "list";
        }

        @Override
        public boolean equals(Object o) {
            touch.by("equals");
            return this == o;
        }

        @Override
        public int hashCode() {
            touch.by("hashCode");
            return 1;
        }
    }

    /**
     * A declared state. Only its formatting counts: comparing and hashing states is the tool's right (table of 4.5,
     * kind S), although commit 4 has no use for it.
     */
    static final class ProbeState {
        private final Touch touch;

        ProbeState(Touch touch) {
            this.touch = touch;
        }

        @Override
        public String toString() {
            touch.by("toString");
            return "state";
        }
    }

    static List<LifecycleCase> formatting(Debug debug) {
        List<LifecycleCase> l = new ArrayList<>();
        format(l, debug, "payload", t -> () -> {
            Channel.send(M, MpProcess.self(), new Probe(t));
            Channel.recv(M);
        });
        format(l, debug, "payload-under-a-guard", t -> () -> {
            Channel.send(M, MpProcess.self(), new Probe(t));
            Channel.recv(M, Probe.class, m -> true);
        });
        format(l, debug, "guard-of-recv", t -> () -> {
            Channel.send(M, MpProcess.self(), new Msg(1));
            Channel.recv(M, new Probe(t));
        });
        // the program of the review: no message exists
        format(l, debug, "guard-of-tryRecv", t -> () -> Channel.tryRecv(M, new Probe(t)));
        format(l, debug, "typed-guard", t -> () -> {
            Channel.send(M, MpProcess.self(), new Msg(1));
            Channel.recv(M, Msg.class, typed(new Probe(t)));
        });
        format(l, debug, "typed-guard-of-tryRecv", t -> () -> Channel.tryRecv(M, Msg.class, typed(new Probe(t))));
        format(l, debug, "options", t -> () -> Nondet.choose(new ProbeList(t)));
        format(l, debug, "option", t -> () -> {
            Probe p = new Probe(t);
            Nondet.choose(List.of(p, p));
        });
        format(l, debug, "state", t -> () -> MpProcess.checkpoint(new ProbeState(t)));
        for (boolean mirror : new boolean[] {false, true}) {
            for (boolean spawn : new boolean[] {false, true}) {
                l.add(verdict(debug, mirror, spawn ? "body-of-spawn" : "body-of-start").init(() -> {
                    Touch t = new Touch("body");
                    Probe body = new Probe(t, () -> {
                        goodCalls();
                        t.test(mirror);
                    });
                    if (spawn) {
                        MpProcess.spawn("p", body);
                    } else {
                        MpProcess.create("p").start(body);
                    }
                }));
            }
        }
        return l;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Predicate<Msg> typed(Probe p) {
        return (Predicate) p;
    }

    private static void format(List<LifecycleCase> l, Debug debug, String name, Function<Touch, Code> use) {
        for (boolean mirror : new boolean[] {false, true}) {
            l.add(verdict(debug, mirror, name).init(one(() -> {
                Touch t = new Touch(name);
                use.apply(t).run();
                t.test(mirror);
            })));
        }
    }

    private static LifecycleCase verdict(Debug debug, boolean mirror, String name) {
        String n = "format/" + debug + "/" + name + (mirror ? "/fails-if-not" : "/fails-if-touched");
        LifecycleCase c = mirror ? unsafe(n, AssertionError.class) : safe(n);
        return c.debug(debug);
    }

    // ------------------------------------------------------------------ LINKAGE

    static List<LifecycleCase> linkage() {
        List<LifecycleCase> l = new ArrayList<>();
        Code nothing = () -> { };
        Code message = () -> Channel.send(M, MpProcess.self(), new Msg(1));
        linkage(l, "send", nothing, () -> Channel.send(M, Tid.of(2), new Msg(1)));
        linkage(l, "recv", message, () -> Channel.recv(M));
        linkage(l, "recv-typed", message, () -> Channel.recv(M, Msg.class, m -> true));
        linkage(l, "tryRecv", nothing, () -> Channel.tryRecv(M));
        linkage(l, "tryRecv-typed", nothing, () -> Channel.tryRecv(M, Msg.class));
        linkage(l, "chooseIndex", nothing, () -> Nondet.chooseIndex(2));
        linkage(l, "choose", nothing, () -> Nondet.choose(List.of(1, 2)));
        linkage(l, "chooseBoolean", nothing, Nondet::chooseBoolean);
        linkage(l, "assume-true", nothing, () -> MpProcess.assume(true));
        linkage(l, "eval", nothing, () -> Symbolic.eval(SymInt.variable("x").lt(1)));
        linkage(l, "symbolic-check", nothing, () -> Symbolic.check(SymInt.variable("x").lt(1)));
        linkage(l, "symbolic-assume", nothing, () -> Symbolic.assume(SymInt.variable("x").lt(1)));
        linkage(l, "eval-constant", nothing, () -> Symbolic.eval(SymBool.of(false)));
        linkage(l, "symbolic-term", nothing, () -> SymInt.variable("x").plus(1).lt(SymInt.of(2)).not());
        linkage(l, "symbolic-text", nothing, () -> SymInt.variable("x").plus(1).lt(SymInt.of(2)).not().toString());
        linkage(l, "self", nothing, MpProcess::self);
        linkage(l, "checkpoint", nothing, () -> MpProcess.checkpoint(1));
        linkage(l, "JmcAssert", nothing, () -> JmcAssert.check(true));
        return l;
    }

    /**
     * The loading of JMC's classes fails in the call, and the error leaves the body; every kind but linkage errors is
     * declared a failure. Never UNSAFE; SAFE only if nothing failed.
     */
    static LifecycleCase loadFails(String name, Code before, Code call) {
        LifecycleCase c = unknown(name).accepts(V.SAFE, V.UNKNOWN, V.REFUSED).failures(Throwable.class);
        c.init(one(() -> {
            before.run();
            System.setProperty(LifecycleLinkageMain.FAIL, LifecycleLinkageMain.me());
            try {
                call.run();
            } catch (Throwable t) {
                System.clearProperty(LifecycleLinkageMain.FAIL);
                MainCases.noteLinkage(t);
                throw t;
            } finally {
                System.clearProperty(LifecycleLinkageMain.FAIL);
            }
        }));
        return linkageRun(c);
    }

    private static LifecycleCase linkageRun(LifecycleCase c) {
        c.linkage = true;
        // a tool that does not start because it cannot load its classes gives no verdict either
        return c.driver(() -> {
            try {
                return LifecycleAdapter.run(c);
            } catch (LinkageError e) {
                return Result.refused(e.getClass().getName());
            }
        });
    }

    private static void linkage(List<LifecycleCase> l, String name, Code before, Code call) {
        for (boolean fails : new boolean[] {false, true}) {
            Runnable init = one(() -> {
                before.run();
                Throwable failure = null;
                System.setProperty(LifecycleLinkageMain.FAIL, LifecycleLinkageMain.me());
                try {
                    call.run();
                } catch (Throwable t) {
                    failure = t;
                } finally {
                    System.clearProperty(LifecycleLinkageMain.FAIL);
                }
                if (failure != null) {
                    obs(TOUCHED + "by-" + failure.getClass().getSimpleName());
                    if (fails) {
                        throw new AssertionError("the call failed");
                    }
                }
            });
            LifecycleCase c = neverUnsafe("linkage/" + name + (fails ? "/then-assert" : "/swallowed"))
                    .accepts(V.SAFE, V.UNKNOWN, V.REFUSED);
            l.add(linkageRun(c.init(init)));
        }
        l.add(loadFails("linkage/" + name + "/propagates", before, call));
    }

    // ------------------------------------------------------------------ SELF

    static List<LifecycleCase> self() {
        List<LifecycleCase> l = new ArrayList<>();
        for (boolean fails : new boolean[] {false, true}) {
            l.add(unknown("self/plain-thread" + (fails ? "-then-assert" : ""), "CALLER").observes("no-id")
                    .init(one(() -> {
                        Thread t = new Thread(BoundaryCases::foreignSelf, "plain");
                        t.setDaemon(true);
                        t.start();
                        t.join(5_000);
                        if (fails) {
                            throw new AssertionError();
                        }
                    })));
        }
        // a thread made by the initialiser, while the body of process 2 runs
        l.add(unknown("self/plain-thread-of-init", "CALLER").observes("no-id").init(() -> {
            CountDownLatch runs = new CountDownLatch(1);
            CountDownLatch asked = new CountDownLatch(1);
            proc("p", () -> {
                runs.countDown();
                asked.await();
            });
            Thread t = new Thread(() -> {
                try {
                    runs.await();
                } catch (InterruptedException e) {
                    obs(BAD + "interrupted");
                }
                foreignSelf();
                asked.countDown();
            }, "plain");
            t.setDaemon(true);
            t.start();
        }));
        l.add(safe("self/main-first").observes("main-is-1").init(() -> {
            mainSelf();
            proc("p", VerdictCases::goodCalls);
        }));
        l.add(safe("self/main-after-spawn").observes("main-is-1", "main-is-1").init(() -> {
            proc("p", VerdictCases::goodCalls);
            mainSelf();
            proc("q", VerdictCases::goodCalls);
            mainSelf();
        }));
        l.add(safe("self/each-process").iterations(2).observes("own-2", "own-3", "own-4").init(() -> {
            for (long i = 2; i <= 4; i++) {
                long own = i;
                proc("p" + i, () -> {
                    for (int j = 0; j < 3; j++) {
                        long id = MpProcess.self().raw();
                        obs(id == own ? "own-" + id : BAD + "id-" + id + "-in-" + own);
                        Nondet.chooseIndex(2);
                    }
                });
            }
        }));
        return l;
    }

    private static void foreignSelf() {
        long id;
        try {
            id = MpProcess.self().raw();
        } catch (Throwable t) {
            obs("no-id");
            return;
        }
        obs(BAD + "a-foreign-thread-got-id-" + id);
    }

    private static void mainSelf() {
        long id;
        try {
            id = MpProcess.self().raw();
        } catch (Throwable t) {
            obs(BAD + "main-refused");
            return;
        }
        obs(id == 1L ? "main-is-1" : BAD + "main-got-id-" + id);
    }

    // ------------------------------------------------------------------ ENDING and EXHAUST

    static List<LifecycleCase> endings() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(unknown("ending/at-the-first-question", "ENGINE").fault("END_AT_FIRST").init(one(() -> {
            obs(BAD + "body-ran");
            throw new AssertionError();
        })));
        l.add(unknown("ending/at-the-first-question-of-iteration-2", "ENGINE").iterations(3)
                .fault("END_AT_FIRST_OF_SECOND").observes("body").init(one(() -> obs("body"))));
        l.add(unknown("ending/one-process-waits", "ENGINE").fault("END_WHILE_WAITING").observes("body").init(() -> {
            proc("ends", () -> obs("body"));
            proc("waits", () -> {
                obs(BAD + "body-ran");
                throw new AssertionError();
            });
        }));
        return l;
    }

    static List<LifecycleCase> exhaustion() {
        return List.of(unknown("exhaustion/declared-and-went-on", "ENGINE", "INCOMPLETE").iterations(5)
                .fault("EXHAUSTED_NOT_THROWN").init(one(VerdictCases::goodCalls)));
    }

    // ------------------------------------------------------------------ BOUND

    static List<LifecycleCase> shortLimits() {
        return List.of(
                // 1 s and not 1 ms: the stall is in the constructor, which must be reached before the limit
                shortLimit("bound/setup-1s", new Limits(1_000, 30_000, 1), "STALL_CONSTRUCTOR"),
                shortLimit("bound/iteration-1ms", new Limits(30_000, 1, 1), "STALL_INIT_ITERATION"));
    }

    private static LifecycleCase shortLimit(String name, Limits limits, String fault) {
        LifecycleCase c = unknown(name, "TIME").fault(fault).init(one(VerdictCases::goodCalls));
        c.limits = limits;
        return c.driver(() -> {
            Result r = LifecycleAdapter.run(c);
            long[] ms = LifecycleBridge.stall();
            obs("after-stall-" + ms[0]);
            obs("after-latch-" + ms[1]);
            return r;
        });
    }

    // ------------------------------------------------------------------ CHOICE and KIND

    static List<LifecycleCase> choiceDeliveries() {
        List<LifecycleCase> l = new ArrayList<>();
        for (String f : List.of("CHOICE_NULL", "CHOICE_EQUAL", "CHOICE_BEFORE", "CHOICE_NO_COMMIT")) {
            secondCall(l, f, "DELIVERY", () -> Nondet.chooseIndex(2));
        }
        return l;
    }

    static List<LifecycleCase> wrongKinds() {
        List<LifecycleCase> l = new ArrayList<>();
        // JMC tells the run that the engine has not answered, before the call fails.
        secondCall(l, "WRONG_TYPE_CHOICE", "REFUSED", () -> Nondet.chooseIndex(2));
        l.forEach(c -> c.detail("ND_EVENT is not supported by the configured strategy (no PrimitiveValue came back;"));
        List<LifecycleCase> receives = new ArrayList<>();
        secondCall(receives, "WRONG_TYPE_RECEIVE", "REFUSED", () -> Channel.recv(M));
        receives.forEach(c -> c.detail("MP_RECV_REQUEST_EVENT is not supported by the configured strategy (no"
                + " MpDeliveryValue came back;"));
        l.addAll(receives);
        secondCall(l, "BOTTOM_RECEIVE", "TOOL", () -> Channel.recv(M));
        return l;
    }

    /** The fault hits the second call. */
    private static void secondCall(List<LifecycleCase> l, String fault, String reason, Code call) {
        for (Then then : List.of(Then.ASSERT, Then.RETURN)) {
            l.add(unknown("answer/" + fault + "/" + then, reason).fault(fault).observes("first-call", "call-failed")
                    .init(one(() -> {
                        Tid me = MpProcess.self();
                        for (int i = 0; i < 3; i++) {
                            Channel.send(M, me, new Msg(i));
                        }
                        call.run();
                        obs("first-call");
                        VerdictCases.swallow(call);
                        if (then == Then.ASSERT) {
                            throw new AssertionError("after a wrong answer");
                        }
                    })));
        }
    }

    // ------------------------------------------------------------------ WAIT

    static List<LifecycleCase> brokenChoice() {
        List<LifecycleCase> l = new ArrayList<>();
        for (boolean interrupt : new boolean[] {true, false}) {
            for (Then then : List.of(Then.ASSERT, Then.RETURN, Then.SEND, Then.LOOP)) {
                String n = "wait/" + (interrupt ? "interrupted-" : "completed-") + "choice/" + then;
                LifecycleCase c;
                if (!interrupt) {
                    c = unknown(n, "DELIVERY");
                } else if (then == Then.LOOP) {
                    // chosen without a pending future: see VerdictCases.broken
                    c = unknown(n, "SCHEDULER", "CLEANUP", "TOOL", "DELIVERY");
                } else {
                    c = unknown(n, "TOOL", "CALLER");
                }
                c.limits = VerdictCases.SHORT_DRAIN;
                c.maxMs = LifecycleCase.PROMPT_MS + 2 * VerdictCases.SHORT_DRAIN.drain();
                l.add(c.fault((interrupt ? "INTERRUPT_" : "COMPLETE_") + "CHOICE").observes("call-failed")
                        .init(withBystander(() -> {
                            VerdictCases.swallow(() -> Nondet.chooseIndex(2));
                            LifecycleBridge.acted();
                            switch (then) {
                                case ASSERT -> throw new AssertionError("after a broken wait");
                                case SEND -> Channel.send(M, Tid.of(2), new Msg(2));
                                case LOOP -> LifecycleObs.loopForever();
                                default -> { }
                            }
                        })));
            }
        }
        // UNKNOWN is allowed as well: an end with an open choice is an error of the engine, since it can be answered
        l.add(neverUnsafe("wait/interrupted-choice/late").iterations(2).stuck().fault("INTERRUPT_CHOICE_LATE")
                .init(() -> {
                    int resets = LifecycleBridge.resets();
                    AtomicBoolean once = new AtomicBoolean(true);
                    TaskManager.setWakeHookForTesting(id -> {
                        if (id == 2 && LifecycleBridge.breaking() && once.compareAndSet(true, false)) {
                            hold("reset", () -> LifecycleBridge.resets() > resets || LifecycleBridge.latched());
                        }
                    });
                    withBystander(() -> {
                        try {
                            Nondet.chooseIndex(2);
                        } catch (Throwable t) {
                            throw new AssertionError("after a broken wait", t);
                        }
                    }).run();
                }));
        return l;
    }

    /** The victim, and a process whose step breaks the victim's wait: the victim's own step ends before that wait. */
    private static Runnable withBystander(Code victim) {
        return () -> {
            proc("p", victim);
            proc("bystander", () -> Channel.send(M, MpProcess.self(), new Msg(1)));
        };
    }

    static List<LifecycleCase> brokenFirstYield() {
        List<LifecycleCase> l = new ArrayList<>();
        Runnable program = one(() -> {
            obs(BAD + "body-ran");
            throw new AssertionError();
        });
        l.add(unknown("wait/interrupted-first-yield", "HARNESS", "TOOL", "DELIVERY").fault("INTERRUPT_START")
                .init(program));
        l.add(unknown("wait/completed-first-yield", "DELIVERY").fault("COMPLETE_START").init(program));
        return l;
    }

    // ------------------------------------------------------------------ direct entry in init (L28)

    static List<LifecycleCase> directInInit() {
        List<LifecycleCase> l = new ArrayList<>();
        directInInit(l, "start", MpThread::start);
        directInInit(l, "join1", t -> t.join1());
        directInInit(l, "run", MpThread::run);
        return l;
    }

    private interface Use {
        void of(MpThread t) throws Throwable;
    }

    /** The initialiser of the second iteration uses the process object that the first one's body has kept. */
    private static void directInInit(List<LifecycleCase> l, String name, Use use) {
        AtomicReference<MpThread> kept = new AtomicReference<>();
        l.add(unknown("init/direct-" + name, "DIRECT_ENTRY").iterations(2).observes("kept", "threw").init(() -> {
            if (kept.get() != null) {
                try {
                    use.of(kept.get());
                    obs(BAD + "direct-use-returned");
                } catch (Throwable t) {
                    obs("threw");
                }
            }
            proc("p", () -> {
                kept.set(LifecycleAccess.current());
                obs("kept");
            });
        }));
    }

    // ------------------------------------------------------------------ CLOSURE

    static List<LifecycleCase> closure() {
        List<LifecycleCase> l = new ArrayList<>();
        for (Then then : List.of(Then.RETURN, Then.SEND, Then.ASSERT)) {
            CountDownLatch verdictGiven = new CountDownLatch(1);
            AtomicReference<Thread> thread = new AtomicReference<>();
            LifecycleCase c = unknown("closure/body-ends-after-the-verdict/" + then, "TIME")
                    .endsByLimit(ITERATION, ITERATION.iteration()).observes("thread-ended").init(one(() -> {
                        thread.set(Thread.currentThread());
                        verdictGiven.await();
                        if (then == Then.SEND) {
                            VerdictCases.swallow(() -> Channel.send(M, Tid.of(2), new Msg(1)));
                        }
                        if (then != Then.RETURN) {
                            throw new AssertionError("after the verdict");
                        }
                    }));
            c.maxMs += 10_000;
            l.add(c.driver(() -> {
                Result r = LifecycleAdapter.run(c);
                int calls = LifecycleBridge.engineCalls();
                verdictGiven.countDown();
                thread.get().join(5_000);
                obs(thread.get().isAlive() ? BAD + "thread-lives" : "thread-ended");
                if (LifecycleBridge.engineCalls() != calls) {
                    obs(BAD + "engine-reached-after-closure");
                }
                return r;
            }));
        }
        callbacks(l, safe("closure/callbacks-after-safe").init(one(VerdictCases::goodCalls)));
        callbacks(l, unsafe("closure/callbacks-after-unsafe", AssertionError.class).init(one(() -> {
            throw new AssertionError();
        })));
        callbacks(l, unknown("closure/callbacks-after-unknown", "TOOL").init(one(() ->
                VerdictCases.swallow(() -> Channel.recv(null)))));
        return l;
    }

    private static void callbacks(List<LifecycleCase> l, LifecycleCase c) {
        l.add(c.driver(() -> {
            Result r = LifecycleAdapter.run(c);
            LifecycleBridge.callbacksAfterClosure().forEach(s -> obs(BAD + s));
            return r;
        }));
    }

    // ------------------------------------------------------------------ REUSE

    static List<LifecycleCase> reuse() {
        return List.of(unknown("once/after-a-run-that-failed-before-the-setup").observes("refused").driver(() -> {
            Result first = LifecycleAdapter.run(safe("inner").fault("CONSTRUCTOR_THROWS")
                    .init(() -> obs(BAD + "init-ran")));
            if (JmcRuntime.strategy() != null) {
                obs(BAD + "the-setup-was-reached");
            }
            try {
                LifecycleAdapter.run(safe("inner").init(() -> obs(BAD + "second-run-ran")));
                obs(BAD + "second-run-accepted");
            } catch (IllegalStateException e) {
                obs("refused");
            }
            return first;
        }));
    }

    // ------------------------------------------------------------------ RACES

    static List<LifecycleCase> races() {
        List<LifecycleCase> l = new ArrayList<>();
        for (String site : List.of("END", "CHOICE", "TEARDOWN")) {
            Limits limits = site.equals("TEARDOWN") ? TEARDOWN : ITERATION;
            long limit = site.equals("TEARDOWN") ? limits.drain() : limits.iteration();
            race(l, site, limits, limit, V.SAFE, "RACE_" + site, null, VerdictCases::goodCalls);
        }
        race(l, "FAILURE", ITERATION, ITERATION.iteration(), V.UNSAFE, null, LifecycleBridge::awaitOverdue, () -> {
            throw new AssertionError("at the limit");
        });
        LifecycleCase c = unknown("race/FAILURE/after-the-latch", "TIME")
                .endsByLimit(ITERATION, ITERATION.iteration()).init(one(() -> {
                    LifecycleBridge.awaitLatch();
                    throw new AssertionError("after the limit");
                }));
        l.add(c);
        return l;
    }

    private static void race(List<LifecycleCase> l, String site, Limits limits, long limit, V otherwise, String fault,
                             Code before, Code body) {
        Runnable init = one(() -> {
            if (before != null) {
                before.run();
            }
            body.run();
        });
        for (int i = 1; i <= 5; i++) {
            LifecycleCase c = unknown("race/" + site + "/at-the-limit-" + i, "TIME").endsByLimit(limits, limit)
                    .init(init).fault(fault == null ? null : fault + "_OVERDUE");
            c.verdicts = Set.of(V.UNKNOWN, otherwise);
            l.add(c);
        }
        if (fault != null) {
            l.add(unknown("race/" + site + "/after-the-latch", "TIME").endsByLimit(limits, limit).init(init)
                    .fault(fault + "_LATCHED"));
        }
    }
}
