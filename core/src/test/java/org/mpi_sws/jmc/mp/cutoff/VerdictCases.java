package org.mpi_sws.jmc.mp.cutoff;

import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.neverUnsafe;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.safe;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.unknown;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.unsafe;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.BAD;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.hold;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.obs;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.sleep;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.LifecycleAccess;
import org.mpi_sws.jmc.api.mp.Monitors;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.MpThread;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.mp.Visibility;
import org.mpi_sws.jmc.api.mp.sync.Mutex;
import org.mpi_sws.jmc.api.symbolic.bool.JmcBooleanFormula;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.checker.exceptions.JmcUnsupportedFeatureException;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.ForgedExit;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.ForgedExitAssertion;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.HostileAssertion;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.HostileBlocked;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.HostileHalt;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.HostileState;
import org.mpi_sws.jmc.mp.cutoff.HostileThrowables.Mode;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.TaskManager;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.io.IOException;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * Programs and expected verdicts of the failure protocol (DESIGN-A.md 4.5, commit 4), derived by hand from the design
 * before the implementation was read. A program is an initialiser; main is task 1, the processes are 2, 3, ... in
 * creation order; the test strategy runs the least id that can run and has one FIFO queue for each destination, so
 * every program here has one execution. Only the entry points and {@code JmcAssert} are JMC's; a program may break the
 * assumption (B) of 4.5 only where the design names the reaction.
 *
 * <pre>
 * R  Rules used. (r1) A call sets callOpen first and clears it last, on a normal return only; a call that begins with
 *    callOpen set sets callFailed for ever. (r2) BodyEnd is TOOL if either mark is set, also after a normal return.
 *    (r3) First match: TOOL, LEFTOVER, CONTROL, THREW, RETURNED. (r4) THREW: a declared kind is UNSAFE, another one is
 *    UNKNOWN(UNDECLARED_FAILURE). (r5) A refusal latches UNKNOWN before anything else; the first latch wins.
 *    (r6) What a process does after the end of its iteration was decided counts for nothing.
 *
 * NORMAL   every entry used correctly: no mark stays, so SAFE (r1, r2)
 * GENUINE  a declared failure leaves the body, no call ever failed: UNSAFE with the class of the failure (r4)
 * KINDS    another kind: UNKNOWN(UNDECLARED_FAILURE); the same kind, or a superclass, in Options.failures: UNSAFE.
 *          VirtualMachineError and the Halt exceptions are CONTROL, tested before the declared kinds (r3)
 * OUTSIDE  an error of the program's own arguments, before the bracket (null visibility, null type, bound 0, a list
 *          that throws): no mark, so the assertion failure that follows is genuine: UNSAFE
 * INSIDE   a null argument inside the bracket: marked. The program swallows it and then fails an assertion, returns,
 *          or first makes good calls: UNKNOWN(TOOL) each. The good calls clear callOpen, so callFailed is needed
 * TRACE    the stack trace and the cause of the failure do not matter: UNSAFE without, UNKNOWN(TOOL) with a failed call
 * HOSTILE  no method of the throwable is called: the verdict is that of the class, at once
 * CONTROL  the engine's own signals, thrown by the program: UNKNOWN(CONTROL); a forged ThreadExit: UNKNOWN(LEFTOVER)
 * WAIT     the wait of a request is interrupted, or its future is completed from outside, and the call fails:
 *          UNKNOWN each; more at {@link #broken}
 * REFUSED  await in a process, creation or start by a process, runMain, direct use of MpThread, symbolic assertion,
 *          foreign events, a call from a thread that JMC did not start: UNKNOWN each, also if swallowed
 * </pre>
 *
 * <p>In WAIT the wrong caller may also be seen first, since the process is still held when its FINISH arrives; there
 * the reason is one of two.
 */
final class VerdictCases {

    static final CommunicationModel M = CommunicationModel.ASYN;

    record Msg(int n) implements MpMessage {}

    private VerdictCases() {}

    /** Code of the program that may throw anything. */
    interface Code {
        void run() throws Throwable;
    }

    @SuppressWarnings("unchecked")
    static <T extends Throwable> void sneaky(Throwable t) throws T {
        throw (T) t;
    }

    /** Runs the code; its throwable goes on unchanged, also a checked one. */
    static void raw(Code c) {
        try {
            c.run();
        } catch (Throwable t) {
            VerdictCases.<RuntimeException>sneaky(t);
        }
    }

    /** Starts a process whose thread is noted; its body is {@code c}. */
    static MpProcess.Handle proc(String role, Code c) {
        return MpProcess.spawn(role, () -> {
            LifecycleObs.processThread();
            raw(c);
        });
    }

    /** One process. */
    static Runnable one(Code c) {
        return () -> proc("p", c);
    }

    /** A send to itself and the receive of it: two good requests, with the right answer. */
    static void goodCalls() {
        Tid me = MpProcess.self();
        Channel.send(M, me, new Msg(7));
        if (!Channel.recv(M).equals(new Msg(7))) {
            obs(BAD + "wrong-message");
        }
    }

    /** Runs a call that must fail, and swallows the failure. */
    static void swallow(Code c) {
        try {
            c.run();
        } catch (Throwable t) {
            obs("call-failed");
            return;
        }
        obs(BAD + "call-returned");
    }

    // ------------------------------------------------------------------ NORMAL

    static List<LifecycleCase> normal() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(ok("send-recv", VerdictCases::goodCalls));
        l.add(ok("recv-forms", () -> {
            Tid me = MpProcess.self();
            for (int i = 0; i < 6; i++) {
                Channel.send(M, Visibility.INVISIBLE, me, new Msg(i));
            }
            Predicate<MpMessage> any = m -> true;
            require(Channel.recv(M, any).equals(new Msg(0)));
            require(Channel.recv(M, Visibility.INVISIBLE).equals(new Msg(1)));
            require(Channel.recv(M, Visibility.INVISIBLE, any).equals(new Msg(2)));
            require(Channel.recv(M, Visibility.INVISIBLE, Msg.class).n() == 3);
            require(Channel.recv(M, Msg.class).n() == 4);
            require(Channel.recv(M, Msg.class, m -> m.n() == 5).n() == 5);
        }));
        l.add(ok("tryRecv-forms", () -> {
            Tid me = MpProcess.self();
            // a non-blocking receive may miss: only the type of the answer is required
            Channel.send(M, me, new Msg(1));
            Optional<MpMessage> a = Channel.tryRecv(M);
            Optional<Msg> b = Channel.tryRecv(M, Msg.class);
            Optional<Msg> c = Channel.tryRecv(M, Visibility.INVISIBLE, Msg.class, m -> false);
            require(c.isEmpty() && (a.isEmpty() || b.isEmpty()));
        }));
        l.add(ok("choices", () -> {
            require(Nondet.chooseIndex(1) == 0);
            int i = Nondet.chooseIndex(3);
            require(i >= 0 && i < 3);
            require(List.of("a", "b").contains(Nondet.choose(List.of("a", "b"))));
            Nondet.chooseBoolean();
        }));
        l.add(ok("assume-true", () -> MpProcess.assume(true)));
        l.add(ok("self", () -> {
            // the only process is task 2
            require(MpProcess.self().raw() == 2L);
            goodCalls();
            require(MpProcess.self().raw() == 2L);
        }));
        l.add(ok("checkpoint", () -> {
            MpProcess.checkpoint(null);
            goodCalls();
            MpProcess.checkpoint(new Msg(1));
        }));
        l.add(ok("no-event", () -> { }));
        l.add(ok("assert-true", () -> {
            JmcAssert.check(true);
            JmcAssert.check(true, "m");
        }));
        l.add(safe("normal/create-start-tid").observes("body-done").init(() -> {
            MpProcess.Pending a = MpProcess.create("a");
            MpProcess.Pending b = MpProcess.create("b");
            Tid ta = a.tid();
            b.start(() -> Channel.send(M, ta, new Msg(3)));
            MpProcess.Handle h = a.start(() -> {
                require(Channel.recv(M).equals(new Msg(3)));
                // reads of a process object made by the initialiser
                require(b.tid().equals(Tid.of(3)));
                obs("body-done");
            });
            require(h.tid().equals(ta));
        }));
        // assume(false) is never answered, also under a handler for everything: a stuck process, no failure
        l.add(safe("normal/assume-false").stuck().observes("before").init(one(() -> {
            obs("before");
            MpProcess.assume(false);
            obs(BAD + "after-assume");
        })));
        // assume(false) sends and receives nothing, so it has no model that could differ from that of the program
        l.add(safe("normal/assume-false-after-calls").stuck().observes("before").init(one(() -> {
            goodCalls();
            obs("before");
            MpProcess.assume(false);
            obs(BAD + "after-assume");
        })));
        l.add(safe("normal/assume-false-before-calls-of-another").stuck().observes("calls-done").init(() -> {
            proc("assumes", () -> MpProcess.assume(false));
            proc("calls", () -> {
                goodCalls();
                obs("calls-done");
            });
        }));
        // a failure that the program catches itself is not a failure
        l.add(ok("caught-own-assertion", () -> {
            try {
                throw new AssertionError("own");
            } catch (AssertionError e) {
                goodCalls();
            }
        }));
        l.add(ok("caught-JmcAssert", () -> {
            try {
                JmcAssert.check(false);
            } catch (AssertionError e) {
                goodCalls();
            }
        }));
        return l;
    }

    private static LifecycleCase ok(String name, Code c) {
        return safe("normal/" + name).observes("body-done").init(one(() -> {
            c.run();
            obs("body-done");
        }));
    }

    /** A wrong result of JMC inside a program is noted, not thrown: a throw would become a verdict. */
    static void require(boolean condition) {
        if (!condition) {
            obs(BAD + "wrong-result-line-" + new Throwable().getStackTrace()[1].getLineNumber());
        }
    }

    // ------------------------------------------------------------------ GENUINE and KINDS

    static class MyAssertion extends AssertionError {
        private static final long serialVersionUID = 1L;
    }

    static List<LifecycleCase> genuine() {
        List<LifecycleCase> l = new ArrayList<>();
        Class<AssertionError> ae = AssertionError.class;
        l.add(unsafe("genuine/before-first-event", ae).init(one(() -> {
            throw new AssertionError();
        })));
        l.add(unsafe("genuine/after-calls", ae).init(one(() -> {
            goodCalls();
            Nondet.chooseIndex(2);
            goodCalls();
            throw new AssertionError("genuine");
        })));
        l.add(unsafe("genuine/JmcAssert", ae).init(one(() -> {
            goodCalls();
            JmcAssert.check(false);
        })));
        l.add(unsafe("genuine/JmcAssert-message", ae).init(one(() -> JmcAssert.check(false, "text"))));
        // the child JVM runs with -ea
        l.add(unsafe("genuine/assert-statement", ae).init(one(() -> {
            assert MpProcess.self().raw() == 0L;
        })));
        l.add(unsafe("genuine/subclass", MyAssertion.class).init(one(() -> {
            throw new MyAssertion();
        })));
        l.add(unsafe("genuine/in-finally-of-normal-body", ae).init(one(() -> {
            try {
                goodCalls();
            } finally {
                assertFails();
            }
        })));
        l.add(unsafe("genuine/after-caught-own-exception", ae).init(one(() -> {
            try {
                throw new IllegalStateException("own");
            } catch (IllegalStateException e) {
                throw new AssertionError(e);
            }
        })));
        // 2 is stuck for ever and its cleanup loops; 3 fails first, and the first latch wins. The run may wait for the
        // cleanup, up to the limits, so only the bound is required.
        l.add(unsafe("genuine/other-process-never-ends", ae)
                .endsByLimit(new LifecycleCase.Limits(30_000, 20_000, 1_500), 0).init(() -> {
                    proc("stuck", () -> {
                        try {
                            Channel.recv(M);
                        } finally {
                            LifecycleObs.loopForever();
                        }
                    });
                    proc("fails", () -> {
                        throw new AssertionError();
                    });
                }));
        // only the last of three iterations fails
        AtomicInteger runs = new AtomicInteger();
        l.add(unsafe("genuine/last-iteration", ae).iterations(3).init(one(() -> {
            if (runs.incrementAndGet() == 3) {
                throw new AssertionError();
            }
        })));
        return l;
    }

    private static void assertFails() {
        throw new AssertionError("in finally");
    }

    static List<LifecycleCase> kinds() {
        List<LifecycleCase> l = new ArrayList<>();
        Code state = () -> {
            goodCalls();
            throw new IllegalStateException("program");
        };
        String undeclared = "UNDECLARED_FAILURE";
        LifecycleCase u = unknown("kinds/undeclared", undeclared).init(one(state));
        u.failureClass = IllegalStateException.class.getName();
        l.add(u);
        l.add(unsafe("kinds/declared", IllegalStateException.class).failures(IllegalStateException.class)
                .init(one(state)));
        l.add(unsafe("kinds/declared-superclass", IllegalStateException.class).failures(RuntimeException.class)
                .init(one(state)));
        l.add(unknown("kinds/declared-subclass-only", undeclared).failures(IllegalArgumentException.class)
                .init(one(state)));
        l.add(unsafe("kinds/assertion-stays-declared", AssertionError.class).failures(IllegalStateException.class)
                .init(one(() -> {
                    throw new AssertionError();
                })));
        l.add(unknown("kinds/checked-undeclared", undeclared).init(one(() -> {
            throw new IOException("program");
        })));
        l.add(unsafe("kinds/checked-declared", IOException.class).failures(IOException.class).init(one(() -> {
            throw new IOException("program");
        })));
        l.add(unknown("kinds/stack-overflow", "CONTROL").init(one(() -> {
            throw new StackOverflowError();
        })));
        // CONTROL is matched before the declared kinds
        l.add(unknown("kinds/declared-Error-stack-overflow", "CONTROL").failures(Error.class).init(one(() -> {
            throw new StackOverflowError();
        })));
        l.add(unknown("kinds/declared-Halt", "CONTROL").failures(RuntimeException.class).init(one(() -> {
            throw HaltExecutionException.error("forged");
        })));
        // the first failure is of no declared kind; the assertion of process 3 comes too late
        l.add(unknown("kinds/undeclared-then-assertion", undeclared).init(() -> {
            proc("a", state);
            proc("b", () -> {
                throw new AssertionError();
            });
        }));
        return l;
    }

    // ------------------------------------------------------------------ OUTSIDE and INSIDE

    static List<LifecycleCase> outside() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(outside("null-visibility-send", () -> Channel.send(M, null, Tid.of(2), new Msg(1))));
        l.add(outside("null-visibility-recv", () -> Channel.recv(M, (Visibility) null)));
        l.add(outside("null-visibility-tryRecv", () -> Channel.tryRecv(M, (Visibility) null)));
        l.add(outside("null-type-recv", () -> Channel.recv(M, (Class<Msg>) null)));
        l.add(outside("null-type-tryRecv", () -> Channel.tryRecv(M, (Class<Msg>) null)));
        l.add(outside("bound-0", () -> Nondet.chooseIndex(0)));
        l.add(outside("bound-negative", () -> Nondet.chooseIndex(-1)));
        l.add(outside("choose-null", () -> Nondet.choose(null)));
        l.add(outside("choose-empty", () -> Nondet.choose(List.of())));
        l.add(outside("choose-size-throws", () -> Nondet.choose(new BadList(true))));
        // the index was chosen by a completed call; then the program's own get throws
        l.add(outside("choose-get-throws", () -> Nondet.choose(new BadList(false))));
        return l;
    }

    /** A list of two elements whose size or get throws. */
    static final class BadList extends AbstractList<Integer> {
        private final boolean size;

        BadList(boolean size) {
            this.size = size;
        }

        @Override
        public Integer get(int i) {
            throw new IllegalStateException("get");
        }

        @Override
        public int size() {
            if (size) {
                throw new IllegalStateException("size");
            }
            return 2;
        }

        @Override
        public boolean isEmpty() {
            return size() == 0;
        }
    }

    private static LifecycleCase outside(String name, Code call) {
        return unsafe("outside/" + name, AssertionError.class).observes("call-failed").init(one(() -> {
            goodCalls();
            swallow(call);
            throw new AssertionError();
        }));
    }

    /** The calls that fail inside their bracket, without help. */
    static List<LifecycleCase> inside() {
        List<LifecycleCase> l = new ArrayList<>();
        inside(l, "send-null-model", () -> Channel.send(null, Tid.of(2), new Msg(1)));
        inside(l, "send-null-dst", () -> Channel.send(M, null, new Msg(1)));
        inside(l, "send-null-value", () -> Channel.send(M, Tid.of(2), null));
        inside(l, "recv-null-model", () -> Channel.recv(null));
        inside(l, "recv-null-guard", () -> Channel.recv(M, (Predicate<MpMessage>) null));
        inside(l, "tryRecv-null-model", () -> Channel.tryRecv(null));
        inside(l, "tryRecv-null-guard", () -> Channel.tryRecv(M, (Predicate<MpMessage>) null));
        inside(l, "spawn-null-body", () -> MpProcess.spawn("x", null));
        inside(l, "spawnDaemon-null-body", () -> MpProcess.spawnDaemon(null));
        inside(l, "create-null-role", () -> MpProcess.create(null));
        return l;
    }

    private static void inside(List<LifecycleCase> l, String name, Code call) {
        String n = "inside/" + name;
        l.add(tool(n + "/assert", () -> {
            swallow(call);
            throw new AssertionError();
        }));
        l.add(tool(n + "/return", () -> swallow(call)));
        l.add(tool(n + "/good-local-call-then-assert", () -> {
            goodCalls();
            goodCalls();
            goodCalls();
            swallow(call);
            MpProcess.self();
            throw new AssertionError();
        }));
    }

    private static LifecycleCase tool(String name, Code c) {
        return unknown(name, "TOOL").observes("call-failed").init(one(c));
    }

    /** More shapes of a swallowed failure, with one failing call. */
    static List<LifecycleCase> shapes() {
        List<LifecycleCase> l = new ArrayList<>();
        Code bad = () -> Channel.send(M, null, new Msg(1));
        l.add(tool("shapes/not-swallowed-by-handler", () -> {
            try {
                bad.run();
            } catch (NullPointerException e) {
                obs("call-failed");
                throw new AssertionError(e);
            }
        }));
        l.add(tool("shapes/in-finally-after-own-assertion", () -> {
            try {
                throw new AssertionError("own");
            } finally {
                swallow(bad);
            }
        }));
        l.add(tool("shapes/twice", () -> {
            swallow(bad);
            swallow(bad);
            throw new AssertionError();
        }));
        l.add(tool("shapes/then-good-request", () -> {
            swallow(bad);
            goodCalls();
            throw new AssertionError();
        }));
        // the next event of the process shows it, also if the process never ends
        l.add(tool("shapes/then-stuck", () -> {
            swallow(bad);
            Channel.recv(M);
        }));
        l.add(tool("shapes/then-checkpoint", () -> {
            swallow(bad);
            MpProcess.checkpoint(1);
            throw new AssertionError();
        }));
        return l;
    }

    // ------------------------------------------------------------------ TRACE

    static List<LifecycleCase> traces() {
        StackTraceElement engine = new StackTraceElement("org.mpi_sws.jmc.runtime.JmcRuntime", "wait",
                "JmcRuntime.java", 317);
        StackTraceElement channel = new StackTraceElement("org.mpi_sws.jmc.api.mp.Channel", "recv",
                "Channel.java", 190);
        StackTraceElement program = new StackTraceElement("com.example.Server", "loop", "Server.java", 3);
        List<LifecycleCase> l = new ArrayList<>();
        trace(l, "engine-looking", new StackTraceElement[] {engine, channel, program}, null);
        trace(l, "empty", new StackTraceElement[0], null);
        trace(l, "program-looking", new StackTraceElement[] {program}, null);
        trace(l, "copied-with-tool-cause", HaltExecutionException.error("x").getStackTrace(),
                HaltExecutionException.error("Failed to wait"));
        return l;
    }

    private static void trace(List<LifecycleCase> l, String name, StackTraceElement[] trace, Throwable cause) {
        Code forged = () -> {
            AssertionError e = new AssertionError("m", cause);
            e.setStackTrace(trace);
            throw e;
        };
        l.add(unsafe("trace/" + name + "/no-failed-call", AssertionError.class).init(one(() -> {
            goodCalls();
            forged.run();
        })));
        l.add(tool("trace/" + name + "/failed-call", () -> {
            swallow(() -> Channel.recv(null));
            forged.run();
        }));
    }

    // ------------------------------------------------------------------ HOSTILE and CONTROL

    static List<LifecycleCase> hostile(Mode mode, LifecycleCase.Debug debug) {
        String n = "hostile/" + mode + (debug == LifecycleCase.Debug.OFF ? "" : "-debug-" + debug) + "/";
        List<LifecycleCase> l = new ArrayList<>();
        l.add(unsafe(n + "assertion", HostileAssertion.class).init(one(() -> {
            goodCalls();
            throw new HostileAssertion(mode);
        })));
        LifecycleCase u = unknown(n + "undeclared", "UNDECLARED_FAILURE").init(one(() -> {
            throw new HostileState(mode);
        }));
        u.failureClass = HostileState.class.getName();
        l.add(u);
        l.add(unsafe(n + "declared", HostileState.class).failures(IllegalStateException.class).init(one(() -> {
            throw new HostileState(mode);
        })));
        l.add(unknown(n + "re-execution", "CONTROL").init(one(() -> {
            throw new HostileHalt(mode);
        })));
        l.add(unknown(n + "blocked", "CONTROL").init(one(() -> {
            throw new HostileBlocked(mode);
        })));
        l.add(unknown(n + "after-failed-call", "TOOL").init(one(() -> {
            swallow(() -> Channel.recv(null));
            throw new HostileAssertion(mode);
        })));
        l.add(unknown(n + "in-init", "INIT_FAILED").init(() -> {
            throw new HostileAssertion(mode);
        }));
        l.forEach(c -> c.debug(debug));
        return l;
    }

    static List<LifecycleCase> control() {
        List<LifecycleCase> l = new ArrayList<>();
        control(l, "re-execution", HaltExecutionException::reexecutionNeeded);
        control(l, "execution-ok", HaltExecutionException::ok);
        control(l, "execution-error", () -> HaltExecutionException.error("forged"));
        control(l, "task-blocked", () -> HaltTaskException.blocked(2L));
        control(l, "main-blocked", () -> HaltTaskException.blocked(1L));
        control(l, "checker-ok", HaltCheckerException::ok);
        control(l, "checker-timeout", HaltCheckerException::timeout);
        l.add(unknown("control/forged-exit", "LEFTOVER", "CONTROL").init(one(() -> {
            throw new ForgedExit();
        })));
        l.add(unknown("control/forged-exit-assertion", "LEFTOVER", "CONTROL").init(one(() -> {
            goodCalls();
            throw new ForgedExitAssertion();
        })));
        // the forged epoch makes every later call leave the process: seen as a leftover without evidence, or as a call
        // that failed
        l.add(unknown("control/newEpoch-return", "LEFTOVER").init(one(MpThread::newEpoch)));
        l.add(unknown("control/newEpoch-assert", "LEFTOVER", "TOOL").init(one(() -> {
            MpThread.newEpoch();
            throw new AssertionError();
        })));
        l.add(unknown("control/newEpoch-send", "LEFTOVER", "TOOL").init(one(() -> {
            MpThread.newEpoch();
            goodCalls();
        })));
        return l;
    }

    private static void control(List<LifecycleCase> l, String name, java.util.function.Supplier<Throwable> t) {
        l.add(unknown("control/" + name, "CONTROL").init(one(() -> {
            goodCalls();
            throw t.get();
        })));
    }

    // ------------------------------------------------------------------ WAIT

    /** What the victim does after its call. ASSERT: fails if the call threw, as in L13; FAIL: fails in every case. */
    enum Then { ASSERT, RETURN, SEND, LOOP, FAIL }

    static final LifecycleCase.Limits SHORT_DRAIN = new LifecycleCase.Limits(30_000, 30_000, 1_500);

    /**
     * The victim waits in a request. Another process runs meanwhile, so the scheduler does nothing: it breaks the wait,
     * and goes on when the victim has acted. The model has no such failure, so never UNSAFE. The victim of a receive is
     * process 2 and the receive has no message; the victim of a send is 3, and its message lets process 2 run first.
     *
     * <p>Scheduler. A victim that was interrupted in a send and then raises no event is still held for the engine, with
     * nothing latched ("a swallowed failure whose iteration ends first", 4.5). When process 2 has ended, the victim is
     * the least id that can go on, so it is chosen; it has no pending future any more, so it cannot be resumed. This
     * makes the scheduling step fail. Revision 6 knows only the time limit here; the reason SCHEDULER, found within one
     * poll, is a later ruling of the lead. Bound: 1.5 s that process 2 sleeps, one poll, two times the drain limit, and
     * the slack; far below the iteration limit of 30 s. The victim of a receive has no message and is never chosen;
     * after a completed wait DELIVERY is latched first, and nothing is chosen.
     *
     * <p>Assumption (B). The cases {@code completed-} can be built only by a direct call of the runtime ({@code
     * JmcRuntime.terminate}), which (B) of 4.5 excludes; no correct program does this. They are kept because 4.5 names
     * a reaction.
     *
     * <p>Order in {@code late}. The runtime's hook for tests holds the victim between its wake-up and the end of its
     * wait, so no case rests on a sleep. A receive: until the iteration was reset; each iteration is then blocked, as
     * without the fault (4.5, "a swallowed failure whose iteration ends first"). A send: until the engine has chosen
     * the victim, the commit is written and the resumption is done; the other order, the victim first, is that of the
     * cases without {@code late}. If the scheduler works on meanwhile ({@code late}) and commits the answer of the
     * send, which is null, before the victim asks for the confirmation, then {@code confirm(null)} is true by its
     * definition in 4.5: null is the committed object. So the sentence on (U3), that {@code confirm} is false or the
     * wait throws, does not hold for a request whose answer is null. Lemma U does not use it: the call has then
     * returned the committed answer to the last request, as in a run without the fault, and what the body does next
     * is its own behaviour.
     *
     * <p>Correction after the first run. The body of {@code late} failed also after a normal return of the call. For a
     * send, which returns in the model, the program itself then has the failure, so UNSAFE was a correct verdict and
     * "never UNSAFE" a wrong derivation. Now it fails only if the call threw, which no send or receive of the model
     * does (this is the text of L13): never UNSAFE holds for each order of the threads. The former program is kept as
     * {@code late-fails-anyway}: UNSAFE or UNKNOWN, but not SAFE, since its failure is real.
     */
    static List<LifecycleCase> broken(boolean send, boolean interrupt) {
        List<LifecycleCase> l = new ArrayList<>();
        for (Then then : List.of(Then.ASSERT, Then.RETURN, Then.SEND, Then.LOOP)) {
            String n = "wait/" + (interrupt ? "interrupted-" : "completed-") + (send ? "send" : "recv") + "/" + then;
            LifecycleCase c;
            if (then == Then.LOOP) {
                // no further event of the victim: its iteration ends as blocked, and its thread never ends
                c = send && interrupt ? unknown(n, "CLEANUP", "TOOL", "DELIVERY", "SCHEDULER")
                        : unknown(n, "CLEANUP", "TOOL", "DELIVERY");
                shortDrain(c);
            } else if (interrupt) {
                c = unknown(n, "TOOL", "CALLER");
            } else {
                // the wait returns normally with null: only the confirmation of the delivery shows it
                c = unknown(n, "DELIVERY");
            }
            l.add(c.observes("call-failed").init(wait(send, interrupt, then, false)));
        }
        // the scheduler goes on before the victim acts
        l.add(shortDrain(neverUnsafe("wait/" + (interrupt ? "interrupted-" : "completed-") + (send ? "send" : "recv")
                + "/late").iterations(2).init(wait(send, interrupt, Then.ASSERT, true))));
        LifecycleCase late = l.get(l.size() - 1);
        if (!send) {
            // the receive has no message: each iteration ends as blocked, as without the fault
            late.stuck();
        } else if (interrupt) {
            // Two orders, which the hook cannot tell apart since it runs after the wait. If the victim looks before the
            // answer is committed, the wait throws. If the answer comes first, CompletableFuture.get returns it and
            // leaves the interrupt flag set: the call returned the committed answer to its request, as without the
            // fault, so SAFE is right.
            late.safeUnless("call-failed", "call-returned", "TOOL");
        }
        if (send && interrupt) {
            LifecycleCase c = unknown("wait/interrupted-send/scheduler-lost", "SCHEDULER").observes("call-failed")
                    .init(wait(true, true, Then.LOOP, false));
            c.limits = SHORT_DRAIN;
            c.bound = 1_500 + 50 + 2 * SHORT_DRAIN.drain();
            c.maxMs = c.bound + LifecycleCase.SLACK_MS;
            l.add(c);
            // The second order of the case above, forced for virtual threads: they have one carrier, and the breaker
            // keeps it from the interrupt to the commit, so the victim looks after the answer has come.
            LifecycleCase first = safe("wait/interrupted-send/answered-first");
            if (Boolean.getBoolean(LifecycleJvm.VIRTUAL)) {
                first.observes("call-returned", "call-returned");
            } else {
                first.safeUnless("call-failed", "call-returned", "TOOL");
            }
            l.add(shortDrain(first.iterations(2).init(wait(true, true, Then.ASSERT, true))
                    .jvmArgs("-Djdk.virtualThreadScheduler.parallelism=1",
                            "-Djdk.virtualThreadScheduler.maxPoolSize=1")));
        } else if (send) {
            LifecycleCase c = unknown("wait/completed-send/late-fails-anyway").iterations(2)
                    .init(wait(true, false, Then.FAIL, true));
            c.verdicts = EnumSet.of(LifecycleCase.V.UNSAFE, LifecycleCase.V.UNKNOWN);
            l.add(shortDrain(c));
        }
        return l;
    }

    /** The iteration limit stays 30 s, so a run that waits for it is outside the bound of 12 s. */
    private static LifecycleCase shortDrain(LifecycleCase c) {
        c.limits = SHORT_DRAIN;
        c.maxMs = LifecycleCase.PROMPT_MS + 2 * SHORT_DRAIN.drain();
        return c;
    }

    private static Runnable wait(boolean send, boolean interrupt, Then then, boolean late) {
        return () -> {
            AtomicReference<Thread> victim = new AtomicReference<>();
            AtomicBoolean acted = new AtomicBoolean();
            long victimId = send ? 3 : 2;
            AtomicBoolean held = new AtomicBoolean();
            int resets = LifecycleBridge.resets();
            TaskManager.setWakeHookForTesting(!late ? null : id -> {
                if (id == victimId && held.compareAndSet(true, false)) {
                    if (send) {
                        hold("commit", () -> LifecycleBridge.chosenAndResumed(victimId)
                                || LifecycleBridge.latched());
                    } else {
                        hold("reset", () -> LifecycleBridge.resets() > resets
                                || LifecycleBridge.latched());
                    }
                }
            });
            Code waits = () -> {
                victim.set(Thread.currentThread());
                boolean failed = false;
                try {
                    if (send) {
                        Channel.send(M, Tid.of(2), new Msg(1));
                    } else {
                        Channel.recv(M);
                    }
                    obs("call-returned");
                } catch (Throwable t) {
                    obs("call-failed");
                    failed = true;
                }
                acted.set(true);
                switch (then) {
                    case ASSERT -> {
                        if (failed) {
                            throw new AssertionError("after a broken wait");
                        }
                    }
                    case FAIL -> throw new AssertionError("fails in every case");
                    case SEND -> Channel.send(M, Tid.of(victimId), new Msg(2));
                    case LOOP -> LifecycleObs.loopForever();
                    default -> { }
                }
            };
            Code breaks = () -> {
                if (send) {
                    Channel.recv(M);
                }
                hold("victim-waits", () -> victim.get() != null
                        && victim.get().getState() == Thread.State.WAITING);
                held.set(late);
                if (interrupt) {
                    victim.get().interrupt();
                } else {
                    JmcRuntime.terminate(victimId);
                }
                if (!late) {
                    hold("victim-acted", acted::get);
                    sleep(1_500);
                }
            };
            if (send) {
                proc("breaks", breaks);
                proc("waits", waits);
            } else {
                proc("waits", waits);
                proc("breaks", breaks);
            }
        };
    }

    // ------------------------------------------------------------------ REFUSED

    /** Refusals inside a process: thrown on or not, and followed by an assertion failure that must not count. */
    static List<LifecycleCase> refusedInProcess() {
        List<LifecycleCase> l = new ArrayList<>();
        refused(l, "spawn", h -> MpProcess.spawn(() -> obs(BAD + "child-ran")));
        refused(l, "spawn-role", h -> MpProcess.spawn("c", () -> obs(BAD + "child-ran")));
        refused(l, "spawnDaemon", h -> MpProcess.spawnDaemon(() -> obs(BAD + "child-ran")));
        refused(l, "create", h -> MpProcess.create("c"));
        refused(l, "createDaemon", h -> MpProcess.createDaemon());
        refused(l, "await", h -> h.await());
        refused(l, "mutex", h -> Mutex.create());
        refused(l, "monitor-cd", h -> Monitors.sendNotified(M, Tid.of(2), new Msg(1), Tid.of(3)));
        refused(l, "daemon-start", h -> MpProcess.createDaemon().start(() -> obs(BAD + "child-ran")));
        l.add(unknown("refused/two-models", "REFUSED").observes("first-model").init(one(() -> {
            goodCalls();
            obs("first-model");
            Channel.send(CommunicationModel.P2P, MpProcess.self(), new Msg(1));
            obs(BAD + "second-model-accepted");
        })));
        return l;
    }

    private interface OnHandle {
        void run(MpProcess.Handle other) throws Throwable;
    }

    private static void refused(List<LifecycleCase> l, String name, OnHandle call) {
        for (boolean swallowed : new boolean[] {false, true}) {
            l.add(unknown("refused/" + name + (swallowed ? "/swallowed-then-assert" : "/plain")).init(() -> {
                MpProcess.Handle other = proc("other", () -> { });
                proc("p", () -> {
                    if (!swallowed) {
                        call.run(other);
                        return;
                    }
                    try {
                        call.run(other);
                    } catch (Throwable t) {
                        obs("refusal-thrown");
                    }
                    throw new AssertionError("after a refusal");
                });
            }));
        }
    }

    /** A process created by the initialiser and started by a process. */
    static List<LifecycleCase> startedByProcess() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(unknown("refused/start-by-process").init(() -> {
            MpProcess.Pending c = MpProcess.create("c");
            proc("p", () -> {
                swallow(() -> c.start(() -> obs(BAD + "child-ran")));
                throw new AssertionError();
            });
        }));
        return l;
    }

    /** Direct entry, 4.5 kind R: UNKNOWN(DIRECT_ENTRY), also swallowed; the caller stays the current process. */
    static List<LifecycleCase> direct() {
        List<LifecycleCase> l = new ArrayList<>();
        String r = "DIRECT_ENTRY";
        direct(l, r, "new-1", other -> new MpThread(() -> { }));
        direct(l, r, "new-2", other -> new MpThread(() -> { }, "role"));
        direct(l, r, "new-3", other -> new MpThread(() -> { }, false));
        direct(l, r, "start", other -> other.start());
        direct(l, r, "join1", other -> other.join1());
        direct(l, r, "run-other", other -> other.run());
        AtomicInteger entered = new AtomicInteger();
        direct(l, r, "run-self", other -> {
            if (entered.incrementAndGet() > 1) {
                obs(BAD + "body-entered-twice");
                return;
            }
            LifecycleAccess.current().run();
        });
        // no thread was started for q, so nobody may run it, and its body must not be claimed
        for (boolean byMain : new boolean[] {false, true}) {
            l.add(unknown("direct/run-not-started/" + (byMain ? "main" : "plain-thread"), r)
                    .observes("refused-at-once").init(() -> {
                        proc("p", () -> { });
                        MpThread q = LifecycleAccess.threadOf(MpProcess.create("q"));
                        if (byMain) {
                            try {
                                q.run();
                            } catch (Throwable t) {
                                obs("run-threw");
                            }
                        } else {
                            raw(() -> onPlainThread(q::run));
                        }
                        obs(LifecycleBridge.latchedReason().equals("DIRECT_ENTRY") ? "refused-at-once"
                                : BAD + "latched-" + LifecycleBridge.latchedReason());
                    }));
        }
        direct(l, r, "runMain", other -> MpProcess.runMain(() -> obs(BAD + "runMain-ran")));
        direct(l, r, "symbolic", other -> JmcAssert.check((JmcBooleanFormula) null));
        direct(l, r, "symbolic-message", other -> JmcAssert.check((JmcBooleanFormula) null, "m"));
        return l;
    }

    private interface OnThread {
        void run(MpThread other) throws Throwable;
    }

    private static void direct(List<LifecycleCase> l, String reason, String name, OnThread call) {
        // process 2 parks and publishes itself; 3 makes the forbidden call
        AtomicReference<MpThread> other = new AtomicReference<>();
        for (boolean swallowed : new boolean[] {false, true}) {
            l.add(unknown("direct/" + name + (swallowed ? "/swallowed-then-assert" : "/plain"), reason).init(() -> {
                proc("other", () -> {
                    other.set(LifecycleAccess.current());
                    Channel.recv(M);
                });
                proc("p", () -> {
                    MpThread me = LifecycleAccess.current();
                    if (!swallowed) {
                        call.run(other.get());
                        return;
                    }
                    try {
                        call.run(other.get());
                    } catch (Throwable t) {
                        obs("refusal-thrown");
                    }
                    if (LifecycleAccess.current() != me) {
                        obs(BAD + "current-process-changed");
                    }
                    throw new AssertionError("after a refusal");
                });
            }));
        }
    }

    /** The caller of an event is not the process that the event names. */
    static List<LifecycleCase> caller() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(unknown("caller/plain-thread-sends", "CALLER").init(one(() ->
                onPlainThread(() -> Channel.send(M, Tid.of(2), new Msg(1))))));
        l.add(unknown("caller/plain-thread-receives", "CALLER").init(one(() ->
                onPlainThread(() -> Channel.recv(M)))));
        l.add(unknown("caller/plain-thread-chooses", "CALLER").init(one(() ->
                onPlainThread(() -> Nondet.chooseIndex(2)))));
        l.add(unknown("caller/plain-thread-then-assert", "CALLER").init(one(() -> {
            onPlainThread(() -> Channel.send(M, Tid.of(2), new Msg(1)));
            throw new AssertionError();
        })));
        // the reason is that of the first test that sees it: wrong caller, or a refused await
        l.add(unknown("caller/plain-thread-awaits-handle").init(() -> {
            MpProcess.Handle other = proc("other", () -> { });
            proc("p", () -> onPlainThread(other::await));
        }));
        l.add(unknown("caller/plain-thread-runs-process", "DIRECT_ENTRY").init(one(() -> {
            MpThread me = LifecycleAccess.current();
            onPlainThread(me::run);
        })));
        // process 3 names process 2 in its event: the event parameter must not be trusted
        l.add(unknown("caller/event-names-another-process", "CALLER").init(() -> {
            proc("other", () -> Channel.recv(M));
            proc("p", () -> JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder()
                    .type(JmcRuntimeEvent.Type.ND_EVENT).taskId(2L).param("optionCount", 2).build()));
        }));
        l.add(unknown("caller/forged-start", "CALLER").observes("rejected-at-once")
                .init(one(VerdictCases::forgedStart)));
        l.add(unknown("caller/forged-start-on-a-plain-thread", "REFUSED").detail("not supported: code of the program on"
                + " a thread that JMC does not control (java.lang.Thread \"plain\")").observes("rejected-at-once")
                .init(one(() -> onPlainThread(VerdictCases::forgedStart))));
        l.add(unknown("caller/forged-start-by-another-process", "CALLER").observes("rejected-at-once").init(() -> {
            proc("genuine", VerdictCases::goodCalls);
            proc("forger", VerdictCases::forgedStart);
        }));
        for (JmcRuntimeEvent.Type t : List.of(JmcRuntimeEvent.Type.READ_EVENT, JmcRuntimeEvent.Type.WRITE_EVENT,
                JmcRuntimeEvent.Type.ENTER_MONITOR_EVENT)) {
            l.add(unknown("caller/foreign-" + t, "FOREIGN_EVENT").init(one(() ->
                    JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(t).taskId(2L).build()))));
        }
        return l;
    }

    /**
     * A second START of process 2, which has begun already. R3: a start event is accepted once, from the thread of a
     * process that has none yet. It must be rejected here and not at the next event: when the call returns, CALLER is
     * latched, and the event did not reach the engine. The body that raises it still runs, so its end event, which
     * would show a table that was overwritten, has not been raised. On a plain thread JMC refuses the event itself and
     * tells the run: then the call throws, and the reason is REFUSED.
     */
    private static void forgedStart() {
        int calls = LifecycleBridge.engineCalls();
        String before = LifecycleBridge.latchedReason();
        boolean plain = LifecycleAccess.current() == null;
        boolean refused = false;
        try {
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder()
                    .type(JmcRuntimeEvent.Type.START_EVENT).taskId(2L).param("startedBy", 1L).build());
        } catch (JmcUnsupportedFeatureException e) {
            refused = true;
        }
        String after = LifecycleBridge.latchedReason();
        boolean reached = LifecycleBridge.engineCalls() != calls;
        boolean expected = after.equals(plain ? "REFUSED" : "CALLER");
        obs(before.equals("none") && expected && !reached && refused == plain ? "rejected-at-once"
                : BAD + "forged-start-before-" + before + "-after-" + after + (reached ? "-reached-the-engine" : "")
                + (refused ? "-refused-by-jmc" : ""));
    }

    /** Runs the code on a thread that JMC did not start, and waits for it, at most 5 s. */
    private static void onPlainThread(Code c) throws InterruptedException {
        Thread t = new Thread(() -> {
            try {
                c.run();
            } catch (Throwable e) {
                obs("plain-thread-threw");
            }
        }, "plain");
        t.setDaemon(true);
        t.start();
        t.join(5_000);
    }
}
