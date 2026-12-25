package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.C5Program.M;
import static org.mpi_sws.jmc.strategies.must.C5Program.msg;
import static org.mpi_sws.jmc.strategies.must.C5Program.n;
import static org.mpi_sws.jmc.strategies.must.C5Program.state;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.strategies.must.C5Program.Act;
import org.mpi_sws.jmc.strategies.must.C5Program.Assume;
import org.mpi_sws.jmc.strategies.must.C5Program.Behaviour;
import org.mpi_sws.jmc.strategies.must.C5Program.Choose;
import org.mpi_sws.jmc.strategies.must.C5Program.Declare;
import org.mpi_sws.jmc.strategies.must.C5Program.End;
import org.mpi_sws.jmc.strategies.must.C5Program.Fail;
import org.mpi_sws.jmc.strategies.must.C5Program.Kind;
import org.mpi_sws.jmc.strategies.must.C5Program.Recv;
import org.mpi_sws.jmc.strategies.must.C5Program.Send;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

/**
 * The programs, with their numbers of complete and blocked executions derived by hand from the semantics. {@code r}
 * is a blocking receive, {@code t} a non-blocking one, {@code sN} a send of the value N; processes are A, B, C with the
 * ids 2, 3, 4.
 */
final class C5Programs {

    private C5Programs() {}

    /** Hand-derived numbers: complete and blocked, asyn then p2p. */
    record Counted(Function<CommunicationModel, C5Program> make, int completeAsyn, int blockedAsyn, int completeP2p,
                   int blockedP2p) {
        int complete(CommunicationModel m) {
            return m == CommunicationModel.P2P ? completeP2p : completeAsyn;
        }

        int blocked(CommunicationModel m) {
            return m == CommunicationModel.P2P ? blockedP2p : blockedAsyn;
        }
    }

    // ---------------------------------------------------------------- pieces

    /** The steps in order, then the end. */
    static Behaviour seq(Behaviour... steps) {
        return (env, got) -> got.size() < steps.length ? steps[got.size()].next(env, got) : new End();
    }

    static Behaviour s(int dst, int value) {
        return (env, got) -> new Send(dst, msg(value));
    }

    static Behaviour r() {
        return (env, got) -> new Recv(true, m -> true);
    }

    static Behaviour r(int value) {
        return (env, got) -> new Recv(true, m -> n(m) == value);
    }

    static Behaviour t() {
        return (env, got) -> new Recv(false, m -> true);
    }

    static Behaviour choose(int options) {
        return (env, got) -> new Choose(options);
    }

    static Behaviour act(Act a) {
        return (env, got) -> a;
    }

    /** Declares the state, then goes on with the step. */
    static Behaviour in(String state, Behaviour step) {
        return (env, got) -> new Declare(state(state), step.next(env, got));
    }

    private static final Act ASSUME = new Assume();

    private static Function<CommunicationModel, C5Program> program(String name, Behaviour... processes) {
        return model -> new C5Program(name, model, List.of(processes));
    }

    // ---------------------------------------------------------------- the enumeration programs

    static final Map<String, Counted> COUNTED = new LinkedHashMap<>();

    private static void add(int completeAsyn, int blockedAsyn, int completeP2p, int blockedP2p, String name,
                            Behaviour... processes) {
        COUNTED.put(name, new Counted(program(name, processes), completeAsyn, blockedAsyn, completeP2p, blockedP2p));
    }

    private static void add(int complete, int blocked, String name, Behaviour... processes) {
        add(complete, blocked, complete, blocked, name, processes);
    }

    private static Tid who(Object message) {
        return ((M) message).who();
    }

    static {
        // One source for each receive.
        add(1, 0, "pair", seq(r()), seq(s(0, 1)));
        // A reads B or C.
        add(2, 0, "race", seq(r()), seq(s(0, 1)), seq(s(0, 2)));
        // Two orders.
        add(2, 0, "race2", seq(r(), r()), seq(s(0, 1)), seq(s(0, 2)));
        // One sender: any order under asyn, the order of sending under p2p. Under p2p the revisit is inconsistent.
        add(2, 0, 1, 0, "fifo", seq(r(), r()), seq(s(0, 1), s(0, 2)));
        // 3! orders; under p2p 1 before 2: 3.
        add(6, 0, 3, 0, "three", seq(r(), r(), r()), seq(s(0, 1), s(0, 2)), seq(s(0, 3)));
        // Non-blocking: 0 sources; 1 source; 3 sources of one sender, of which p2p offers the first only.
        add(1, 0, "try0", seq(t()), seq());
        add(2, 0, "try1", seq(t()), seq(s(0, 1)));
        add(4, 0, 2, 0, "try3", seq(t()), seq(s(0, 1), s(0, 2), s(0, 3)));
        // Both nothing 1; one reads: 2 receives times the messages it may read (2, under p2p 1); both read: 2, or 1.
        add(7, 0, 4, 0, "tryTry", seq(t(), t()), seq(s(0, 1), s(0, 2)));
        add(7, 0, "tryTwoSenders", seq(t(), t()), seq(s(0, 1)), seq(s(0, 2)));
        // t reads ⊥: then r has 2 sources; t reads one: r reads the other.
        add(4, 0, "tryThenRecv", seq(t(), r()), seq(s(0, 1)), seq(s(0, 2)));
        // All four combinations; none has a cycle.
        add(4, 0, "sendThenTry", seq(s(1, 1), t()), seq(s(0, 2), t()));
        // If both read, the reads are before the sends: a cycle of porf. 4 - 1.
        add(3, 0, "tryThenSend", seq(t(), s(1, 1)), seq(t(), s(0, 2)));
        // Choices: 3 values; one option is no event.
        add(3, 0, "choose3", seq(r()), seq(choose(3), (env, got) -> new Send(0, msg((Integer) got.get(0)))));
        add(1, 0, "choose1", seq(r()), seq(choose(1), (env, got) -> new Send(0, msg((Integer) got.get(0)))));
        // Two sources times two choices after it, where the choice is deleted by the revisit.
        add(4, 0, "recvThenChoose", seq(r(), choose(2)), seq(s(0, 1)), seq(s(0, 2)));
        // The choice is 1 when the send that would revisit comes: that revisit is not maximal. 2 choices, 2 sources.
        add(4, 0, "chooseBetween", seq(r()), seq(s(0, 1), choose(2)), seq(s(0, 2)));
        // Three choices, deleted by the revisit: in the receiver, in the first sender, in a process that does nothing
        // else. 3 choices times 2 sources. The send of the last process revisits A in one of the three branches only,
        // that of the first choice. A search that revisits in the branches 1 and 2 instead makes the 3 executions in which A
        // reads 2 twice: 9 iterations. With 2 choices there is one other branch, and nothing would be seen.
        add(6, 0, "recvThenChoose3", seq(r(), choose(3)), seq(s(0, 1)), seq(s(0, 2)));
        add(6, 0, "chooseBetween3", seq(r()), seq(s(0, 1), choose(3)), seq(s(0, 2)));
        add(6, 0, "chooseElsewhere3", seq(r()), seq(s(0, 1)), seq(choose(3)), seq(s(0, 2)));
        // Guards: 2 first, although 1 was sent before; under p2p too, since the guard rejects 1.
        add(1, 0, "selective", seq(r(2), r()), seq(s(0, 1), s(0, 2)));
        add(0, 1, "selectiveStuck", seq(r(2), r(2)), seq(s(0, 1), s(0, 2)));
        // After 2, asyn: 1 or 3; p2p: 1 only, unread and before 3.
        add(2, 0, 1, 0, "overtaking", seq(r(2), r()), seq(s(0, 1), s(0, 2), s(0, 3)));
        // Reads 1 first: then no 1 is left. Reads 2 first (asyn only): then 1.
        add(1, 1, 0, 1, "stuckInOneOrder", seq(r(), r(1)), seq(s(0, 1), s(0, 2)));
        // Failed assumes (Lemma B): after the choice 1; by the least process while others send; by two.
        add(1, 1, "assumeChoice", seq(r()), seq(choose(2),
                (env, got) -> new Send(0, msg((Integer) got.get(0))),
                (env, got) -> (Integer) got.get(0) == 0 ? new End() : ASSUME));
        add(0, 1, "assumeLeast", seq(act(ASSUME)), seq(r()), seq(s(1, 1)));
        add(0, 1, "assumeTwo", seq(act(ASSUME)), seq(act(ASSUME)));
        // A is revisited by the send of C after B stands at its failed assume; B is not in the prefix of the send.
        add(0, 2, "assumeOutside", seq(r()), seq(s(0, 1), act(ASSUME)), seq(s(0, 2)));
        // The same, and C first reads from B.
        add(0, 2, "assumeInside", seq(r()), seq(s(0, 1), s(2, 9), act(ASSUME)), seq(r(), s(0, 2)));
        add(0, 1, "deadlock", seq(r()), seq(r()));
        add(1, 0, "silent", seq(), seq());
        // The least process is disabled at the first two selections and enabled by a later send.
        add(1, 0, "lateEnable", seq(r()), seq(r(), s(0, 1)), seq(s(1, 2)));
        // A disabled receive with a guard, enabled by the second message only.
        add(1, 0, "lateGuard", seq(r(2)), seq(r(), s(0, 1), s(0, 2)), seq(s(1, 3)));
        // A server and two clients: the two orders of service.
        Behaviour client = seq((env, got) -> new Send(0, msg(1, env.tid(1), List.of())), r());
        Behaviour client2 = seq((env, got) -> new Send(0, msg(1, env.tid(2), List.of())), r());
        Behaviour reply = (env, got) -> new Send((int) who(got.get(got.size() - 1)).raw() - 2, msg(5));
        add(2, 0, "twoClients", seq(r(), reply, r(), reply), client, client2);
        // C reads A and B in either order: the send of B is porf-after that of A, which asyn and p2p do not look at.
        add(2, 0, "triangle", seq(s(1, 1), s(2, 2)), seq(r(), s(2, 3)), seq(r(), r()));
        // A process sends to itself.
        add(1, 0, "self", seq(s(0, 1), r()), seq());
        add(2, 0, "selfAndOther", seq(s(0, 1), r()), seq(s(0, 2)));
        // Declarations change nothing.
        add(2, 0, "declared", seq(in("a", r()), in("b", r()), in("c", (env, got) -> new End())),
                seq(in("x", s(0, 1))), seq(s(0, 2), in("y", (env, got) -> new End())));
    }

    // ---------------------------------------------------------------- payloads (DESIGN-A.md section 5; N5, N6)

    static final Map<String, Counted> PAYLOAD = new LinkedHashMap<>();

    private static void payload(int complete, int blocked, String name, Behaviour... processes) {
        PAYLOAD.put(name, new Counted(program(name, processes), complete, blocked, complete, blocked));
    }

    private static Behaviour guarded(Predicate<MpMessage> guard) {
        return (env, got) -> new Recv(true, guard);
    }

    private static Behaviour names(int dst, int process) {
        return (env, got) -> new Send(dst, msg(process, env.tid(process), List.of()));
    }

    private static Behaviour carries(int dst, int value, boolean linked) {
        return (env, got) -> new Send(dst, msg(value, env.tid(0),
                linked ? new LinkedList<>(List.of(env.tid(0))) : new ArrayList<>(List.of(env.tid(0)))));
    }

    private static boolean linked(MpMessage m) {
        return ((M) m).via().getClass() == LinkedList.class;
    }

    private static final Behaviour FAIL = act(new Fail(Kind.ASSERT));

    static {
        // -1: a failure is reached, no counts.
        // The program of section 5: the receive is satisfied, and the assertion after it fails.
        payload(-1, -1, "role", seq(), seq(guarded(m -> who(m).role().equals("r0")), FAIL), seq(names(1, 0)));
        // The receiver has the least id, so its receive is held first and tested when the send has come.
        payload(-1, -1, "roleHeld", seq(guarded(m -> who(m).role().equals("r1")), FAIL), seq(names(0, 1)));
        // The mirror image: only a copy without the role satisfies the guard.
        payload(0, 1, "noRole", seq(guarded(m -> who(m).role().isEmpty()), FAIL), seq(names(0, 1)));
        // Revisit and replay: first C's message, then none is left with the role r2; or first B's, then C's.
        payload(1, 1, "roleRevisit", seq(guarded(m -> !who(m).role().isEmpty()),
                guarded(m -> who(m).role().equals("r2"))), seq(names(0, 1)), seq(names(0, 2)));
        // The same, and the receive is read again in a popped graph because of a later choice.
        payload(2, 1, "rolePopped", seq(guarded(m -> !who(m).role().isEmpty()),
                guarded(m -> who(m).role().equals("r2")), choose(2)), seq(names(0, 1)), seq(names(0, 2)));
        // The class of a container.
        payload(-1, -1, "container", seq(guarded(C5Programs::linked), FAIL), seq(carries(0, 1, false),
                carries(0, 2, true)));
        payload(1, 0, "containerTwice", seq(guarded(C5Programs::linked), guarded(m -> !linked(m))),
                seq(carries(0, 1, false)), seq(carries(0, 2, true)));
        payload(2, 0, "containerRevisit", seq(guarded(C5Programs::linked)), seq(carries(0, 1, true)),
                seq(carries(0, 2, true)));
        // An accessor that does not return its component: a copy made by accessors holds the role "twisted".
        Behaviour twist = (env, got) -> new Send(0, new C5Program.Twist(env.tid(1), new C5Probe.Leaf(1)));
        Predicate<MpMessage> real = m -> ((C5Program.Twist) m).role().equals("r1");
        payload(-1, -1, "accessor", seq(guarded(real), FAIL), seq(twist));
        payload(2, 0, "accessorRevisit", seq(guarded(real), choose(1)), seq(twist), seq(twist));
        payload(0, 1, "accessorNever", seq(guarded(real.negate()), FAIL), seq(twist));
        // A non-blocking receive whose guard sees the role.
        payload(2, 0, "tryRole", seq((env, got) -> new Recv(false, m -> who(m).role().equals("r1"))), seq(names(0, 1)));
    }

    // ---------------------------------------------------------------- failures

    /** Where the failing process fails. */
    enum Where {
        /** Before its first event, while a process with a higher id has not begun. */
        INITIAL,
        /** After a receive, in the first iteration. */
        AFTER,
        /** After the choice 1, so in the second iteration, with a guide. */
        REPLAY,
        /** After a receive that a later send revisits. */
        REVISIT
    }

    static C5Program failing(Kind kind, Where where, CommunicationModel model) {
        Behaviour fail = act(new Fail(kind));
        return switch (where) {
            case INITIAL -> program("initial", seq(fail), seq(s(0, 1), r())).apply(model);
            case AFTER -> program("after", seq(r(), fail), seq(s(0, 1), choose(2))).apply(model);
            case REPLAY -> program("replay", seq(s(1, 1)), seq(r()), seq(choose(2),
                    (env, got) -> (Integer) got.get(0) == 1 ? new Fail(kind) : new End())).apply(model);
            case REVISIT -> program("revisit", seq(r(),
                    (env, got) -> n(got.get(0)) == 2 ? new Fail(kind) : new End()), seq(s(0, 1)), seq(s(0, 2)))
                    .apply(model);
        };
    }

    // ---------------------------------------------------------------- programs in which every kind of evaluation occurs

    /**
     * Guards at a free, a held, a guided and a revisited receive, in the revisit condition and in the check of a popped
     * graph; keys at checkpoints, at replayed sends and declarations, and in the canonical form at the reset.
     */
    static C5Program evaluations(CommunicationModel model) {
        return new C5Program("evaluations", model, List.of(
                seq(in("a", (env, got) -> new Recv(true, m -> n(m) > 0)), in("b", (env, got) -> new Recv(true, m -> true)),
                        in("c", (env, got) -> new End())),
                seq(in("d", s(0, 1)), in("e", t())),
                seq(s(0, 2), s(1, 3))));
    }

    // ---------------------------------------------------------------- guards that read state of the process

    private static Behaviour from(int value, int sender) {
        return (env, got) -> new Send(0, msg(value, env.tid(sender), List.of()));
    }

    /**
     * R receives twice a message with an id that it has not seen, B and C send one message each. The guard reads a set
     * that never changes, made at the receive. With {@code fails}, R fails if its first message is from C.
     */
    static C5Program pureGuard(CommunicationModel model, int idB, int idC, boolean fails) {
        Behaviour receiver = (env, got) -> {
            if (fails && got.size() == 1 && who(got.get(0)).raw() == C5Program.task(2)) {
                return new Fail(Kind.ASSERT);
            }
            Set<Integer> seen = got.stream().map(C5Program::n).collect(Collectors.toUnmodifiableSet());
            return got.size() == 2 ? new End() : new Recv(true, m -> !seen.contains(n(m)));
        };
        return program("pureGuard", receiver, seq(from(idB, 1)), seq(from(idC, 2))).apply(model);
    }

    /**
     * O-D is violated: from the state d the first process receives once with a blocking and once with a non-blocking
     * receive. Under p2p, with the key that counts the declaration after the last event ({@code (state answers)} per
     * process and the pending messages): after the first receive {@code (d 1; b1; -)}; after the choice {@code (d; b1;
     * -)}, which is new, since the sender began in b0; after the second receive of 1 again {@code (d 1; b1; -)}, with
     * another action. No event is a cutoff. The last receive holds the process, so that this event is tested.
     *
     * <p>Revised at commit 6. The program of commit 5, a choice of 2 and then one of 3, is cut before the second choice
     * and so shows nothing: {@code another-choice-behind-a-wrong-state} in {@link C6Programs}.
     */
    static C5Program inconsistentDeclaration() {
        return program("inconsistent", seq(in("d", r()), choose(2), in("d", t()), r()),
                seq(in("b0", s(0, 1)), in("b1", s(0, 1)), in("b1", act(new End())))).apply(CommunicationModel.P2P);
    }

    // ---------------------------------------------------------------- items of the worklist, by hand

    /**
     * The items that the search pushes and drops, derived by hand from 4.1 and 4.4: at a free event the alternatives
     * ({@code Forward}, {@code Nondet}) on the graph before it; at a send for each revisited receive the graph without
     * the events after the receive that are not porf-before the send ({@code Backward}). The order is not compared.
     */
    record Items(Function<CommunicationModel, C5Program> make, CommunicationModel model, List<String> pushed,
                 List<String> dropped) {}

    static final Map<String, Items> ITEMS = new LinkedHashMap<>();

    private static void items(String name, CommunicationModel model, List<String> pushed, List<String> dropped,
                              Behaviour... processes) {
        ITEMS.put(name, new Items(program(name, processes), model, pushed, dropped));
    }

    static {
        CommunicationModel asyn = CommunicationModel.ASYN;
        CommunicationModel p2p = CommunicationModel.P2P;
        List<String> none = List.of();
        items("revisit", asyn, List.of("Backward R2#0|S0:1/2|S0:2/2"), none, seq(r()), seq(s(0, 1)), seq(s(0, 2)));
        // The same graph is consistent under asyn, and not under p2p: 1 is before 2 and unread.
        List<String> overtakes = List.of("Backward R1#1|S0:1/2 S0:2/2");
        items("overtakes-asyn", asyn, overtakes, none, seq(r(), r()), seq(s(0, 1), s(0, 2)));
        items("overtakes-p2p", p2p, overtakes, overtakes, seq(r(), r()), seq(s(0, 1), s(0, 2)));
        items("bottom-revisited", p2p, List.of("Backward T1#0|S0:1/2"), none, seq(t()), seq(s(0, 1)));
        items("choices", asyn, List.of("Nondet |N3=1", "Nondet |N3=2"), none, seq(r()),
                seq(choose(3), (env, got) -> new Send(0, msg((Integer) got.get(0)))));
        // Both messages are there when the receiver, the last process, is selected.
        items("another-source", asyn, List.of("Forward S2:1/2|S2:2/2|R1#0"), none, seq(s(2, 1)), seq(s(2, 2)),
                seq(r()));
        items("source-after-bottom", asyn, List.of("Forward S1:1/2|T0#0"), none, seq(s(1, 1)), seq(t()));
        // The choice after the receive is deleted by the revisit, and made again. In the branch with the choice 1 the
        // send of C revisits nothing: 1 is not the first choice.
        items("deleted-choice", asyn, List.of("Nondet R1#0 N2=1|S0:1/2|", "Backward R2#0|S0:1/2|S0:2/2",
                "Nondet R2#0 N2=1|S0:1/2|S0:2/2"), none, seq(r(), choose(2)), seq(s(0, 1)), seq(s(0, 2)));
        // With 3 choices: the revisit is made once, not in the branches 1 and 2. The senders differ, so p2p is the same.
        for (CommunicationModel m : List.of(asyn, p2p)) {
            String suffix = m == asyn ? "-asyn" : "-p2p";
            items("deleted-choice3" + suffix, m, List.of("Nondet R1#0 N3=1|S0:1/2|", "Nondet R1#0 N3=2|S0:1/2|",
                    "Backward R2#0|S0:1/2|S0:2/2", "Nondet R2#0 N3=1|S0:1/2|S0:2/2", "Nondet R2#0 N3=2|S0:1/2|S0:2/2"),
                    none, seq(r(), choose(3)), seq(s(0, 1)), seq(s(0, 2)));
            items("deleted-choice3-of-another" + suffix, m, List.of("Nondet R1#0|S0:1/2 N3=1|",
                    "Nondet R1#0|S0:1/2 N3=2|", "Backward R2#0|S0:1/2|S0:2/2", "Nondet R2#0|S0:1/2 N3=1|S0:2/2",
                    "Nondet R2#0|S0:1/2 N3=2|S0:2/2"), none, seq(r()), seq(s(0, 1), choose(3)), seq(s(0, 2)));
        }
        // Events after the receive that are porf-before the revisiting send are kept.
        items("kept-prefix", asyn, List.of("Backward R2#0|S0:1/2 S2:9/2|R1#1 S0:2/2"), none, seq(r()),
                seq(s(0, 1), s(2, 9), act(ASSUME)), seq(r(), s(0, 2)));
    }

    // ---------------------------------------------------------------- random programs

    /**
     * A program whose every action is a pseudo-random function of the seed, the process and its answers.
     *
     * <p>Revised at commit 6: a declared state names all answers before it, so O-D holds, no key is repeated in an
     * execution, and nothing is cut. {@link C6Cases} has the programs with repeated states.
     *
     * @param payloads whether guards may look at roles and container classes
     */
    static C5Program random(long seed, CommunicationModel model, boolean failures, boolean payloads) {
        return random(seed, model, failures, payloads, false);
    }

    /** As above; with {@code repeats} one of two states is declared, whatever happened before. */
    static C5Program random(long seed, CommunicationModel model, boolean failures, boolean payloads,
                            boolean repeats) {
        Random r = new Random(seed);
        int n = 2 + r.nextInt(2);
        int depth = n == 2 ? 4 : 3;
        List<Behaviour> processes = new ArrayList<>();
        for (int p = 0; p < n; p++) {
            int self = p;
            processes.add((env, got) -> {
                Random x = new Random(31 * (31 * seed + self) + text(got).hashCode());
                x.nextInt();
                Act a = got.size() >= depth ? new End() : randomAct(x, n, env, failures, payloads);
                return x.nextInt(4) == 0 ? new Declare(state("s" + x.nextInt(2)
                        + (repeats ? "" : " after " + text(got))), a) : a;
            });
        }
        return new C5Program("random" + seed, model, processes);
    }

    private static String text(List<Object> got) {
        StringBuilder b = new StringBuilder();
        for (Object o : got) {
            b.append(o instanceof C5Program.Shown m ? m.text() : o.toString()).append(';');
        }
        return b.toString();
    }

    private static Act randomAct(Random x, int n, C5Program.Env env, boolean failures, boolean payloads) {
        int k = x.nextInt(100);
        if (k < 40) {
            Tid who = env.tid(x.nextInt(n));
            return new Send(x.nextInt(n), msg(x.nextInt(3), who,
                    x.nextBoolean() ? new LinkedList<>(List.of(who)) : new ArrayList<>(List.of(who))));
        }
        if (k < 80) {
            int v = x.nextInt(3);
            Predicate<MpMessage> guard = switch (x.nextInt(payloads ? 6 : 4)) {
                case 0, 1 -> m -> true;
                case 2 -> m -> n(m) == v;
                case 3 -> m -> n(m) != v;
                case 4 -> m -> who(m).role().equals("r" + v % n);
                default -> C5Programs::linked;
            };
            return new Recv(k < 66, guard);
        }
        if (k < 90) {
            return new Choose(2 + x.nextInt(2));
        }
        if (k < 93) {
            return ASSUME;
        }
        if (k < 97 && failures) {
            Kind[] kinds = {Kind.ASSERT, Kind.JMC_ASSERT, Kind.DECLARED, Kind.UNDECLARED};
            return new Fail(kinds[x.nextInt(kinds.length)]);
        }
        return new End();
    }

    /** The first random program from the seed on that is neither trivial nor large. */
    static C5Program pick(int number, CommunicationModel model, boolean failures, boolean payloads) {
        for (long seed = 100_000L * (number + 1); ; seed++) {
            C5Program p = random(seed, model, failures, payloads);
            C5Oracle.Result o = C5Oracle.explore(p, 4_000);
            if (!o.overflow() && o.terminals().size() >= 3 && o.terminals().size() <= 150
                    && o.kinds().isEmpty() != failures) {
                return p;
            }
        }
    }

}
