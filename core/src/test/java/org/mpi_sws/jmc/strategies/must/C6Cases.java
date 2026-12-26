package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.C5Program.msg;
import static org.mpi_sws.jmc.strategies.must.C5Program.n;
import static org.mpi_sws.jmc.strategies.must.C5Program.state;
import static org.mpi_sws.jmc.strategies.must.C5Programs.act;
import static org.mpi_sws.jmc.strategies.must.C5Programs.choose;
import static org.mpi_sws.jmc.strategies.must.C5Programs.s;
import static org.mpi_sws.jmc.strategies.must.C5Programs.seq;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.strategies.must.C5Program.Behaviour;
import org.mpi_sws.jmc.strategies.must.C5Program.End;
import org.mpi_sws.jmc.strategies.must.C5Program.Fail;
import org.mpi_sws.jmc.strategies.must.C5Program.Kind;
import org.mpi_sws.jmc.strategies.must.C5Program.Recv;
import org.mpi_sws.jmc.strategies.must.C6Machine.Proc;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * The cases by name; {@code @off} at the end: without the debug checks.
 *
 * <ul>
 *   <li>{@code loop/<machine>/<model>}, {@code raw/<machine or hidden>/<model>}, {@code hidden/<program>/<model>};
 *   <li>{@code budget/<events>/<machine>/<model>}, {@code rawbudget/...};
 *   <li>{@code random/<number>/<model>/<pick>}; {@code wild/<number>/<model>/<ok|fail>}: finite programs that declare
 *       one of two states without a reason, so O-D is mostly violated, and the definition of the cut alone decides;
 *   <li>{@code corpus/<program>/<model>}: the counted programs and those with payloads of commit 5;
 *   <li>{@code twice/<kind of item>/<machine>/<model>}: O6.6;
 *   <li>{@code eval/<mode>/<call>/<model>}, {@code defect/<name>}, {@code fail/<kind>/<where>/<model>};
 *   <li>the names of {@link #SINGLE}.
 * </ul>
 */
final class C6Cases {

    private static final CommunicationModel ASYN = CommunicationModel.ASYN;

    static final Map<String, Supplier<C6Case>> SINGLE = new LinkedHashMap<>();

    private C6Cases() {}

    static C6Case byName(String name) {
        boolean off = name.endsWith(C5Cases.OFF);
        String plain = off ? name.substring(0, name.length() - C5Cases.OFF.length()) : name;
        C6Case c = make(plain);
        if (off) {
            c.debug = false;
        }
        return c;
    }

    private static CommunicationModel model(String name) {
        return CommunicationModel.valueOf(name.toUpperCase(Locale.ROOT));
    }

    private static C6Case make(String name) {
        String[] f = name.split("/");
        return switch (f[0]) {
            case "loop" -> machine(name, f[1], f[2]).hand(C6Programs.HAND.get(f[1]));
            case "hidden" -> new C6Case(name, C6Programs.HIDDEN.get(f[1]).apply(model(f[2])))
                    .hand(C6Programs.HAND.get(f[1]));
            case "raw" -> (C6Programs.MACHINES.containsKey(f[1]) ? machine(name, f[1], f[2])
                    : new C6Case(name, C6Programs.HIDDEN.get(f[1]).apply(model(f[2])))).mode(C6Oracle.Mode.RAW)
                    .hand(C6Programs.HAND.get("raw/" + f[1]));
            case "budget" -> machine(name, f[2], f[3]).budget(Long.parseLong(f[1]));
            case "rawbudget" -> machine(name, f[2], f[3]).budget(Long.parseLong(f[1])).mode(C6Oracle.Mode.RAW);
            case "random" -> {
                C6Programs.Pick kind = C6Programs.Pick.valueOf(f[3]);
                C6Machine m = C6Programs.pick(Integer.parseInt(f[1]), model(f[2]), kind);
                yield new C6Case(name, m.program(model(f[2]))).budget(kind == C6Programs.Pick.BUDGET
                        ? C6Programs.SMALL_BUDGET : C6Programs.RANDOM_EVENTS);
            }
            case "wild" -> new C6Case(name, wild(Integer.parseInt(f[1]), model(f[2]), f[3].equals("fail")));
            case "fail" -> new C6Case(name, C5Programs.failing(Kind.valueOf(f[1]), C5Programs.Where.valueOf(f[2]),
                    model(f[3])));
            case "corpus" -> new C6Case(name, (C5Programs.COUNTED.containsKey(f[1]) ? C5Programs.COUNTED.get(f[1])
                    : C5Programs.PAYLOAD.get(f[1])).make().apply(model(f[2])));
            case "twice" -> twice(name, f[1], f[2], f[3]);
            case "c8" -> C8Programs.normal(name);
            case "recorded" -> C8Recorded.with(name.substring("recorded/".length()));
            case "commit6" -> C8Commit6.with(name.substring("commit6/".length()));
            case "eval" -> evaluation(name, C5Probe.Mode.valueOf(f[1]), Integer.parseInt(f[2]), model(f[3]));
            default -> {
                Supplier<C6Case> single = SINGLE.get(name);
                if (single == null) {
                    throw new IllegalArgumentException("no case " + name);
                }
                yield single.get();
            }
        };
    }

    private static C6Case machine(String name, String machine, String model) {
        C6Machine m = C6Programs.MACHINES.get(machine);
        C6Case c = new C6Case(name, m.program(model(model)));
        c.machine = m;
        return c;
    }

    private static C5Program wild(int number, CommunicationModel model, boolean failures) {
        for (long seed = 3_000_000L * (number + 1); ; seed++) {
            C5Program p = C5Programs.random(seed, model, failures, true, true);
            C6Oracle.Result o = C6Oracle.explore(p, C6Oracle.Mode.DECLARED, Integer.MAX_VALUE, 4_000);
            if (!o.overflow() && o.terminals().size() >= 2 && o.terminals().size() <= 150
                    && o.kinds().isEmpty() != failures && (o.inconsistent() || o.cut() > 0)) {
                return p;
            }
        }
    }

    /** Two clients: their messages and states are compared by the cutoff test in every iteration. */
    private static C6Case evaluation(String name, C5Probe.Mode mode, int at, CommunicationModel model) {
        C6Case c = new C6Case(name, C6Programs.MACHINES.get("reply2").program(model));
        if (at == 0) {
            return c;
        }
        c.bombAt = at;
        c.bomb = mode;
        c.verdict(switch (mode) {
            case THROW, CALL -> "EVALUATION";
            case LOOP -> "TIME";
            case LATCH -> "REFUSED";
        }).missing("itemInProgress", "exhausted");
        return mode == C5Probe.Mode.LOOP ? c.limits(2_000, 500) : c;
    }

    /**
     * The first item of a kind is queued twice, so its branch is explored twice. O6.6: the debug check meets the first
     * end graph of the branch again. Without it nothing is wrong but the counts: O6.6 is no premise of SAFE.
     */
    private static C6Case twice(String name, String kind, String machine, String model) {
        boolean[] done = {false};
        C6Case c = machine(name, machine, model).tamper(new C5Recorder.Hook() {
            @Override
            public void beforePop(C5Recorder rec) {
                done[0] = done[0] || C6Adapter.duplicateNext(rec.real, kind);
            }
        });
        return c.check(x -> {
            x.reached(done[0], "no such item was the next one");
            Verdict v = x.result().verdict();
            if (Boolean.getBoolean("jmc.must.checkCutoff")) {
                x.expect(v.reason() == Verdict.Reason.ENGINE, "a repeated end graph gave " + v);
                x.expect(x.result().certificate().missing().contains("exhausted"), "the run was exhausted");
            } else {
                x.expect(v.kind() == Verdict.Kind.SAFE, "without the debug checks " + v);
                List<String> all = x.recorder().executions;
                x.expect(Set.copyOf(all).size() < all.size(), "no execution was repeated: " + all);
            }
        }).verdict("ENGINE", C5Case.SAFE);
    }

    static List<String> single(String prefix) {
        return SINGLE.keySet().stream().filter(x -> x.startsWith(prefix)).toList();
    }

    /** {@code <group>/<program>/<model>} for all programs and both models. */
    static List<String> all(String group, Iterable<String> programs) {
        List<String> names = new ArrayList<>();
        for (String p : programs) {
            C5Cases.MODELS.forEach(m -> names.add(group + "/" + p + "/" + m));
        }
        return names;
    }

    private static void add(String name, Supplier<C6Case> make) {
        SINGLE.put(name, make);
    }

    // ---------------------------------------------------------------- programs written with the API

    /** What is put around the body of a process. */
    private interface Around {
        void run(Runnable body);
    }

    private static void send(CommunicationModel m, Tid to, C5Program.M message) {
        C5Probe.sent(message);
        Channel.send(m, to, message);
    }

    private static C5Program.M recv(CommunicationModel m) {
        return (C5Program.M) Channel.recv(m, new C5Probe.Guard(x -> true));
    }

    /** The machines reply1, reply2 and reply-and-waiting, with something around the bodies. */
    private static Runnable reply(CommunicationModel m, int clients, boolean third, Around client, Around server,
                                  Around waiting) {
        return () -> {
            List<MpProcess.Pending> made = new ArrayList<>();
            for (int p = 0; p <= clients + (third ? 1 : 0); p++) {
                made.add(MpProcess.create("r" + p));
            }
            Tid to = made.get(clients).tid();
            for (int p = 0; p < clients; p++) {
                Tid self = made.get(p).tid();
                made.get(p).start(() -> client.run(() -> {
                    while (true) {
                        MpProcess.checkpoint(state("h"));
                        send(m, to, msg(1, self, List.of()));
                        recv(m);
                    }
                }));
            }
            made.get(clients).start(() -> server.run(() -> {
                while (true) {
                    MpProcess.checkpoint(state("s"));
                    send(m, recv(m).who(), msg(5));
                }
            }));
            if (third) {
                made.get(clients + 1).start(() -> waiting.run(() -> {
                    MpProcess.checkpoint(state("0"));
                    recv(m);
                }));
            }
        };
    }

    private static final Around PLAIN = Runnable::run;

    private static final Around THROWS_AT_THE_END = body -> {
        try {
            body.run();
        } finally {
            throwNow();
        }
    };

    private static void throwNow() {
        throw new IllegalStateException("a cleanup of the program");
    }

    private static void loopForEver() {
        while (true) {
            Thread.onSpinWait();
        }
    }

    static {
        for (String model : C5Cases.MODELS) {
            CommunicationModel m = model(model);
            // N1.
            Map<String, Around> catching = new LinkedHashMap<>();
            catching.put("runtime", body -> {
                try {
                    body.run();
                } catch (RuntimeException e) {
                    // the program swallows it
                }
            });
            catching.put("throwable", body -> {
                try {
                    body.run();
                } catch (Throwable e) {
                    // the program swallows it
                }
            });
            catching.forEach((what, around) -> {
                for (int clients : new int[] {1, 2}) {
                    String name = "cleanup/catch-" + what + "-" + clients + "/" + model;
                    String like = "reply" + clients;
                    add(name, () -> new C6Case(name, C6Programs.MACHINES.get(like).program(m),
                            reply(m, clients, false, around, around, PLAIN)).hand(C6Programs.HAND.get(like)));
                }
            });
            // N4: the processes are unwound after the iteration was counted.
            String third = "cleanup/third-throws/" + model;
            add(third, () -> new C6Case(third, C6Programs.MACHINES.get("reply-and-waiting").program(m),
                    reply(m, 1, true, PLAIN, PLAIN, THROWS_AT_THE_END))
                    .hand(C6Programs.HAND.get("reply-and-waiting")));
            // The same for the processes that are cut or could have gone on.
            String all = "cleanup/all-throw/" + model;
            add(all, () -> new C6Case(all, C6Programs.MACHINES.get("reply2").program(m),
                    reply(m, 2, false, THROWS_AT_THE_END, THROWS_AT_THE_END, PLAIN))
                    .hand(C6Programs.HAND.get("reply2")));
            String both = "cleanup/both-waiting-throw/" + model;
            add(both, () -> new C6Case(both, C6Programs.MACHINES.get("both-wait").program(m), () -> {
                for (int p = 0; p < 2; p++) {
                    MpProcess.spawn("r" + p, () -> THROWS_AT_THE_END.run(() -> {
                        MpProcess.checkpoint(state("0"));
                        recv(m);
                    }));
                }
            }).hand(C6Programs.HAND.get("both-wait")));
            // N3: the server is stuck, the client is cut; either one never ends.
            Around loops = body -> {
                try {
                    body.run();
                } finally {
                    loopForEver();
                }
            };
            String server = "cleanup/server-loops/" + model;
            add(server, () -> new C6Case(server, C6Programs.MACHINES.get("reply1").program(m),
                    reply(m, 1, false, PLAIN, loops, PLAIN)).verdict("CLEANUP").limits(5_000, 500));
            String client = "cleanup/cut-client-loops/" + model;
            add(client, () -> new C6Case(client, C6Programs.MACHINES.get("reply1").program(m),
                    reply(m, 1, false, loops, PLAIN, PLAIN)).verdict("CLEANUP").limits(5_000, 500));
        }
    }

    // ---------------------------------------------------------------- the counters

    /** Before the engine is asked at a settled state in which the condition holds, once. */
    private static C5Recorder.Hook once(Predicate<C5Recorder> when, Consumer<C5Recorder> what) {
        return new C5Recorder.Hook() {
            private boolean done;

            @Override
            public void beforeNext(C5Recorder rec, boolean settled) {
                if (!done && settled && when.test(rec)) {
                    done = true;
                    what.accept(rec);
                }
            }
        };
    }

    /** 4.8 (12): a process that is named as cut must be held. */
    private static void named(String name, String machine, Set<Long> processes) {
        String full = "accounting/" + name;
        add(full, () -> {
            boolean[] called = {false};
            boolean[] latched = {false};
            return machine(full, machine, "asyn").verdict("ENGINE").missing("exhausted")
                    .tamper(once(rec -> rec.graph().nodesByStamp().size() == 2, rec -> {
                        called[0] = true;
                        C6Adapter.cut(rec.control, processes);
                        // At once: later the run ends anyway, since no process may be resumed after a cut.
                        latched[0] = rec.control.latched();
                    })).check(x -> {
                        x.reached(called[0], "no settled state with two events");
                        x.expect(latched[0], "the name was accepted");
                    });
        });
    }

    static {
        // At that state both senders have ended, and the receiver is held.
        named("ended-named-as-cut", "senders2", Set.of(2L));
        named("ended-and-held-named-as-cut", "senders2", Set.of(3L, 4L));
        named("nobody-named-as-cut", "senders2", Set.of(99L));
        named("main-named-as-cut", "senders2", Set.of(1L));
    }

    // ---------------------------------------------------------------- end graphs: 4.3, setKeepGraphs

    static {
        for (String program : List.of("reply2", "assume", "senders3", "cut-then-complete")) {
            for (Boolean keep : new Boolean[] {null, false, true}) {
                String name = "keep/" + program + "/" + keep;
                add(name, () -> {
                    int[] stored = {0};
                    C6Case c = machine(name, program, "asyn").hand(C6Programs.HAND.get(program))
                            .hook(new C5Recorder.Hook() {
                                @Override
                                public void afterReset(C5Recorder rec, int iteration) {
                                    stored[0] = Math.max(stored[0], C6Adapter.storedEnds(rec.real));
                                }
                            });
                    c.keep = keep;
                    return c.check(x -> {
                        if (keep == null || !keep) {
                            x.expect(stored[0] == 0, stored[0] + " end graphs were kept");
                        } else {
                            List<Integer> kept = C6Adapter.endGraphs(x.recorder().real);
                            List<Integer> counted = List.of((int) C6Adapter.cut(x.result()),
                                    (int) x.result().complete(), (int) x.result().blocked());
                            x.expect(kept.equals(counted), "kept " + kept + " of " + counted);
                        }
                    });
                });
            }
        }
    }

    // ---------------------------------------------------------------- the failure record: 4.5, 4.8 (8) (e)

    private static final Behaviour FAIL = act(new Fail(Kind.ASSERT));

    /** The iteration of the running check; only for the program that breaks A-det on purpose. */
    private static volatile int iteration;

    private static C5Recorder.Hook confirm(BiConsumer<C5Recorder, boolean[]> after) {
        return new C5Recorder.Hook() {
            @Override
            public boolean confirm(C5Recorder rec, BooleanSupplier real) {
                boolean[] answer = {real.getAsBoolean()};
                after.accept(rec, answer);
                return answer[0];
            }
        };
    }

    static {
        // The expected values of T7 written out; every UNSAFE case is compared with the recorder in C6Child.
        add("record/tick", () -> machine("record/tick", "bad-tick", "asyn").verdict(C5Case.UNSAFE).check(x -> {
            C6Adapter.View v = C6Adapter.view(x.result());
            x.expect(v.process() == 3 && v.ownEvents() == 5, "process " + v.process() + " after " + v.ownEvents());
            x.expect(v.prefix().get(2L).equals(List.of("S1:0/2", "R1#0", "S1:1/2", "R1#1", "S1:2/2"))
                    && v.prefix().get(3L).equals(List.of("R0#0", "S0:5/2", "R0#1", "S0:5/2", "R0#2")),
                    "events " + v.prefix());
            x.expect(v.status().equals(Map.of(2L, "open", 3L, "failing")), "statuses " + v.status());
            x.expect(v.after().get(3L).get(4).equals("unknown"), "the segment that failed: " + v.after());
            x.expect(v.initial().equals(Map.of(2L, "declared", 3L, "declared")), "initial " + v.initial());
        }));
        // Three numbers that differ and are not 0, so that no two can be exchanged. The design does not fix the order of
        // the choices; if the failure does not come last, the case says nothing.
        add("record/three-different-counts", () -> machine("record/three-different-counts", "bad-after-every-end",
                "asyn").verdict(C5Case.UNSAFE).check(x -> {
                    x.reached(x.recorder().iterations == 8, "the failure came in iteration "
                            + x.recorder().iterations);
                    // The iteration, and before it cut/complete/blocked.
                    String found = C6Adapter.view(x.result()).statistics();
                    String text = C6Adapter.view(x.result()).text();
                    x.expect(found.equals("8 4/1/2"), "statistics " + found + ", by hand 8 4/1/2");
                    x.expect(text.contains("iteration=8 before: complete=1 blocked=2 cut=4"), "printed " + text);
                }));
        add("record/left-out-events", () -> machine("record/left-out-events", "bad-with-noise", "asyn")
                .verdict(C5Case.UNSAFE).check(x -> {
                    C6Adapter.View v = C6Adapter.view(x.result());
                    // The first process ended after two events that are not before the failure.
                    x.expect(v.status().equals(Map.of(2L, "open", 3L, "ended", 4L, "failing", 5L, "ended")),
                            "statuses " + v.status());
                    x.expect(v.prefix().get(2L).isEmpty(), "events of the first process: " + v.prefix());
                }));
        // The second iteration rebuilds a graph with three events; the first process fails before its first one. The
        // causal prefix is empty, whatever the popped graph has.
        add("record/nothing-of-the-popped-graph", () -> {
            Behaviour first = (env, got) -> (iteration == 1 ? seq() : FAIL).next(env, got);
            C5Program p = new C5Program("popped", ASYN, List.of(first, seq(C5Programs.r()), seq(s(1, 1)),
                    seq(s(1, 2))));
            Runnable init = p.init();
            C6Case c = new C6Case("record/nothing-of-the-popped-graph", p, () -> {
                iteration++;
                init.run();
            }).verdict(C5Case.UNSAFE);
            // The oracle knows no program that changes.
            c.tampered = true;
            return c.check(x -> {
                x.reached(iteration == 2 && x.recorder().othersInGuide, "no guide was open: iteration " + iteration);
                x.expect(C6Adapter.view(x.result()).prefix().values().stream().allMatch(List::isEmpty),
                        "events " + C6Adapter.view(x.result()).prefix());
            });
        });
        // No record without UNSAFE, although the engine confirmed the failure and has made one.
        add("record/not-confirmed", () -> machine("record/not-confirmed", "bad-tick", "asyn").verdict("DRIFT")
                .hook(confirm((rec, answer) -> answer[0] = false)).missing("itemInProgress", "exhausted"));
        add("record/latched-before", () -> machine("record/latched-before", "bad-tick", "asyn").verdict("REFUSED")
                .hook(confirm((rec, answer) -> rec.control.refuse("during the confirmation")))
                .missing("itemInProgress", "exhausted"));
    }

    // ---------------------------------------------------------------- damage before the cutoff test: 4.8 (9)

    private static final EventKey READ = new EventKey(4, 0);
    private static final EventKey SOURCE = new EventKey(3, 2);

    /**
     * Task 2 sends 2 to task 4. Task 3 has a choice, a send of 9 to task 2 and the send of 1 that task 4 reads. Task 4
     * waits then for a message that never comes, so its receive is tested at the next settled state. Task 5 has no
     * event. The graph is damaged at that state.
     *
     * @param validated whether {@code PrefixKey.validate} is the first to look at it, without the debug checks
     */
    private static void defect(String name, boolean blocking, boolean validated, Consumer<Graph> damage) {
        String full = "defect/" + name;
        add(full, () -> {
            C5Program p = new C5Program("defect", ASYN, List.of(seq(s(2, 2)), seq(choose(2), s(0, 9), s(2, 1)),
                    seq(act(new Recv(blocking, m -> n(m) == 1)), C5Programs.r(3)), seq()));
            boolean[] done = {false};
            C6Case c = new C6Case(full, p).verdict("ENGINE").missing("itemInProgress", "exhausted")
                    .tamper(once(rec -> rec.graph().task(4).size() == 1 && rec.graph().node(READ).rf != null, rec -> {
                        done[0] = true;
                        damage.accept(rec.graph());
                    }));
            c.prefixChecks = false;
            return c.check(x -> {
                x.reached(done[0], "the receive was never the last event");
                x.expect(x.recorder().thrown != null, "the engine did not throw");
                x.expect(!x.recorder().thrownInEvaluation, "thrown inside an evaluation");
                x.expect(!validated || Boolean.getBoolean("jmc.must.checkCutoff") || x.recorder().thrownByValidate,
                        "not found by PrefixKey.validate");
            });
        });
    }

    static {
        // One case for each kind of Graph.defect, then those of PrefixKey.checkEvents and of the declarations.
        defect("position", true, true, g -> Collections.swap(C5Adapter.tasks(g, 3), 0, 1));
        defect("source-and-bottom", false, true, g -> g.node(READ).bottom = true);
        defect("source-is-no-send", true, true, g -> g.node(READ).rf = new EventKey(3, 0));
        defect("source-outside-the-prefix", true, true, g -> g.node(READ).rf = new EventKey(2, 0));
        defect("absent-source", true, false, g -> g.node(READ).rf = new EventKey(3, 9));
        defect("no-reader", true, true, g -> C5Adapter.readers(g).remove(SOURCE));
        defect("reader-that-does-not-read", true, true, g -> C5Adapter.readers(g).put(new EventKey(3, 1), READ));
        defect("predecessor-outside-the-prefix", true, true, g -> C5Adapter.setPredecessors(g.node(READ),
                Set.of(new EventKey(2, 0))));
        defect("clock-too-small", true, true, g -> g.node(READ).clock = new int[0]);
        defect("clock-too-large", true, true, g -> {
            Graph.Node r = g.node(READ);
            int slot = r.slots.find(2);
            int[] clock = new int[Math.max(r.clock.length, slot + 1)];
            Arrays.fill(clock, -1);
            System.arraycopy(r.clock, 0, clock, 0, r.clock.length);
            clock[slot] = 0;
            r.clock = clock;
        });
        defect("blocking-bottom", true, false, g -> {
            g.node(READ).rf = null;
            g.node(READ).bottom = true;
        });
        defect("unknown-declaration-before-the-last-one", true, true,
                g -> g.node(new EventKey(3, 0)).after = Declaration.UNKNOWN);
        defect("unknown-initial-declaration-without-events", true, false, g -> C5Adapter.forgetInitial(g, 5));
    }

    // ---------------------------------------------------------------- wrong declarations

    static {
        // The last receive of 1 has the key of the first one, with another action.
        add("declaration/detected", () -> new C6Case("declaration/detected", C5Programs.inconsistentDeclaration())
                .verdict(C5Adapter.INCONSISTENT_DECLARATION));
        // Each declared state is another object, compared by identity: no key repeats, nothing is cut, and the loop uses
        // up the budget.
        add("declaration/never-equal", () -> {
            C5Program p = new C6Machine("never-equal", List.of(new Proc("0", (env, x) -> new C5Program.Choose(2),
                    C6Machine.then(x -> x), x -> false))).program(ASYN);
            return new C6Case("declaration/never-equal", p, () -> MpProcess.spawn("r0", () -> {
                while (true) {
                    MpProcess.checkpoint(new Object());
                    Nondet.chooseIndex(2);
                }
            })).budget(6);
        });
    }

    // ---------------------------------------------------------------- mutants that no other case kills

    /** Two of them are equal only if they are one object, but have one key if the elements are equal. */
    private record Cells(int[] cells) implements MpMessage {}

    static {
        // R reads 2 and then 1. In the second iteration, which replays both, its first guard accepts 1 as well.
        add("mutant/earlier-message-read-later", () -> {
            Behaviour first = (env, got) -> {
                boolean all = iteration > 1;
                return new Recv(true, m -> all || n(m) == 2);
            };
            C5Program p = new C5Program("read-later", CommunicationModel.P2P, List.of(seq(first, C5Programs.r()),
                    seq(s(0, 1), s(0, 2)), seq(choose(2))));
            Runnable init = p.init();
            C6Case c = new C6Case("mutant/earlier-message-read-later", p, () -> {
                iteration++;
                init.run();
            }).verdict("DRIFT").missing("itemInProgress", "exhausted");
            // The oracle knows no program that changes.
            c.tampered = true;
            return c.check(x -> x.reached(!x.recorder().executions.isEmpty() && iteration == 2, "iteration " + iteration
                    + " after " + x.recorder().executions));
        });
        // As twice/*, but the repeated branch sends a message that has an array. O-val asks for no more than equal
        // elements, so the two ends are the same.
        add("mutant/repeated-end-with-an-array", () -> {
            boolean[] done = {false};
            C6Case c = new C6Case("mutant/repeated-end-with-an-array", new C5Program("array", ASYN,
                    List.of(seq(choose(2), s(1, 5)), seq())), () -> {
                        MpProcess.Pending a = MpProcess.create("r0");
                        MpProcess.Pending b = MpProcess.create("r1");
                        Tid to = b.tid();
                        a.start(() -> {
                            Nondet.chooseIndex(2);
                            Channel.send(ASYN, to, new Cells(new int[] {5}));
                        });
                        b.start(() -> { });
                    }).verdict("ENGINE").missing("exhausted").tamper(new C5Recorder.Hook() {
                        @Override
                        public void beforePop(C5Recorder rec) {
                            done[0] = done[0] || C6Adapter.duplicateNext(rec.real, "Nondet");
                        }
                    });
            return c.check(x -> x.reached(done[0], "no choice was the next item"));
        });
        // Without the debug checks nothing but the size shows that the queued graph has got one event more.
        add("mutant/queued-graph-over-the-budget", () -> {
            boolean[] done = {false};
            C6Case c = new C6Case("mutant/queued-graph-over-the-budget", new C5Program("two-choices", ASYN,
                    List.of(seq(choose(2), choose(2))))).budget(2).verdict("ENGINE")
                    .missing("itemInProgress", "exhausted").tamper(new C5Recorder.Hook() {
                        @Override
                        public void beforePop(C5Recorder rec) {
                            List<Object> queue = C5Adapter.queue(rec.real);
                            if (!done[0] && !queue.isEmpty() && C5Adapter.graphOf(queue.get(0)).size() == 1) {
                                done[0] = true;
                                C5Adapter.graphOf(queue.get(0)).append(2L, new MpLabel.Nondet(2, 0), null);
                            }
                        }
                    });
            return c.check(x -> {
                x.reached(done[0], "no queued graph with one event");
                x.expect("initIteration".equals(x.result().verdict().detail()), "found in "
                        + x.result().verdict().detail());
            });
        });
    }

    /** U of the next program: {@code loop { cp(b); receive; if stop: [choose; send f to P;] end; send m to U; send x to Q }}. */
    private static C5Program.Act echo(List<Object> got) {
        int i = 0;
        while (i < got.size()) {
            if (n(got.get(i++)) == 1) {
                return i == got.size() ? new C5Program.Choose(2) : i + 1 == got.size() && (Integer) got.get(i) == 1
                        ? new C5Program.Send(0, msg(5)) : new End();
            }
            if (i++ == got.size()) {
                return new C5Program.Send(2, msg(3));
            }
            if (i++ == got.size()) {
                return new C5Program.Send(1, msg(4));
            }
        }
        return new C5Program.Declare(state("b"), new Recv(true, m -> true));
    }

    static {
        // Messages: stop 1, k 2, m 3, x 4, f 5. O-D holds, and the number of values is infinite. P sends m (event e);
        // Q reads x (event w). [e] and [w] have the same value, and w is not in [e], so P is not cut. In iteration 2,
        // which has e and w in its guide, U sends f, and P reads it as the 12th event and fails.
        add("mutant/later-witness-with-od", () -> new C6Case("mutant/later-witness-with-od",
                new C5Program("later-witness", ASYN, List.of(
                        seq(C5Programs.r(2), s(2, 3), C5Programs.r(5), act(new Fail(Kind.ASSERT))),
                        forever(List.of(s(2, 1), s(0, 2)), C5Programs.in("d", C5Programs.r())),
                        (env, got) -> echo(got)))).budget(14).verdict(C5Case.UNSAFE).check(x -> {
                            String e = x.recorder().failurePrefix;
                            int events = e == null ? 0 : e.split("[ |]+").length;
                            x.expect(events == 11 && x.recorder().iterations == 2, "the failure is in iteration "
                                    + x.recorder().iterations + " after " + x.recorder().failurePrefix);
                        }));
        // [rk] and [rx] have the same value; rk has a successor, and rx is not in its past. O-D holds.
        C5Cases.MODELS.forEach(model -> {
            String name = "mutant/cutoff-test-of-an-event-with-successor/" + model;
            add(name, () -> new C6Case(name, new C5Program("producer", model(model.toString()), List.of(
                    forever(List.of(s(1, 1)), C5Programs.in("d", C5Programs.r())),
                    forever(List.of(C5Programs.r()), C5Programs.in("c", s(0, 2)))))).budget(8)
                    .verdict(C6Adapter.BUDGET));
        });
    }

    /** The steps in order, then the last one for ever. */
    private static Behaviour forever(List<Behaviour> first, Behaviour loop) {
        return (env, got) -> (got.size() < first.size() ? first.get(got.size()) : loop).next(env, got);
    }

    // ---------------------------------------------------------------- a budget that is met in the last branch

    static {
        // The choice 0 needs 1 event and the choice 1 needs 3.
        Behaviour branch = (env, got) -> got.isEmpty() ? new C5Program.Choose(2)
                : got.size() < 3 && (Integer) got.get(0) == 1 ? new C5Program.Choose(2) : new End();
        for (long events : new long[] {2, 3}) {
            String name = "branch/" + events;
            add(name, () -> new C6Case(name, new C5Program("branch", ASYN, List.of(branch))).budget(events)
                    .verdict(events == 3 ? C5Case.SAFE : C6Adapter.BUDGET).check(x -> x.expect(events == 3
                            || x.recorder().executions.size() == 1, "counted " + x.recorder().executions)));
        }
    }

    /** All names with the given numbers of events. */
    static List<String> budgets(String group, String machine, long... events) {
        List<String> names = new ArrayList<>();
        for (long e : events) {
            C5Cases.MODELS.forEach(m -> names.add(group + "/" + e + "/" + machine + "/" + m));
        }
        return names;
    }
}
