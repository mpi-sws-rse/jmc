package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.C5Program.msg;
import static org.mpi_sws.jmc.strategies.must.C5Program.n;
import static org.mpi_sws.jmc.strategies.must.C5Programs.act;
import static org.mpi_sws.jmc.strategies.must.C5Programs.choose;
import static org.mpi_sws.jmc.strategies.must.C5Programs.in;
import static org.mpi_sws.jmc.strategies.must.C5Programs.r;
import static org.mpi_sws.jmc.strategies.must.C5Programs.s;
import static org.mpi_sws.jmc.strategies.must.C5Programs.seq;
import static org.mpi_sws.jmc.strategies.must.C5Programs.t;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.must.C5Program.Assume;
import org.mpi_sws.jmc.strategies.must.C5Program.Behaviour;
import org.mpi_sws.jmc.strategies.must.C5Program.End;
import org.mpi_sws.jmc.strategies.must.C5Program.Fail;
import org.mpi_sws.jmc.strategies.must.C5Program.Kind;
import org.mpi_sws.jmc.strategies.must.C5Program.Send;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The cases by name. {@code counted/<program>/<model>}, {@code payload/...}, {@code fail/<kind>/<where>/<model>}, {@code
 * random/<number>/<model>/<ok|fail>}, {@code eval/<mode>/<call>/<model>}, and the names of {@link #SINGLE}.
 */
final class C5Cases {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final CommunicationModel P2P = CommunicationModel.P2P;
    static final List<String> MODELS = List.of("asyn", "p2p");

    /** The iteration of the running check, from 1; only for the programs that break A-det on purpose. */
    private static volatile int iteration;

    static final Map<String, Supplier<C5Case>> SINGLE = new LinkedHashMap<>();

    private C5Cases() {}

    /** At the end of a name: without the debug checks. */
    static final String OFF = "@off";

    static C5Case byName(String name) {
        if (!name.endsWith(OFF)) {
            return make(name);
        }
        C5Case c = make(name.substring(0, name.length() - OFF.length()));
        c.debug = false;
        return c;
    }

    private static C5Case make(String name) {
        String[] f = name.split("/");
        switch (f[0]) {
            case "counted", "payload" -> {
                CommunicationModel m = model(f[2]);
                C5Programs.Counted c = (f[0].equals("counted") ? C5Programs.COUNTED : C5Programs.PAYLOAD).get(f[1]);
                return C5Case.oracle(name, c.make().apply(m)).counts(c.complete(m), c.blocked(m));
            }
            case "fail" -> {
                Kind k = Kind.valueOf(f[1]);
                C5Case c = C5Case.oracle(name, C5Programs.failing(k, C5Programs.Where.valueOf(f[2]), model(f[3])));
                if (k.thrown != null) {
                    c.failureClass(k.thrown);
                }
                return c.check(x -> {
                    x.expect(x.recorder().confirms == (k.isUnsafe() ? 1 : 0), x.recorder().confirms + " confirmations");
                    x.expect(!x.result().certificate().exhausted(), "exhausted although a process failed");
                });
            }
            case "items" -> {
                C5Programs.Items i = C5Programs.ITEMS.get(f[1]);
                return C5Case.oracle(name, i.make().apply(i.model())).check(x -> {
                    same(x, "pushed", x.recorder().pushed, i.pushed());
                    same(x, "dropped", x.recorder().dropped, i.dropped());
                    // The only reason in these programs: Definition 3.5.
                    x.expect(x.recorder().dropReasons.stream().allMatch(w -> w.startsWith("p2p:"))
                            && x.recorder().dropReasons.size() == i.dropped().size(),
                            "reasons " + x.recorder().dropReasons);
                });
            }
            case "inconsistent" -> {
                // inconsistent/<call>: 0, or the call during which another verdict is latched.
                int at = Integer.parseInt(f[1]);
                return new C5Case(name, C5Programs.inconsistentDeclaration().init(),
                        at == 0 ? C5Adapter.INCONSISTENT_DECLARATION : "REFUSED")
                        .bomb(C5Probe.Mode.LATCH, at).missing("itemInProgress", "exhausted");
            }
            case "random" -> {
                boolean failures = f[3].equals("fail");
                return C5Case.oracle(name, C5Programs.pick(Integer.parseInt(f[1]), model(f[2]), failures, true));
            }
            case "eval" -> {
                C5Probe.Mode mode = C5Probe.Mode.valueOf(f[1]);
                int at = Integer.parseInt(f[2]);
                C5Program p = C5Programs.evaluations(model(f[3]));
                if (at == 0) {
                    return C5Case.oracle(name, p);
                }
                C5Case c = new C5Case(name, p.init(), switch (mode) {
                    case THROW, CALL -> "EVALUATION";
                    case LOOP -> "TIME";
                    case LATCH -> "REFUSED";
                }).bomb(mode, at).missing("itemInProgress", "exhausted");
                if (mode == C5Probe.Mode.THROW) {
                    c.failureClass(C5Probe.Bomb.class);
                }
                return mode == C5Probe.Mode.LOOP ? c.limits(2_000, 500) : c;
            }
            default -> {
                Supplier<C5Case> single = SINGLE.get(name);
                if (single == null) {
                    throw new IllegalArgumentException("no case " + name);
                }
                return single.get();
            }
        }
    }

    private static void same(C5Case.Check x, String what, List<String> found, List<String> byHand) {
        x.expect(found.stream().sorted().toList().equals(byHand.stream().sorted().toList()),
                what + " " + found + ", by hand " + byHand);
    }

    private static CommunicationModel model(String name) {
        return CommunicationModel.valueOf(name.toUpperCase(Locale.ROOT));
    }

    /** The names of {@link #SINGLE} that begin with the prefix. */
    static List<String> single(String prefix) {
        return SINGLE.keySet().stream().filter(x -> x.startsWith(prefix)).toList();
    }

    /** {@code <group>/<program>/<model>} for all programs of the map. */
    static List<String> all(String group, Map<String, C5Programs.Counted> programs, String model) {
        return programs.keySet().stream().map(p -> group + "/" + p + "/" + model).toList();
    }

    private static void add(String name, Supplier<C5Case> make) {
        SINGLE.put(name, () -> {
            C5Case c = make.get();
            if (!c.name.equals(name)) {
                throw new IllegalStateException(name + " is not " + c.name);
            }
            return c;
        });
    }

    // ---------------------------------------------------------------- programs that differ between iterations

    /** One behaviour in the first iteration, another one later. */
    private static Behaviour later(Behaviour first, Behaviour then) {
        return (env, got) -> (iteration == 1 ? first : then).next(env, got);
    }

    private static Runnable changing(Behaviour... processes) {
        Runnable init = new C5Program("changing", ASYN, List.of(processes)).init();
        return () -> {
            iteration++;
            init.run();
        };
    }

    private static final Behaviour FAIL = act(new Fail(Kind.ASSERT));

    /**
     * The base program: A receives, B sends 1, C sends 2. In the first iteration A reads B. The second reconstructs a
     * graph in which each process has one event and A reads C. {@code a}, {@code b}, {@code c} are used there.
     */
    private static void drift(String name, Behaviour a, Behaviour b, Behaviour c, String... verdicts) {
        String full = "drift/" + name;
        add(full, () -> new C5Case(full, changing(later(seq(r()), a), later(seq(s(0, 1)), b), later(seq(s(0, 2)), c)),
                verdicts).missing("exhausted", "itemInProgress").check(x -> x.expect(iteration == 2,
                        "ended in iteration " + iteration)));
    }

    static {
        Behaviour a = seq(r());
        Behaviour b = seq(s(0, 1));
        Behaviour c = seq(s(0, 2));
        // 4.8 (8): the failing process has events in its own guide; (a).
        drift("fails-inside-its-guide", seq(FAIL), b, c, "DRIFT");
        drift("sender-fails-inside-its-guide", a, b, seq(FAIL), "DRIFT");
        // Another kind of failure does not become a drift, since the hook is not asked: 4.5.
        drift("undeclared-inside-its-guide", seq(act(new Fail(Kind.UNDECLARED))), b, c, "UNDECLARED_FAILURE");
        // 4.8 (8), last sentence; table of section 6, FINISH.
        drift("returns-inside-its-guide", seq(), b, c, "DRIFT");
        drift("sender-returns-inside-its-guide", a, seq(), c, "DRIFT");
        // 4.8 (10), section 5 item 2: raw values compared by ValueKey, which sees roles.
        drift("another-value", a, seq(s(0, 3)), c, "DRIFT");
        drift("another-value-of-the-source", a, b, seq(s(0, 3)), "DRIFT");
        drift("another-role-in-the-value", a, seq((env, got) -> new Send(0, msg(1, Tid.of(2, "other"), List.of()))), c,
                "DRIFT");
        drift("another-container-in-the-value", a, seq((env, got) -> new Send(0, msg(1, Tid.of(2, "plain"),
                new ArrayList<>(List.of(Tid.of(2)))))), c, "DRIFT");
        drift("another-destination", a, seq(s(2, 1)), c, "DRIFT");
        drift("receive-instead-of-send", a, seq(r()), c, "DRIFT");
        drift("send-instead-of-receive", seq(s(1, 1)), b, c, "DRIFT");
        drift("non-blocking-instead-of-blocking", seq(t()), b, c, "DRIFT");
        drift("choice-instead-of-receive", seq(choose(2)), b, c, "DRIFT");
        drift("assume-instead-of-receive", seq(act(new Assume())), b, c, "DRIFT");
        // The guard rejects the message that the graph says it reads.
        drift("guard-rejects-the-source", seq(r(1)), b, c, "DRIFT");
        // 2.2, O7.1: known declarations are compared: the initial one, and that after an event.
        drift("another-initial-declaration", seq(in("other", r())), b, c, "DRIFT");
        drift("another-later-declaration", a, seq(s(0, 1), in("other", (env, got) -> new End())), c, "DRIFT");

        add("drift/another-bound", () -> new C5Case("drift/another-bound",
                changing(later(seq(choose(2)), seq(choose(3)))), "DRIFT").missing("exhausted", "itemInProgress"));

        // 4.8 (8): others with unused guides do not matter. A has no event, fails in the second iteration, and has the
        // least id, so it runs before any other process has gone through its guide.
        add("confirm/others-in-their-guides", () -> new C5Case("confirm/others-in-their-guides",
                changing(later(seq(), FAIL), seq(r()), seq(s(1, 1)), seq(s(1, 2))), C5Case.UNSAFE)
                .failure(2, AssertionError.class).check(x -> {
                    x.reached(iteration == 2, "ended in iteration " + iteration);
                    x.reached(x.recorder().othersInGuide, "all guides were used up");
                }));
        // The process that was read is still paused at its send: 4.8 (8) (b).
        for (String m : MODELS) {
            String name = "confirm/paused-sender/" + m;
            add(name, () -> C5Case.oracle(name, C5Programs.failing(Kind.ASSERT, C5Programs.Where.REVISIT, model(m)))
                    .failure(2, AssertionError.class).check(x -> x.reached(x.recorder().readsFromPausedSender,
                            "the sender was not paused")));
        }
        // (c): before its first event, with others that have not begun.
        add("confirm/no-event", () -> C5Case.oracle("confirm/no-event",
                C5Programs.failing(Kind.ASSERT, C5Programs.Where.INITIAL, ASYN)).failure(2, AssertionError.class));

        hook("confirm/false", (rec, real) -> false, "DRIFT");
        hook("confirm/throws", (rec, real) -> {
            throw new IllegalStateException("a defect of the engine");
        }, "ENGINE");
        hook("confirm/error", (rec, real) -> {
            throw new AssertionError("a defect of the engine");
        }, "ENGINE");
        // The first latch wins, whatever the hook then says.
        hook("confirm/latched-then-true", (rec, real) -> {
            rec.control.refuse("during the hook");
            return true;
        }, "REFUSED");
        hook("confirm/latched-then-false", (rec, real) -> {
            rec.control.refuse("during the hook");
            return false;
        }, "REFUSED");
        hook("confirm/latched-then-throws", (rec, real) -> {
            rec.control.refuse("during the hook");
            throw new IllegalStateException();
        }, "REFUSED");
        for (boolean answer : new boolean[] {true, false}) {
            String name = "confirm/time-then-" + answer;
            add(name, () -> new C5Case(name, C5Programs.failing(Kind.ASSERT, C5Programs.Where.AFTER, ASYN).init(),
                    "TIME").limits(1_000, 500).hook(confirm((rec, real) -> {
                        while (!rec.control.latched()) {
                            Thread.onSpinWait();
                        }
                        return answer;
                    })));
        }

        // The engine's data are damaged just before the hook: A has read B's send and fails; B stands at a choice.
        tamper("tamper/event-not-raised", (rec, p) -> rec.graph().append(p, new MpLabel.Nondet(2, 0), null), "DRIFT");
        tamper("tamper/source-not-raised", (rec, p) -> {
            Graph.Node s = rec.graph().append(3, new MpLabel.Send(ASYN, Tid.of(2), msg(7)), null);
            rec.graph().setRf(new EventKey(2, 0), s.key);
        }, "DRIFT");
        // Another source that was raised, but the evidence is about the old one.
        add("tamper/source-exchanged", () -> new C5Case("tamper/source-exchanged",
                new C5Program("exchanged", ASYN, List.of(seq(r(), r(), FAIL), seq(s(0, 1), s(0, 2)))).init(), "DRIFT")
                .tamper(beforeConfirm((rec, p) -> {
                    Graph.Node first = rec.graph().node(new EventKey(2, 0));
                    Graph.Node second = rec.graph().node(new EventKey(2, 1));
                    EventKey old = first.rf;
                    first.rf = second.rf;
                    second.rf = old;
                })));

        // A popped graph is damaged: the blocking receive of its guide is marked bottom, or has no answer.
        popped("tamper/guided-bottom", rec -> {
            Graph.Node n = rec.graph().node(new EventKey(2, 0));
            n.rf = null;
            n.bottom = true;
        }, "ENGINE");
        // The design does not name the reason.
        popped("tamper/guided-without-answer", rec -> rec.graph().node(new EventKey(2, 0)).rf = null, "*");

        // ------------------------------------------------------------ refusals and inventory, with the real engine

        // Section 5 item 1: every named task exists.
        raw("refuse/unknown-destination", () -> MpProcess.spawn("a", () -> Channel.send(ASYN, Tid.of(99), msg(1))));
        // Main is a task but no process of the theorem (7.1); read as refused.
        raw("refuse/main-as-destination", () -> MpProcess.spawn("a", () -> Channel.send(ASYN, Tid.of(1), msg(1))));
        // The same item: a task named inside a message, that is neither main nor a process.
        names("refuse/unknown-task-in-a-record", () -> msg(1, Tid.of(99), List.of()));
        names("refuse/unknown-task-in-a-container", () -> msg(1, Tid.of(2), List.of(Tid.of(2), Tid.of(99))));
        names("refuse/unknown-task-in-a-nested-record",
                () -> new Wrapped(msg(1, Tid.of(2), new ArrayList<>(List.of(Tid.of(99))))));
        // The control: main and the processes may be named.
        add("names/known-tasks", () -> C5Case.oracle("names/known-tasks", new C5Program("names", ASYN,
                List.of(seq(r()), seq((env, got) -> new Send(0, msg(1, Tid.of(1),
                        List.of(env.tid(0), env.tid(1)))))))).counts(1, 0));
        raw("refuse/await", () -> {
            MpProcess.Handle h = MpProcess.spawn("a", () -> {});
            MpProcess.spawn("b", h::await);
        });
        raw("refuse/daemon", () -> MpProcess.createDaemon().start(() -> {}));
        raw("refuse/not-started", () -> MpProcess.create("a"));
        raw("refuse/created-by-a-process", () -> MpProcess.spawn("a", () -> MpProcess.create("b")));
        raw("refuse/mbox", () -> MpProcess.spawn("a", () -> Channel.tryRecv(CommunicationModel.MBOX)));
        raw("refuse/cd", () -> MpProcess.spawn("a", () -> Channel.tryRecv(CommunicationModel.CD)));
        raw("refuse/two-models", () -> {
            MpProcess.spawn("a", () -> Channel.tryRecv(ASYN));
            MpProcess.spawn("b", () -> Channel.tryRecv(P2P));
        });
        raw("refuse/request-by-main", () -> Nondet.chooseIndex(2));
        // N14: a role, the number of processes.
        raw("refuse/role-changes", () -> MpProcess.spawn("r" + ++iteration, () -> Nondet.chooseIndex(2)));
        raw("refuse/one-more-process", () -> {
            MpProcess.spawn("a", () -> Nondet.chooseIndex(2));
            if (++iteration > 1) {
                MpProcess.spawn("b", () -> {});
            }
        });
        raw("refuse/one-process-less", () -> {
            MpProcess.spawn("a", () -> Nondet.chooseIndex(2));
            if (++iteration == 1) {
                MpProcess.spawn("b", () -> {});
            }
        });
        add("empty/no-process", () -> new C5Case("empty/no-process", () -> {}, C5Case.SAFE).counts(1, 0));

        // Options that this mode refuses. The design says: an exception, no verdict; in any case nothing is concluded.
        for (String p : List.of("jmc.must.memory", "jmc.agent.readValues")) {
            String name = "option/" + p;
            add(name, () -> {
                C5Case x = new C5Case(name, C5Programs.COUNTED.get("race").make().apply(ASYN).init(), "*");
                x.mayThrow = true;
                x.jvmArgs = List.of("-D" + p + "=true");
                return x.check(k -> k.expect(k.recorder() == null || k.recorder().iterations == 0,
                        "an iteration was run"));
            });
        }

        // ------------------------------------------------------------ keys decide nothing in commit 5

        // The declared state of each process is always the same, so the keys repeat from the second round on.
        Behaviour ping = in("same", s(1, 1));
        Behaviour pong = in("same", r());
        for (String m : MODELS) {
            // One order under p2p, 3! under asyn.
            String all = "keys/repeated/" + m;
            add(all, () -> C5Case.oracle(all, new C5Program(all, model(m), List.of(seq(ping, ping, ping),
                    seq(pong, pong, pong)))).counts(m.equals("p2p") ? 1 : 6, 0));
            String fails = "keys/failure-after-repetition/" + m;
            add(fails, () -> C5Case.oracle(fails, new C5Program(fails, model(m), List.of(seq(ping, ping, ping),
                    seq(pong, pong, pong, in("same", FAIL))))).failure(3, AssertionError.class));
        }

        // ------------------------------------------------------------ a wrong contract of a message

        // equals is not reflexive here: on replay the raised message differs from the stored one. 4.8 (9), (10): the
        // comparison is by ValueKey. The program breaks its contract; the design gives no reason, so only: no conclusion.
        add("evaluation/never-equal", () -> new C5Case("evaluation/never-equal", changing(seq(r()),
                seq((env, got) -> new Send(0, new Odd(new Never()))), seq((env, got) -> new Send(0, new Odd(new Never())))),
                "*").missing("exhausted"));
    }

    // ---------------------------------------------------------------- guards that read state that changes

    /** The process R with a guard of its own state, and two senders; {@code body} gets a receive of R. */
    private static Runnable receiver(CommunicationModel m, int idB, int idC, Runnable body) {
        return () -> {
            MpProcess.Pending r = MpProcess.create("R");
            MpProcess.Pending b = MpProcess.create("B");
            MpProcess.Pending c = MpProcess.create("C");
            Tid to = r.tid();
            Tid fromB = b.tid();
            Tid fromC = c.tid();
            r.start(body);
            b.start(() -> send(m, to, msg(idB, fromB, List.of())));
            c.start(() -> send(m, to, msg(idC, fromC, List.of())));
        };
    }

    private static void send(CommunicationModel m, Tid to, C5Program.M message) {
        C5Probe.sent(message);
        Channel.send(m, to, message);
    }

    private static C5Program.M recv(CommunicationModel m, Predicate<MpMessage> guard) {
        return (C5Program.M) Channel.recv(m, new C5Probe.Guard(guard));
    }

    private static void failIfFromC(C5Program.M message) {
        if (message.who().raw() == 4) {
            throw new AssertionError("the first message is from C");
        }
    }

    static {
        for (String model : MODELS) {
            CommunicationModel m = model(model);
            // R can read C first, but the guard of its first receive reads the set as it is later.
            for (boolean fails : new boolean[] {true, false}) {
                changedGuard("guard/seen-" + (fails ? "fails" : "ends") + "/" + model, receiver(m, 1, 1, () -> {
                    Set<Integer> seen = new HashSet<>();
                    for (int i = 0; i < 2; i++) {
                        C5Program.M x = recv(m, y -> !seen.contains(n(y)));
                        if (fails && i == 0) {
                            failIfFromC(x);
                        }
                        seen.add(n(x));
                    }
                }));
            }
            changedGuard("guard/ballot/" + model, receiver(m, 1, 2, () -> {
                int[] ballot = {0};
                for (int i = 0; i < 2; i++) {
                    ballot[0] = n(recv(m, y -> n(y) >= ballot[0])) + 1;
                }
            }));

            // Iteration 1 is clean: the first receive reads 1, which its guard always accepts, and C's messages revisit
            // it while the guard accepts them. Only then R closes it, so that the queued graph has a guard that rejects
            // its own source. Without the test at the pop it would look inconsistent and be dropped: SAFE, although R
            // can read 2 first and fail.
            laterGuard("guard/later-popped/" + model, "init", () -> {
                MpProcess.Pending r = MpProcess.create("R");
                MpProcess.Pending b = MpProcess.create("B");
                MpProcess.Pending c = MpProcess.create("C");
                Tid to = r.tid();
                r.start(() -> {
                    boolean[] closed = {false};
                    C5Program.M x = recv(m, y -> n(y) == 1 || !closed[0]);
                    recv(m, y -> n(y) == 3);
                    closed[0] = true;
                    if (n(x) == 2) {
                        throw new AssertionError("2 was read first");
                    }
                });
                b.start(() -> send(m, to, msg(1)));
                c.start(() -> {
                    send(m, to, msg(2));
                    send(m, to, msg(3));
                });
            });
            // Iteration 1 is clean, and so is the guard stored in it, also at the pop. In iteration 2 R reads 2 on
            // replay, and then the guard raised in that iteration rejects it.
            laterGuard("guard/later-replayed/" + model, "next", receiver(m, 1, 2, () -> {
                boolean[] closed = {false};
                C5Program.M x = recv(m, y -> n(y) != 2 || !closed[0]);
                closed[0] = n(x) == 2;
            }));

            // The same programs with a guard of values that do not change.
            String same = "pure/same-id/" + model;
            add(same, () -> C5Case.oracle(same, C5Programs.pureGuard(m, 1, 1, false)).counts(0, 2));
            String other = "pure/two-ids/" + model;
            add(other, () -> C5Case.oracle(other, C5Programs.pureGuard(m, 1, 2, false)).counts(2, 0));
            String fails = "pure/fails/" + model;
            add(fails, () -> C5Case.oracle(fails, C5Programs.pureGuard(m, 1, 1, true))
                    .failure(2, AssertionError.class));
        }

        // Outside the premise that what a guard reads does not change, and not seen by the re-test. No verdict is
        // promised: SAFE and UNSAFE can both be wrong. Every verdict is accepted, and printed by C5Jvm.
        // The semantics has a failure: R can read C's message first.
        premise("other-message", receiver(ASYN, 1, 2, () -> {
            boolean[] closed = {false};
            C5Program.M x = recv(ASYN, y -> n(y) == 1 || !closed[0]);
            closed[0] = true;
            failIfFromC(x);
        }));
        // The semantics has a failure; the first receive reads nothing, so there is no source to test again.
        premise("bottom", receiver(ASYN, 1, 1, () -> {
            boolean[] closed = {false};
            boolean read = Channel.tryRecv(ASYN, new C5Probe.Guard(y -> !closed[0])).isPresent();
            closed[0] = true;
            if (read) {
                throw new AssertionError("something was read");
            }
        }));
        // The semantics has no failure: at its receive R accepts 1 and 2, and p2p gives 1 first. The stored guard later
        // rejects 1, so that the graph in which R reads 2 looks consistent.
        premise("p2p-order", () -> {
            MpProcess.Pending r = MpProcess.create("R");
            MpProcess.Pending a = MpProcess.create("A");
            MpProcess.Pending b = MpProcess.create("B");
            Tid to = r.tid();
            r.start(() -> {
                int[] bad = {0};
                C5Program.M x = recv(P2P, y -> n(y) != bad[0]);
                bad[0] = 1;
                if (n(x) == 2) {
                    throw new AssertionError("2 was read before 1");
                }
            });
            a.start(() -> send(P2P, to, msg(5)));
            b.start(() -> {
                send(P2P, to, msg(1));
                send(P2P, to, msg(2));
            });
        });

        // To be revised at commit 6: a wrong declaration is found when a key is computed, in commit 5 only by the debug
        // checks. Without them all executions are explored, and the verdict is right.
        add("declaration/not-detected", () -> C5Case.oracle("declaration/not-detected",
                C5Programs.inconsistentDeclaration()).counts(6, 0));

        // ------------------------------------------------------------ evidence: 4.8 (8)

        EventKey read = new EventKey(2, 0);
        EventKey source = new EventKey(4, 0);
        // The copy is as good as the original: the control for the cases below.
        evidence("evidence/same", rec -> replace(rec, read, 0, null), C5Case.UNSAFE);
        evidence("evidence/receive-of-the-iteration-before", rec -> replace(rec, read, 1, null), "DRIFT");
        evidence("evidence/source-of-the-iteration-before", rec -> replace(rec, source, 1, null), "DRIFT");
        evidence("evidence/another-node-with-the-key", rec -> replace(rec, read, 0,
                rec.graph().copy().node(read)), "DRIFT");
        // The same event, source, node and message object, but the delivery names another send of the source's process.
        evidence("evidence/another-send-index", rec -> C5Adapter.evidence(rec.real).compute(read,
                (k, v) -> C5Adapter.evidenceWithNextIndex(v)), "DRIFT");
        evidence("evidence/none", rec -> C5Adapter.evidence(rec.real).remove(read), "DRIFT");
        add("evidence/all-of-the-first-iteration", () -> {
            Map<EventKey, Object> kept = new HashMap<>();
            return new C5Case("evidence/all-of-the-first-iteration",
                    C5Programs.failing(Kind.ASSERT, C5Programs.Where.REVISIT, ASYN).init(), "DRIFT")
                    .tamper(new C5Recorder.Hook() {
                        @Override
                        public void beforeNext(C5Recorder rec, boolean settled) {
                            if (rec.iterations == 1) {
                                kept.putAll(C5Adapter.evidence(rec.real));
                            }
                        }

                        @Override
                        public void beforeConfirm(C5Recorder rec, long process) {
                            C5Adapter.evidence(rec.real).putAll(kept);
                        }
                    }).check(x -> x.expect(kept.size() == 3, "kept only " + kept.keySet()));
        });

        // ------------------------------------------------------------ damage before a key is computed: 4.8 (9)

        // A reads B's message; B has a choice before its send; C sends later; D has no event.
        defect("defect/absent-source", false, 0, rec -> rec.graph().node(read).rf = new EventKey(3, 9));
        defect("defect/source-is-no-send", false, 0, rec -> rec.graph().node(read).rf = new EventKey(3, 0));
        defect("defect/source-outside-the-cut", false, 1, rec -> rec.graph().node(read).rf = source);
        defect("defect/source-and-bottom", true, 1, rec -> rec.graph().node(read).rf = new EventKey(3, 1));
        defect("defect/blocking-bottom", false, 0, rec -> {
            rec.graph().node(read).rf = null;
            rec.graph().node(read).bottom = true;
        });
        defect("defect/unknown-after", false, 0, rec -> rec.graph().node(read).after = Declaration.UNKNOWN);
        defect("defect/unknown-initial", false, 0, rec -> C5Adapter.forgetInitial(rec.graph(), 3));
        defect("defect/unknown-initial-without-events", false, 0, rec -> C5Adapter.forgetInitial(rec.graph(), 5));

        // From here on no other check looks at what is damaged, so PrefixKey.validate is the first to find it; it would
        // give EVALUATION if it were called inside an evaluation. The map of readers, in both directions:
        validated("defect/no-reader", 0, rec -> C5Adapter.readers(rec.graph()).remove(new EventKey(3, 1)));
        validated("defect/reader-that-does-not-read", 1, rec -> C5Adapter.readers(rec.graph()).put(source, read));
        // Only a clock is wrong.
        validated("defect/clock-too-small", 1, rec -> rec.graph().node(read).clock = new int[0]);
        validated("defect/clock-too-large", 1, rec -> {
            Graph.Node n = rec.graph().node(read);
            int slot = n.slots.find(4);
            int[] clock = new int[Math.max(n.clock.length, slot + 1)];
            Arrays.fill(clock, -1);
            System.arraycopy(n.clock, 0, clock, 0, n.clock.length);
            clock[slot] = 0;
            n.clock = clock;
        });

        // ------------------------------------------------------------ latches at chosen moments

        // Between the last test of the latch and the commit, 4.8 (7): the first verdict stays. By commit of the run: a
        // start, the first event, a receive, an answer of the second iteration.
        for (int k : new int[] {1, 4, 5, 9}) {
            String name = "window/commit-" + k;
            add(name, () -> new C5Case(name, C5Programs.COUNTED.get("race").make().apply(ASYN).init(), "REFUSED")
                    .missing("itemInProgress", "exhausted").hook(new C5Recorder.Hook() {
                        @Override
                        public void beforeInit(C5Recorder rec, int number) {
                            if (rec.iterations > 0) {
                                return;
                            }
                            AtomicInteger commits = new AtomicInteger();
                            RunControl.commitForTesting = answer -> {
                                if (commits.incrementAndGet() == k) {
                                    rec.control.refuse("between the test and the commit");
                                }
                                return answer;
                            };
                        }
                    }));
        }
        // Tear-down in the states of O6.5; in the middle of an iteration by the eval cases.
        teardown("teardown/root", "itemInProgress", rec -> rec.iterations == 1);
        teardown("teardown/applied", "itemInProgress", rec -> rec.iterations == 2);
        teardown("teardown/after-a-drop", "itemInProgress", rec -> !rec.dropped.isEmpty());
        add("teardown/counted", () -> new C5Case("teardown/counted", twoItems(), "REFUSED").missing("exhausted")
                .hook(new C5Recorder.Hook() {
                    @Override
                    public void afterReset(C5Recorder rec, int number) {
                        rec.control.refuse("after the reset");
                    }
                }).check(C5Cases::tornDown));

        // An iteration whose item is not reported: as if itemTaken had been left out.
        popped("work/item-not-reported", rec -> rec.control.itemDropped(), "ENGINE");

        // A wrong engine that takes an item, does not report it, and declares exhaustion. By 4.8 (5) it must not: SAFE
        // is wrong here. RunControl cannot know of an item it was not told of, so its certificate is complete; what
        // excludes such an engine is this suite. The case is right iff the recorder and the oracle both notice it.
        for (String program : List.of("race", "choose3")) {
            String name = "work/lost-then-exhausted/" + program;
            add(name, () -> {
                C5Case x = C5Case.oracle(name, C5Programs.COUNTED.get(program).make().apply(ASYN))
                        .hook(new C5Recorder.Hook() {
                            @Override
                            public void beforePop(C5Recorder rec) {
                                if (rec.iterations == 1) {
                                    C5Adapter.loseQueue(rec.real);
                                }
                            }
                        });
                x.noticedBy = List.of("a-consistent-graph-was-dropped", "SAFE without the executions");
                return x;
            });
        }

        // ------------------------------------------------------------ START at the open gate

        // No call of the API raises these. They are given to the strategy of the running check by hand, as in
        // LifecycleBridge.callbacksAfterClosure, but with the gate open and nothing latched.
        start("start/unregistered-by-a-process", () -> MpProcess.spawn("a", () -> raiseStart(99)));
        start("start/unregistered-by-another-thread", () -> MpProcess.spawn("a", () -> {
            Thread t = new Thread(() -> raiseStart(99));
            t.start();
            try {
                t.join();
            } catch (InterruptedException e) {
                C5Probe.bad("interrupted");
            }
        }));
        start("start/again-by-a-running-process", () -> MpProcess.spawn("a", () -> raiseStart(2)));
    }

    private static void raiseStart(long task) {
        C5Recorder rec = C5Probe.recorder;
        if (!rec.control.active() || rec.control.latched()) {
            C5Probe.bad("the-gate-is-not-open");
        }
        rec.started.remove(task);
        try {
            rec.control.updateEvent(new JmcRuntimeEvent(JmcRuntimeEvent.Type.START_EVENT, task,
                    Map.of("startedBy", 1L)));
        } catch (RuntimeException e) {
            C5Probe.bad("the-refusal-of-START-threw");
        }
        if (!rec.control.latched()) {
            C5Probe.bad("START-was-accepted");
        }
        if (rec.started.contains(task) || task == 99 && rec.graph().processes().contains(task)) {
            C5Probe.bad("START-reached-the-engine");
        }
        startsRaised++;
    }

    private static volatile int startsRaised;

    /** 4.2, the caller test: a START of a task that was not created, or not by its own new thread. */
    private static void start(String name, Runnable init) {
        add(name, () -> new C5Case(name, init, "CALLER").missing("itemInProgress", "exhausted")
                .check(x -> x.expect(startsRaised == 1, startsRaised + " starts raised")));
    }

    private static void premise(String name, Runnable init) {
        add("premise/" + name, () -> {
            C5Case c = new C5Case("premise/" + name, init, C5Case.SAFE, C5Case.UNSAFE, "*");
            c.tampered = true;
            return c;
        });
    }

    /** A {@link #defect} that must be found by {@code PrefixKey.validate} and not earlier. */
    private static void validated(String name, int eventsOfC, Consumer<C5Recorder> damage) {
        defect(name, false, eventsOfC, damage);
        Supplier<C5Case> make = SINGLE.get(name);
        SINGLE.put(name, () -> {
            C5Case c = make.get();
            c.prefixChecks = false;
            Consumer<C5Case.Check> check = c.check;
            return c.check(x -> {
                check.accept(x);
                x.expect(x.recorder().thrownByValidate, "not thrown by PrefixKey.validate");
            });
        });
    }

    /** Under p2p: the first item popped is dropped, the second one is a choice. */
    private static Runnable twoItems() {
        return new C5Program("twoItems", P2P, List.of(seq(r(), r()), seq(choose(2), s(0, 1), s(0, 2)))).init();
    }

    private static void tornDown(C5Case.Check x) {
        x.expect(x.recorder().stateAtTeardown != null, "no tear-down");
    }

    private static void teardown(String name, String missing, Predicate<C5Recorder> when) {
        add(name, () -> new C5Case(name, twoItems(), "REFUSED").missing(missing, "exhausted")
                .hook(new C5Recorder.Hook() {
                    @Override
                    public void afterInit(C5Recorder rec, int number) {
                        if (when.test(rec)) {
                            rec.control.refuse("after the pop");
                        }
                    }
                }).check(C5Cases::tornDown));
    }

    private static void changedGuard(String name, Runnable init) {
        add(name, () -> new C5Case(name, init, C5Adapter.GUARD_CHANGED).missing("itemInProgress", "exhausted"));
    }

    /** As {@link #changedGuard}, but one iteration is counted before, and the given callback finds the change. */
    private static void laterGuard(String name, String callback, Runnable init) {
        add(name, () -> new C5Case(name, init, C5Adapter.GUARD_CHANGED).missing("itemInProgress", "exhausted")
                .check(x -> {
                    x.expect(x.recorder().executions.size() == 1, "counted before: " + x.recorder().executions);
                    x.expect(callback.equals(x.recorder().latchedIn), "found in " + x.recorder().latchedIn);
                    x.expect(x.recorder().confirms == 0, "a failure came first");
                }));
    }

    private static void replace(C5Recorder rec, EventKey e, int iterationsBack, Graph.Node node) {
        C5Adapter.evidence(rec.real).compute(e, (k, v) -> C5Adapter.evidenceWith(v, iterationsBack, node));
    }

    /** In the second iteration A reads C's message on replay and fails; the evidence is changed just before the hook. */
    private static void evidence(String name, Consumer<C5Recorder> change, String verdict) {
        add(name, () -> new C5Case(name, C5Programs.failing(Kind.ASSERT, C5Programs.Where.REVISIT, ASYN).init(),
                verdict).tamper(beforeConfirm((rec, p) -> change.accept(rec)))
                .check(x -> {
                    x.reached(x.recorder().confirms == 1 && x.recorder().iterations == 2,
                            "no confirmation in iteration 2");
                    C5Probe.problems().stream().filter(p -> p.startsWith("program-code-in-confirmFailure"))
                            .forEach(p -> x.expect(false, p));
                }));
    }

    /**
     * At the first settled state in which A has its event and C has {@code eventsOfC}, the data are damaged. Only with
     * the debug checks, since commit 5 computes keys nowhere else.
     */
    private static void defect(String name, boolean nonBlocking, int eventsOfC, Consumer<C5Recorder> damage) {
        add(name, () -> new C5Case(name, new C5Program("defect", ASYN, List.of(seq(nonBlocking ? t() : r()),
                seq(choose(2), s(0, 1)), seq(s(0, 2)), seq())).init(), "ENGINE").missing("itemInProgress", "exhausted")
                .tamper(new C5Recorder.Hook() {
                    private boolean done;

                    @Override
                    public void beforeNext(C5Recorder rec, boolean settled) {
                        Graph g = rec.graph();
                        if (!done && settled && g.task(2).size() == 1 && g.task(4).size() == eventsOfC
                                && g.task(3).size() == 2) {
                            done = true;
                            damage.accept(rec);
                        }
                    }
                }).check(x -> {
                    x.expect(x.recorder().thrown != null, "the engine did not throw");
                    x.expect(!x.recorder().thrownInEvaluation, "thrown inside an evaluation");
                }));
    }

    private static final class Never {
        @Override
        public boolean equals(Object o) {
            return false;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    private record Odd(Never never) implements C5Program.Shown {
        @Override
        public String text() {
            return "odd";
        }
    }

    // ---------------------------------------------------------------- hooks

    private interface Confirm {
        boolean confirm(C5Recorder rec, BooleanSupplier real);
    }

    private interface Damage {
        void damage(C5Recorder rec, long process);
    }

    private static C5Recorder.Hook confirm(Confirm f) {
        return new C5Recorder.Hook() {
            @Override
            public boolean confirm(C5Recorder rec, BooleanSupplier real) {
                return f.confirm(rec, real);
            }
        };
    }

    private static C5Recorder.Hook beforeConfirm(Damage f) {
        return new C5Recorder.Hook() {
            @Override
            public void beforeConfirm(C5Recorder rec, long process) {
                f.damage(rec, process);
            }
        };
    }

    private static void hook(String name, Confirm f, String verdict) {
        add(name, () -> new C5Case(name, C5Programs.failing(Kind.ASSERT, C5Programs.Where.AFTER, ASYN).init(), verdict)
                .hook(confirm(f)).check(x -> x.expect(x.recorder().confirms == 1,
                        x.recorder().confirms + " confirmations")));
    }

    private static void tamper(String name, Damage f, String verdict) {
        add(name, () -> new C5Case(name, C5Programs.failing(Kind.ASSERT, C5Programs.Where.AFTER, ASYN).init(), verdict)
                .tamper(beforeConfirm(f)));
    }

    private static void popped(String name, Consumer<C5Recorder> damage, String verdict) {
        add(name, () -> new C5Case(name, C5Programs.COUNTED.get("race").make().apply(ASYN).init(), verdict)
                .missing("exhausted").tamper(new C5Recorder.Hook() {
                    @Override
                    public void afterInit(C5Recorder rec, int number) {
                        if (rec.iterations == 2) {
                            damage.accept(rec);
                        }
                    }
                }));
    }

    private record Wrapped(C5Program.M inner) implements C5Program.Shown {
        @Override
        public String text() {
            return "wrapped/" + inner.text();
        }
    }

    /** A process sends the message to another one, which does not receive. */
    private static void names(String name, Supplier<MpMessage> message) {
        raw(name, () -> {
            MpProcess.Handle to = MpProcess.spawn("a", () -> { });
            Tid tid = to.tid();
            MpProcess.spawn("b", () -> Channel.send(ASYN, tid, message.get()));
        });
    }

    private static void raw(String name, Runnable init) {
        add(name, () -> new C5Case(name, init, "REFUSED").missing("exhausted"));
    }
}
