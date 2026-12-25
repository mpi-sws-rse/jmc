package org.mpi_sws.jmc.mp.cutoff;

import static org.mpi_sws.jmc.mp.cutoff.LifecycleCase.unknown;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.BAD;
import static org.mpi_sws.jmc.mp.cutoff.LifecycleObs.obs;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.M;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.goodCalls;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.one;
import static org.mpi_sws.jmc.mp.cutoff.VerdictCases.proc;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.cutoff.LifecycleCase.Limits;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;
import org.mpi_sws.jmc.util.FileUtil;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/**
 * Faults injected into the engine side (the test strategy), with the results derived by hand from DESIGN-A.md 4.2, 4.5
 * and 10.3 (L7, L8, L10, L17, L19, L23, L27, L31) before the implementation was read. The fault is named by
 * {@link LifecycleCase#fault}; {@code strategies.must.LifecycleEngine} realises it.
 *
 * <pre>
 * STALL    the strategy's constructor, the set-up of the report directory, the last statement before the first
 *          iteration (all phase SETUP), a later initIteration, nextTask, resetIteration (ITERATION),
 *          teardown (TEARDOWN) loop for ever: UNKNOWN(TIME), not before the limit of the phase, not after the bound.
 * THROW    a throw of the strategy at a request, swallowed by the body, which then fails an assertion: the call has
 *          failed, so UNKNOWN. At START or FINISH: UNKNOWN(HARNESS), and after a throw at START the body does not run.
 *          In nextTask, in a later initIteration, in resetIteration: never SAFE, so UNKNOWN. In teardown, an Error on
 *          the check thread after the last iteration: UNKNOWN(INCOMPLETE).
 * DELIVER  the answer that reaches the process is not the committed object (null; an equal one; the one of the request
 *          before), or there is no commit for this request, or the commit was used before: UNKNOWN(DELIVERY), also if
 *          the program then fails an assertion.
 * LATE     a callback stays inside updateEvent until after the reset: UNKNOWN(LATE_CALLBACK).
 * </pre>
 *
 * <p>Notes after the implementation was read. The implementation splits the strategy into a control, which receives the
 * callbacks, and an engine that it asks. The faults above are faults of the strategy, and the engine cannot make the
 * control throw: by section 6 the control catches, latches and returns normally. So these parts moved, with the results
 * above: the throws at START, at FINISH and at requests to {@link LifecycleHarnessTest}, where the test gives the whole
 * strategy; the commit that was used before to a second call of {@code confirm} ({@link #consumed}). There is no run of
 * the tool that expects HARNESS. Here the engine throws at a creation, at START (the body does not run), at a request
 * (the body fails an assertion if it goes on) and at FINISH: UNKNOWN(ENGINE), the ruling of the lead after the code
 * review, also for the other methods of the engine except teardown. Added, from the table "Exhaustion certificate" and
 * the precondition of 4.2:
 *
 * <pre>
 * CERTIFICATE  the engine reports the end without the declaration of exhaustion, with an item in progress, or before
 *              the first iteration: UNKNOWN(INCOMPLETE). Another check is set up during the run: UNKNOWN.
 * GUARD        a guard that throws, or that calls JMC and swallows the refusal: UNKNOWN, also if the receive is then
 *              answered and the process fails an assertion (2.1, 4.5, N2, L30).
 * </pre>
 */
final class FaultCases {

    /** What {@code LifecycleEngine} does wrong. */
    enum Fault {
        CONSTRUCTOR_LOOPS, INIT_ITERATION_LOOPS, NEXT_TASK_LOOPS, RESET_LOOPS, TEARDOWN_LOOPS,
        SEND_EVENT_THROWS, RECV_EVENT_THROWS, CHOICE_EVENT_THROWS, FINISH_THROWS, START_THROWS, CREATED_THROWS,
        NEXT_TASK_THROWS, INIT_ITERATION_THROWS, RESET_THROWS, TEARDOWN_ERROR,
        ANSWER_NULL, ANSWER_EQUAL, ANSWER_BEFORE, NO_COMMIT,
        CALLBACK_LATE,
        OK_WITHOUT_EXHAUSTION, EXHAUSTED_WITH_ITEM, EXHAUSTED_AT_ONCE, FOREIGN_SETUP
    }

    private static final Limits SETUP = new Limits(3_000, 30_000, 1_000);
    private static final Limits ITERATION = new Limits(30_000, 2_000, 1_000);
    private static final Limits DRAIN = new Limits(30_000, 30_000, 2_000);

    private FaultCases() {}

    static List<LifecycleCase> all() {
        List<LifecycleCase> l = new ArrayList<>();
        l.addAll(stalls());
        l.addAll(setupStalls());
        l.addAll(throwing());
        l.addAll(deliveries());
        l.addAll(consumed());
        l.addAll(late());
        l.addAll(certificate());
        l.addAll(guards());
        return l;
    }

    static List<LifecycleCase> stalls() {
        List<LifecycleCase> l = new ArrayList<>();
        Runnable good = one(VerdictCases::goodCalls);
        l.add(unknown("fault/constructor-loops", "TIME").endsByLimit(SETUP, SETUP.setup())
                .fault(Fault.CONSTRUCTOR_LOOPS.name()).init(good));
        l.add(unknown("fault/init-iteration-loops", "TIME").iterations(3)
                .endsByLimit(ITERATION, ITERATION.iteration()).fault(Fault.INIT_ITERATION_LOOPS.name()).init(good));
        l.add(unknown("fault/next-task-loops", "TIME").endsByLimit(ITERATION, ITERATION.iteration())
                .fault(Fault.NEXT_TASK_LOOPS.name()).init(good));
        l.add(unknown("fault/reset-loops", "TIME").endsByLimit(ITERATION, ITERATION.iteration())
                .fault(Fault.RESET_LOOPS.name()).init(good));
        // teardown: its phase has the drain limit
        l.add(unknown("fault/teardown-loops", "TIME").endsByLimit(DRAIN, DRAIN.drain())
                .fault(Fault.TEARDOWN_LOOPS.name()).init(good));
        return l;
    }

    /** L7, the other two places of the phase SETUP: between the strategy's constructor and the first initIteration. */
    static List<LifecycleCase> setupStalls() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(unknown("fault/report-path-stalls", "TIME").endsByLimit(SETUP, SETUP.setup())
                .observes("stalled-in-the-report-path").driver(FaultCases::stallInReportPath));
        LifecycleCase started = unknown("fault/stall-before-first-iteration", "TIME")
                .endsByLimit(SETUP, SETUP.setup()).observes("stalled-before-the-first-iteration")
                .init(() -> obs(BAD + "init-ran"));
        l.add(started.driver(() -> {
            // logged by the checker after the runtime's set-up, just before its loop
            LogHold.install("JMC checker started", "stalled-before-the-first-iteration");
            return LifecycleAdapter.run(started);
        }));
        return l;
    }

    /**
     * Stalls the check thread inside {@code FileUtil.ensureReportPath}. The report directory has a subdirectory that is
     * not empty, which JMC cannot delete; the method then prints the exception to {@code System.err}, and that stream,
     * made here, does not return. The stalled thread keeps the monitor of the stream, so the old one is put back
     * before anyone else uses {@code System.err}.
     */
    private static LifecycleCase.Result stallInReportPath() throws IOException {
        Path report = Path.of(LifecycleBridge.reportPath());
        Path kept = report.resolve("kept");
        Files.createDirectories(kept);
        Files.writeString(report.resolve(FileUtil.REPORT_MARKER), "");
        Path file = Files.writeString(kept.resolve("file"), "");
        PrintStream before = System.err;
        System.setErr(new PrintStream(new OutputStream() {
            @Override
            public void write(int b) {
                if (StackWalker.getInstance().walk(frames ->
                        frames.anyMatch(f -> f.getMethodName().equals("ensureReportPath")))) {
                    obs("stalled-in-the-report-path");
                    LifecycleObs.loopForever();
                }
                before.write(b);
            }
        }, true));
        try {
            return LifecycleAdapter.run(unknown("inner").endsByLimit(SETUP, SETUP.setup())
                    .init(() -> obs(BAD + "init-ran")));
        } finally {
            System.setErr(before);
            if (JmcRuntime.strategy() != null) {
                obs(BAD + "the-setup-was-reached");
            }
            Files.deleteIfExists(file);
            Files.deleteIfExists(kept);
        }
    }

    static List<LifecycleCase> throwing() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(engineThrows(Fault.SEND_EVENT_THROWS, () -> Channel.send(M, Tid.of(2), new VerdictCases.Msg(1))));
        l.add(engineThrows(Fault.RECV_EVENT_THROWS, () -> Channel.recv(M)));
        l.add(engineThrows(Fault.CHOICE_EVENT_THROWS, () -> Nondet.chooseIndex(2)));
        l.add(engineThrows(Fault.FINISH_THROWS, () -> { }));
        // by section 6 the control catches the throw, so the process yields at its start and is never resumed
        l.add(unknown("fault/start-throws", "ENGINE").fault(Fault.START_THROWS.name())
                .init(one(() -> obs(BAD + "body-ran"))));
        l.add(unknown("fault/created-throws", "ENGINE").fault(Fault.CREATED_THROWS.name())
                .init(one(() -> obs(BAD + "body-ran"))));
        Runnable good = one(VerdictCases::goodCalls);
        l.add(unknown("fault/next-task-throws", "ENGINE").fault(Fault.NEXT_TASK_THROWS.name()).init(good));
        l.add(unknown("fault/init-iteration-throws", "ENGINE").iterations(3).fault(Fault.INIT_ITERATION_THROWS.name())
                .init(good));
        l.add(unknown("fault/reset-throws", "ENGINE").iterations(3).fault(Fault.RESET_THROWS.name()).init(good));
        l.add(unknown("fault/teardown-error", "INCOMPLETE").missing(false, "completion").iterations(2)
                .fault(Fault.TEARDOWN_ERROR.name()).init(good));
        return l;
    }

    private static LifecycleCase engineThrows(Fault f, VerdictCases.Code call) {
        return unknown("fault/" + f, "ENGINE").fault(f.name()).init(one(() -> {
            try {
                call.run();
            } catch (Throwable t) {
                obs("call-failed");
            }
            if (f != Fault.FINISH_THROWS) {
                throw new AssertionError("after a throw of the engine");
            }
        }));
    }

    static List<LifecycleCase> deliveries() {
        List<LifecycleCase> l = new ArrayList<>();
        for (Fault f : new Fault[] {Fault.ANSWER_NULL, Fault.ANSWER_EQUAL, Fault.ANSWER_BEFORE,
            Fault.NO_COMMIT}) {
            for (boolean fails : new boolean[] {false, true}) {
                l.add(unknown("fault/" + f + (fails ? "/then-assert" : "/plain"), "DELIVERY").fault(f.name())
                        .init(one(() -> {
                            Tid me = MpProcess.self();
                            // the fault concerns receives and hits the second one
                            for (int i = 0; i < 3; i++) {
                                Channel.send(M, me, new VerdictCases.Msg(i));
                            }
                            try {
                                Channel.recv(M);
                                obs("first-receive");
                                Channel.recv(M);
                                obs(BAD + "wrong-delivery-accepted");
                            } catch (Throwable t) {
                                obs("call-failed");
                                if (fails) {
                                    throw new AssertionError("after a wrong delivery");
                                }
                                throw t;
                            }
                        })).observes("first-receive", "call-failed"));
            }
        }
        return l;
    }

    /**
     * The commit of a send was consumed when the send returned. A second confirmation is false, and it is a wrong
     * delivery (4.5, {@code confirm}; L27, "twice for one commit"): UNKNOWN(DELIVERY).
     */
    static List<LifecycleCase> consumed() {
        return List.of(unknown("fault/confirm-twice", "DELIVERY").observes("refused").init(one(() -> {
            goodCalls();
            Channel.send(M, MpProcess.self(), new VerdictCases.Msg(1));
            boolean again = ((TrustedFailures) JmcRuntime.strategy()).confirm(null);
            obs(again ? BAD + "confirmed-twice" : "refused");
        })));
    }

    static List<LifecycleCase> late() {
        List<LifecycleCase> l = new ArrayList<>();
        // process 3 is held inside the callback of its send; the iteration is ended over its head
        l.add(unknown("fault/callback-late", "LATE_CALLBACK").iterations(2).fault(Fault.CALLBACK_LATE.name())
                .within(20_000).init(() -> {
                    proc("a", () -> { });
                    proc("b", VerdictCases::goodCalls);
                }));
        return l;
    }

    static List<LifecycleCase> certificate() {
        List<LifecycleCase> l = new ArrayList<>();
        Runnable good = one(VerdictCases::goodCalls);
        for (Fault f : new Fault[] {Fault.OK_WITHOUT_EXHAUSTION, Fault.EXHAUSTED_WITH_ITEM, Fault.EXHAUSTED_AT_ONCE}) {
            LifecycleCase c = unknown("fault/" + f, "INCOMPLETE").iterations(3).fault(f.name()).init(good);
            l.add(switch (f) {
                case OK_WITHOUT_EXHAUSTION -> c.missing(true, "exhausted");
                case EXHAUSTED_WITH_ITEM -> c.missing(true, "itemInProgress");
                // the root item is open, and no initialiser has run
                default -> c.missing(false, "itemInProgress", "initialised");
            });
        }
        l.add(unknown("fault/foreign-setup").iterations(3).endsByLimit(ITERATION, 0)
                .fault(Fault.FOREIGN_SETUP.name()).init(good));
        return l;
    }

    static List<LifecycleCase> guards() {
        List<LifecycleCase> l = new ArrayList<>();
        l.add(guard("throws", m -> {
            throw new IllegalStateException("guard");
        }));
        l.add(guard("fails-JmcAssert", m -> {
            JmcAssert.check(false);
            return true;
        }));
        l.add(guard("calls-self", m -> swallows(MpProcess::self)));
        l.add(guard("calls-checkpoint", m -> swallows(() -> MpProcess.checkpoint(1))));
        l.add(guard("calls-send", m -> swallows(() -> Channel.send(M, Tid.of(2), new VerdictCases.Msg(2)))));
        l.add(guard("calls-choose", m -> swallows(() -> Nondet.chooseIndex(2))));
        l.add(guard("calls-spawn", m -> swallows(() -> MpProcess.spawn(() -> obs(BAD + "child-ran")))));
        // assume(true) does nothing, also in a guard (table of 4.5)
        l.add(LifecycleCase.safe("guard/calls-assume-true").observes("received").init(receiver(m -> {
            MpProcess.assume(true);
            return true;
        }, false)));
        return l;
    }

    /** A guard that swallows what its call throws, and accepts the message. */
    private static boolean swallows(VerdictCases.Code call) {
        try {
            call.run();
            obs(BAD + "call-in-guard-returned");
        } catch (Throwable t) {
            obs("guard-refused");
        }
        return true;
    }

    private static LifecycleCase guard(String name, Predicate<MpMessage> guard) {
        return unknown("guard/" + name).init(receiver(guard, true));
    }

    private static Runnable receiver(Predicate<MpMessage> guard, boolean fails) {
        return one(() -> {
            Channel.send(M, MpProcess.self(), new VerdictCases.Msg(1));
            Channel.recv(M, guard);
            obs("received");
            if (fails) {
                throw new AssertionError("after a guard that is not pure");
            }
        });
    }
}
