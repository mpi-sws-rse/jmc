package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.C5Program.msg;
import static org.mpi_sws.jmc.strategies.must.C5Program.n;
import static org.mpi_sws.jmc.strategies.must.C5Program.state;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * The programs of the commit-8 tests, each with the smallest B at which an inconsistency appears, derived by hand from
 * DESIGN-A.md 4.6 and the program. B is the number of events of each process.
 */
final class C8Programs {

    static final int NEVER = 0;
    /** An INCOMPLETE with any reason, or a report. */
    static final String REJECTED = "rejected";
    static final String ANY = "any";

    /**
     * @param oracle the program for {@link C8Oracle}; null if it has none
     * @param init what is run
     * @param asyn the threshold under asyn, or {@link #NEVER}
     * @param p2p the same under p2p
     * @param instead the reason of the INCOMPLETE that is expected from {@code from} on, or a constant above; or null
     * @param cut the segments that are truncated from {@code from} on, {@code process events}; null: not fixed
     * @param maxEvents the event budget, or negative for the default
     */
    record Prog(String name, Function<CommunicationModel, C5Program> oracle,
                Function<CommunicationModel, Runnable> init, int asyn, int p2p, String instead, int from,
                List<String> cut, long maxEvents) {
        boolean isRandom() {
            return name.startsWith("random/");
        }

        int threshold(CommunicationModel m) {
            return m == CommunicationModel.P2P ? p2p : asyn;
        }

        boolean isInstead(int bound) {
            return instead != null && bound >= from;
        }

        C8Adapter.Kind expected(CommunicationModel m, int bound) {
            int t = threshold(m);
            return isInstead(bound) ? C8Adapter.Kind.INCOMPLETE : t == NEVER || bound < t ? C8Adapter.Kind.NONE_FOUND
                    : C8Adapter.Kind.INCONSISTENT;
        }

        /**
         * Two past the threshold, and at least 4, also with an event budget (row 12); for programs without one 6, which
         * is past every other threshold.
         */
        int last(CommunicationModel m) {
            return maxEvents >= 0 ? 4 : instead != null ? 3 : threshold(m) == NEVER ? 6 : Math.max(4, threshold(m) + 2);
        }
    }

    static final Map<String, Prog> ALL = new LinkedHashMap<>();

    private C8Programs() {}

    private static void add(String name, int asyn, int p2p, Behaviour... processes) {
        Function<CommunicationModel, C5Program> p = m -> new C5Program(name, m, List.of(processes));
        ALL.put(name, new Prog(name, p, m -> p.apply(m).init(), asyn, p2p, null, 0, null, -1));
    }

    private static void add(String name, int both, Behaviour... processes) {
        add(name, both, both, processes);
    }

    /** The names that begin with the group. */
    static List<String> group(String group) {
        List<String> names = ALL.keySet().stream().filter(x -> x.startsWith(group + "/")).toList();
        if (names.isEmpty()) {
            throw new IllegalArgumentException("no program in " + group);
        }
        return names;
    }

    /** All states that the programs declare, for the texts of a report. */
    static List<Object> states() {
        List<Object> all = new ArrayList<>();
        for (String s : List.of("a", "c", "d", "e", "f", "g", "x", "idle", "idle0", "idle1", "idle2", "d1", "d2",
                "s0", "s1", "Aa", "BB")) {
            all.add(state(s));
        }
        all.add(null);
        return all;
    }

    /** By name; {@code random/<number>}: a program of {@link C5Programs#random}, for {@link #randomBound}. */
    static Prog byName(String name, CommunicationModel m) {
        if (!name.startsWith("random/")) {
            return ALL.get(name);
        }
        int number = Integer.parseInt(name.substring("random/".length()));
        C5Program p = pick(number, m);
        boolean differs = number % 2 == 1;
        int t = differs ? randomBound(number) : NEVER;
        return new Prog(name, x -> p, x -> p.init(), t, t, null, 0, null, -1);
    }

    static int randomBound(int number) {
        return 1 + number / 2 % 4;
    }

    /**
     * The first program from a seed on in which some key has two entries at this bound; for an odd number two of them
     * differ, for an even one none do. With the bounds 2 and 4 the difference is in table 1 only. The expectation is
     * that of {@link C8Oracle}. Only failures that are declared.
     */
    private static C5Program pick(int number, CommunicationModel m) {
        for (long seed = 5_000_000L * (number + 1); ; seed++) {
            C5Program p = C5Programs.random(seed, m, number % 4 > 1, true, true);
            C5Oracle.Result all = C5Oracle.explore(p, 2_000);
            if (all.overflow() || !all.kinds().stream().allMatch(Kind::isUnsafe)) {
                continue;
            }
            C8Oracle.Table t = C8Oracle.table(p, randomBound(number));
            if (t.executions() >= 2 && t.executions() <= 200 && t.shared() > 0
                    && t.pairs().isEmpty() == (number % 2 == 0)
                    && (randomBound(number) % 2 == 1 || t.of(2).isEmpty())) {
                return p;
            }
        }
    }

    // ---------------------------------------------------------------- the table of 10.3: base X2

    private static final Behaviour QUIET = seq();
    private static final int REQ = 1;
    private static final int ACK = 9;
    private static final Act RECV = new Recv(true, m -> true);

    /** {@code loop { cp(c); send Req; receive }} */
    private static Behaviour client(int server) {
        return (env, got) -> got.size() % 2 == 0 ? new Declare(state("c"), new Send(server, msg(REQ))) : RECV;
    }

    private interface Round {
        /** @param n which receive this is, from 1 */
        Act answer(int n);
    }

    private interface Idle {
        /** @param before the number of rounds before */
        String state(int before);
    }

    /** {@code loop { cp(idle); receive; n++; answer(n) }}; {@code n} is not declared. */
    private static Behaviour server(Idle idle, Round round) {
        return (env, got) -> got.size() % 2 == 0 ? new Declare(state(idle.state(got.size() / 2)), RECV)
                : round.answer(got.size() / 2 + 1);
    }

    private static Act ack(int value) {
        return new Send(0, msg(value));
    }

    static {
        // Server: [R], [R S R] go on with send; [R S R S R] fails, n = 3. Key (idle, Req). 5 events.
        add("table/counter-assert", 5, client(1), server(k -> "idle", n -> n < 3 ? ack(ACK) : new Fail(Kind.ASSERT)));
        // [R]: Ack 1; [R S R]: Ack 0. Key (idle, Req). 3 events.
        add("table/ack-mod-2", 3, client(1), server(k -> "idle", n -> ack(n % 2)));
        // [R S]: declares idle; [R S R S]: declares x; both then receive. Key (idle, Req, sent). 4 events.
        add("table/declares-idle-idle-x", 4, client(1), server(k -> k < 2 ? "idle" : "x", n -> ack(ACK)));
        add("table/fully-declared", NEVER, client(1), server(k -> "idle", n -> ack(ACK)));
        // As the first one, but the counter is in the declared state.
        add("table/declared-counter", NEVER, client(1), server(k -> "idle" + k, n -> n < 3 ? ack(ACK) : new End()));

        // Main chooses, declares, and starts a process that uses the choice: refused before a process runs.
        ALL.put("table/main-chooses", new Prog("table/main-chooses", null, m -> () -> {
            int b = Nondet.chooseIndex(2);
            MpProcess.checkpoint(0);
            usesB(m, b);
        }, NEVER, NEVER, "REFUSED", 1, null, -1));
        // Main starts the processes, then declares; b is a constant.
        ALL.put("table/main-declares-after-spawn", new Prog("table/main-declares-after-spawn",
                m -> new C5Program("b", m, List.of(seq(r()),
                seq(in("d", s(0, 1)), s(0, 1)))), m -> () -> {
                    usesB(m, 1);
                    MpProcess.checkpoint(0);
                }, NEVER, NEVER, null, 0, null, -1));
    }

    private static void usesB(CommunicationModel m, int b) {
        Tid to = MpProcess.spawn("r0", () -> Channel.recv(m, x -> true)).tid();
        MpProcess.spawn("r1", () -> {
            MpProcess.checkpoint(state("d"));
            Channel.send(m, to, msg(b));
            Channel.send(m, to, msg(b));
        });
    }

    // ---------------------------------------------------------------- rows 7 to 17, derived again

    private static final Act THROW = new Fail(Kind.ASSERT);

    private static Act declares(String state, Act then) {
        return new Declare(state(state), then);
    }

    static {
        // [] : d, choose 2; [i]: d, send. Table 2, 1 event. [i S]: failed, twice, no declaration: table 1 is silent.
        add("table/row7", 1, (env, got) -> switch (got.size()) {
            case 0 -> declares("d", new Choose(2));
            case 1 -> declares("d", new Send(1, msg(1)));
            default -> THROW;
        }, QUIET);
        // []: d, send 0; [S]: d, send 1. Table 2, 1 event. [S S]: ends; with [S] in table 1 under (d, sent), 2 events.
        add("table/row8", 1, (env, got) -> got.size() < 2 ? declares("d", new Send(1, msg(got.size()))) : new End(),
                QUIET);
        // []: d, choose 2; [0]: failed; [1]: d, send. Table 2, 1 event, in the second iteration.
        add("table/row9", 1, (env, got) -> got.isEmpty() ? declares("d", new Choose(2)) : got.size() > 1 ? new End()
                : (Integer) got.get(0) == 0 ? THROW : declares("d", new Send(1, msg(1))), QUIET);
        add("table/row10", NEVER, (env, got) -> got.isEmpty() ? new Choose(2)
                : (Integer) got.get(0) == 0 ? THROW : new End());
        // Not a program of the theory: (S) does not hold.
        ALL.put("table/row11", new Prog("table/row11", null, m -> () -> MpProcess.spawn("r0", () -> {
            Nondet.chooseIndex(2);
            while (true) {
                Thread.onSpinWait();
            }
        }), NEVER, NEVER, "TIME", 1, List.of("2 1"), -1));
        // 3 events in all. B = 1: one send and one receive, so the search ends. B = 2 needs 4 events.
        ALL.put("table/row12", new Prog("table/row12", ALL.get("table/fully-declared").oracle(),
                ALL.get("table/fully-declared").init(), NEVER, NEVER, "BUDGET", 2, List.of(), 3));
        add("table/row13", NEVER, (env, got) -> got.size() % 2 == 0 ? declares("d", new Send(1, msg(REQ))) : RECV,
                server(k -> "d", n -> ack(ACK)));
        // [i]: d, failed; the two classes are one end. Table 1 has (start, 0) and (start, 1).
        add("table/row14", NEVER, (env, got) -> got.isEmpty() ? new Choose(2)
                : declares("d", (Integer) got.get(0) == 0 ? THROW : new Fail(Kind.DECLARED)));
        ALL.put("table/row14-subclass", new Prog("table/row14-subclass", null, m -> () -> MpProcess.spawn("r0", () -> {
            int i = Nondet.chooseIndex(2);
            MpProcess.checkpoint(state("d"));
            throw i == 0 ? new AssertionError() : new Special();
        }), NEVER, NEVER, null, 0, null, -1));
        // The failure is in the initial segment, so p has no event.
        add("table/row15", NEVER, (env, got) -> declares("d", THROW), seq(choose(2)));
        // [0 j]: e, ended; [1 j]: f, ended; both under (d, j). 2 events. d always ends at the choice.
        add("table/row16", 2, (env, got) -> got.isEmpty() ? new Choose(2) : got.size() == 1
                ? declares("d", new Choose(2)) : declares((Integer) got.get(0) == 0 ? "e" : "f", new End()));
        // [0] and [1] both declare d and wait for ever.
        add("table/row17", NEVER, (env, got) -> got.isEmpty() ? new Choose(2) : got.size() == 1
                ? declares("d", RECV) : got.size() == 2 ? new Send(1, msg((Integer) got.get(0))) : new End(), QUIET);
    }

    /** A second class of failure that is declared by default. */
    static final class Special extends AssertionError {
        private static final long serialVersionUID = 1L;
    }

    /** The failures of a program without an oracle, {@code process class events}. */
    static final Map<String, List<String>> FAILURES = Map.of("table/row14-subclass",
            List.of("2 " + AssertionError.class.getName() + " 1", "2 " + Special.class.getName() + " 1"));

    // ---------------------------------------------------------------- one segment, two ways to go on

    /**
     * P: {@code b = choose(2); cp(d); send 1 to Q; [segment b]}. The traces {@code [N2=0 S]} and {@code [N2=1 S]} have
     * the key (d, sent), and no other trace has it. With 1 event the keys are (start, 0) and (start, 1). So the
     * threshold is 2. The choice 0 is explored first.
     */
    private static Behaviour two(Act zero, Act one) {
        return (env, got) -> switch (got.size()) {
            case 0 -> new Choose(2);
            case 1 -> new Declare(state("d"), new Send(1, msg(1)));
            case 2 -> (Integer) got.get(0) == 0 ? zero : one;
            default -> new End();
        };
    }

    static {
        Map<String, Act> ends = new LinkedHashMap<>();
        ends.put("send", new Send(1, msg(2)));
        ends.put("receive", RECV);
        ends.put("try", new Recv(false, m -> true));
        ends.put("choice", new Choose(2));
        ends.put("assume", new Assume());
        ends.put("finished", new End());
        // Always the choice 1: found after the other segment.
        ends.put("failed", new Fail(Kind.ASSERT));
        List<String> kinds = new ArrayList<>(ends.keySet());
        for (int i = 0; i < kinds.size(); i++) {
            Act a = ends.get(kinds.get(i));
            for (int j = i + 1; j < kinds.size(); j++) {
                Act b = ends.get(kinds.get(j));
                String name = kinds.get(i) + "-" + kinds.get(j);
                add("ends/" + name, 2, two(declares("e", a), declares("e", b)), QUIET);
                add("both/" + name, 2, two(declares("e", a), declares("f", b)), QUIET);
            }
            if (!kinds.get(i).equals("failed")) {
                add("declaration/" + kinds.get(i), 2, two(declares("e", a), declares("f", a)), QUIET);
                add("undeclared/" + kinds.get(i), 2, two(declares("e", a), a), QUIET);
                add("same/" + kinds.get(i), NEVER, two(declares("e", a), declares("e", a)), QUIET);
            }
        }
        add("parts/value", 2, two(new Send(1, msg(2)), new Send(1, msg(3))), QUIET);
        add("parts/destination", 2, two(new Send(1, msg(2)), new Send(2, msg(2))), QUIET, QUIET);
        add("parts/bound-of-choice", 2, two(new Choose(2), new Choose(3)), QUIET);
        // null is a state; no declaration is not the state null.
        add("parts/null-or-undeclared", 2, two(new Declare(null, new End()), new End()), QUIET);
        // Only the last declaration of a segment is compared (D5).
        add("same/earlier-declaration", NEVER, two(declares("e", declares("g", new End())),
                declares("f", declares("g", new End()))), QUIET);
    }

    // ---------------------------------------------------------------- the limit B

    static {
        // P sends k messages, declares d before each and before its end. S^i with i < k goes on with send, S^k ends:
        // table 2 under d, and for k >= 2 also table 1 under (d, sent). The threshold is k.
        for (int k = 1; k <= 5; k++) {
            int last = k;
            add("limit/" + k, k, (env, got) -> declares("d", got.size() < last ? new Send(1, msg(1)) : new End()),
                    QUIET);
        }
        // The same with receives that read nothing; the message gives another key.
        add("limit/bottoms", 3, (env, got) -> declares("d", got.size() < 3 ? new Recv(false, m -> true) : new End()),
                seq(s(0, 1)));
        // Under asyn [2 3] and [1 3] have the key (d, 3) and go on with send and end. A must send all three, which is 3
        // events, though the traces have 2. Under p2p the order is 1, 2, 3.
        add("limit/other-process-needs-more", 3, NEVER, (env, got) -> got.size() < 2
                ? declares(got.isEmpty() ? "a" : "d", RECV)
                : got.size() == 2 && n(got.get(0)) == 2 ? new Send(1, msg(5)) : new End(),
                seq(s(0, 1), s(0, 2), s(0, 3)));
        // As counter-assert; the server gets its messages from two clients, and ends at the third.
        Behaviour sender = seq(s(2, REQ), s(2, REQ));
        add("limit/two-clients", 5, sender, sender, server(k -> "idle", n -> n < 3 ? ack(ACK) : new End()));
    }

    // ---------------------------------------------------------------- processes

    static {
        // The process created last. The first one has the key (d, sent), too, and is consistent.
        add("process/last", 2, seq(in("d", s(1, 1))), QUIET, two(declares("e", new Send(1, msg(2))),
                declares("e", new End())));
        // Two processes with one key and different next actions: the identity is in the table key.
        add("process/identity", NEVER, seq(in("d", s(2, 1))), seq(in("d", s(2, 1)), in("e", r())), QUIET);
    }

    // ---------------------------------------------------------------- consistent programs

    static {
        // The body has a counter and a list of all messages, which decide nothing.
        ALL.put("consistent/hidden-counter", new Prog("consistent/hidden-counter",
                ALL.get("table/fully-declared").oracle(), m -> () -> {
            MpProcess.Pending c = MpProcess.create("r0");
            MpProcess.Pending s = MpProcess.create("r1");
            Tid client = c.tid();
            Tid server = s.tid();
            c.start(() -> {
                while (true) {
                    MpProcess.checkpoint(state("c"));
                    Channel.send(m, server, msg(REQ));
                    Channel.recv(m, x -> true);
                }
            });
            s.start(() -> {
                int n = 0;
                List<MpMessage> all = new ArrayList<>();
                while (true) {
                    MpProcess.checkpoint(state("idle"));
                    all.add(Channel.recv(m, x -> true));
                    n += all.size();
                    Channel.send(m, client, msg(n < 0 ? 0 : ACK));
                }
            });
        }, NEVER, NEVER, null, 0, null, -1));
        // Without a checkpoint the key has all answers, so a counter is a function of it.
        add("consistent/no-checkpoint", NEVER, (env, got) -> got.size() < 4 ? new Send(1, msg(got.size() % 3))
                : new End(), seq(r(), t(), choose(2)));
        add("consistent/no-event", NEVER, QUIET, seq(in("d", r())));
    }

    // ---------------------------------------------------------------- the first action after a declaration

    /** P: {@code b = choose(2); cp(d); [zero or one]; end}. C is d for [N2=0] and [N2=1], whose raw keys differ. */
    private static Behaviour first(Act zero, Act one) {
        return (env, got) -> got.isEmpty() ? new Choose(2) : got.size() == 1
                ? declares("d", (Integer) got.get(0) == 0 ? zero : one) : new End();
    }

    static {
        // Table 2 under d, 1 event. Table 1 never: for equal answers the entries after them are equal, too.
        add("first/value", 1, first(new Send(1, msg(1)), new Send(1, msg(2))), QUIET);
        add("first/destination", 1, first(new Send(1, msg(1)), new Send(2, msg(1))), QUIET, QUIET);
        add("first/bound-of-choice", 1, first(new Choose(2), new Choose(3)), QUIET);
        // For other answers no key of table 1 comes twice.
        add("first/send-or-end", 1, first(new Send(1, msg(1)), new End()), QUIET);
        add("first/send-or-failure", 1, first(new Send(1, msg(1)), THROW), QUIET);
        add("first/failure-or-send", 1, first(THROW, new Send(1, msg(1))), QUIET);
        add("first/send-or-receive", 1, first(new Send(1, msg(1)), RECV), QUIET);
        add("first/receive-or-try", 1, first(RECV, new Recv(false, m -> true)), QUIET);
        add("first/assume-or-end", 1, first(new Assume(), new End()), QUIET);
    }

    // ---------------------------------------------------------------- O-D is violated, and 4.6 reports nothing

    static {
        // Guards are not compared, by the text of 4.6.
        add("unreported/guard", NEVER, first(RECV, new Recv(true, m -> n(m) == 7)), QUIET);
        // X2, where the server accepts Req in the rounds 1 and 2, and only the message 2 of a third process in round 3;
        // then it fails. (idle, Req) goes on with send; (idle, 2) fails and has one trace; idle ends at a receive. The
        // verdict run cuts the client after round 1, so the server never gets to round 3: SAFE, the error is missed.
        add("unreported/guard-hides-an-error", NEVER, client(1), (env, got) -> {
            if (got.size() % 2 == 0) {
                int accepted = got.size() < 4 ? REQ : 2;
                return declares("idle", new Recv(true, m -> n(m) == accepted));
            }
            return n(got.get(got.size() - 1)) == 2 ? THROW : ack(ACK);
        }, seq(s(1, 2)));
        // P sends b and then declares d; Q answers 7 to b = 0 and 8 to b = 1. P would fail after b = 1 and 7: its
        // guard accepts 7, so O-D is violated by the definition, but no execution has the trace.
        add("unreported/trace-of-no-execution", NEVER, (env, got) -> switch (got.size()) {
            case 0 -> new Choose(2);
            case 1 -> new Send(1, msg((Integer) got.get(0)));
            case 2 -> declares("d", RECV);
            default -> (Integer) got.get(0) == 1 && n(got.get(2)) == 7 ? THROW : new End();
        }, (env, got) -> got.isEmpty() ? RECV : got.size() == 1 ? new Send(0, msg(7 + n(got.get(0)))) : new End());
    }

    // ---------------------------------------------------------------- a failure that is found first

    static {
        add("failure/then-end", 2, two(THROW, new End()), QUIET);
        // The class of the throwable is not compared.
        add("failure/two-classes", NEVER, two(THROW, new Fail(Kind.DECLARED)), QUIET);
        // The declaration of the failed segment is in its entry.
        add("failure/declared-before-it", 2, two(declares("e", THROW), declares("f", THROW)), QUIET);
        // The others go on after the failure of the first process: Q is limit/2.
        add("failure/others-go-on", 2, (env, got) -> THROW, (env, got) -> declares("d", got.size() < 2
                ? new Send(0, msg(1)) : new End()));
    }

    private static final String ASSERTION = " " + AssertionError.class.getName() + " ";

    /**
     * The failures that must be listed with a report, by hand: {@code process class events x<executions>}. A failure
     * goes to the list before its entry goes to the tables (4.6, step 3), so also the failure that is an entry of the
     * report is there; and the check ends at the report, so later ones are not. The choice 0 is explored first. By 4.6
     * a report needs no failure: for the rows 1 and 9 it is the program that fails before, or in, the second entry.
     */
    static List<String> reported(String name) {
        return switch (name) {
            // Row 1: the failed segment is the second entry.
            case "table/counter-assert" -> List.of("3" + ASSERTION + "5 x1");
            // Row 7: the ends choice and send differ before p fails.
            case "table/row7" -> List.of();
            // Row 9: index 0 fails in the first execution, the report comes in the second.
            case "table/row9", "first/send-or-failure", "first/failure-or-send", "review/checkpoint-in-finally" ->
                    List.of("2" + ASSERTION + "1 x1");
            case "failure/then-end" -> List.of("2" + ASSERTION + "2 x1");
            // Both entries failed.
            case "failure/declared-before-it" -> List.of("2" + ASSERTION + "2 x2");
            case "failure/others-go-on" -> List.of("2" + ASSERTION + "0 x1");
            default -> name.matches("(ends|both)/[a-z]+-failed") ? List.of("2" + ASSERTION + "2 x1") : null;
        };
    }

    /**
     * The numbers of the two executions of a report, by hand; {@code null}: not derived. The executions are numbered
     * from 1. The choice 0 is explored first and the search is depth-first, so the last choice changes first. The first
     * entry is the one that was met first, the second one the first that differs from it.
     */
    static String executions(String name, int bound) {
        return switch (name) {
            // Client and server alone: one message is pending at each receive, so there is one execution.
            case "table/counter-assert", "table/ack-mod-2", "table/declares-idle-idle-x",
                    "review/message-without-equals-in-a-loop" -> "1 1";
            // The two segments are of one trace, before and after an event.
            case "table/row7", "table/row8", "failure/others-go-on", "limit/1", "limit/2", "limit/3", "limit/4",
                    "limit/5" -> "1 1";
            // One choice, by p or by q, and nothing else to explore: 0, then 1.
            case "table/row9", "process/last", "review/checkpoint-in-finally", "review/message-without-equals",
                    "review/message-without-equals-after-a-state" -> "1 2";
            // 00, 01, 10, 11: the entry (d, 0) of 00 differs from that of 10.
            case "table/row16" -> "1 3";
            // After 0 there is a second choice, if the bound permits it: 00, 01, 1.
            case "first/bound-of-choice" -> bound >= 2 ? "1 3" : "1 2";
            case "parts/bound-of-choice", "declaration/choice", "undeclared/choice" -> bound >= 3 ? "1 3" : "1 2";
            default -> name.matches("(ends|both)/choice-.*") ? bound >= 3 ? "1 3" : "1 2"
                    : name.matches("(ends|both|declaration|undeclared|first|parts|failure)/.*|collision/(messages-sent"
                            + "|declarations)") ? "1 2" : null;
        };
    }

    // ---------------------------------------------------------------- different values with one hash code

    /** A message without a process in it; {@code Aa} and {@code BB} have one hash code. */
    record Word(String word) implements C5Program.Shown {
        @Override
        public String text() {
            return "word/" + word;
        }
    }

    static final Word AA = new Word("Aa");
    static final Word BB = new Word("BB");
    static final List<Word> WORDS = List.of(AA, BB);

    static {
        // Two states with one hash code: other states, other actions, now and after the send. Consistent.
        add("collision/states", NEVER, (env, got) -> switch (got.size()) {
            case 0 -> new Choose(2);
            case 1 -> declares((Integer) got.get(0) == 0 ? "Aa" : "BB", new Send(1, msg((Integer) got.get(0))));
            case 2 -> (Integer) got.get(0) == 0 ? new End() : new Send(1, msg(5));
            default -> new End();
        }, QUIET);
        // Two answers with one hash code after one declaration. Consistent.
        add("collision/answers", NEVER, (env, got) -> got.isEmpty() ? declares("d", RECV)
                : got.size() == 1 && got.get(0).equals(AA) ? new Send(1, msg(5)) : new End(),
                (env, got) -> got.isEmpty() ? new Send(0, AA) : new End(),
                (env, got) -> got.isEmpty() ? new Send(0, BB) : new End());
        // The answers 0, 31 and 1, 0 have one hash code as lists. Consistent.
        add("collision/two-indices", NEVER, (env, got) -> got.isEmpty() ? new Choose(2) : got.size() == 1
                ? new Choose(32) : got.size() == 2 && got.equals(List.of(0, 31)) ? new Send(1, msg(5)) : new End(),
                QUIET);
        // One key, and entries that differ only in a value with the same hash code. Table 2 and table 1.
        add("collision/messages-sent", 1, first(new Send(1, AA), new Send(1, BB)), QUIET);
        add("collision/declarations", 2, two(declares("Aa", new End()), declares("BB", new End())), QUIET);
    }

    // ---------------------------------------------------------------- the programs of the code review

    /** Two of these are never equal. */
    static final class Msg implements MpMessage {}

    /**
     * The last sentence of a report, by the rule of O-D (T0.md 1.3): it relates two traces with equal declarations. If
     * both traces have the same answers from the start, the program itself is no function of them. A key without a
     * declared state has all answers, so its two traces are always the same.
     */
    enum Ending {
        SAME_WITHOUT_STATE, SAME, OTHER_TRACE
    }

    /**
     * The endings of the programs without an oracle. All programs with one are functions of the answers, so two entries
     * that differ come from different traces: {@link Ending#OTHER_TRACE} for all rows and for the {@code finally}.
     */
    static final Map<String, Ending> ENDINGS = Map.of(
            "review/message-without-equals", Ending.SAME_WITHOUT_STATE,
            // The empty trace and [sent, Ack]: the client declares c, but is no function of c up to the equality of
            // JMC.
            "review/message-without-equals-in-a-loop", Ending.OTHER_TRACE,
            "review/message-without-equals-after-a-state", Ending.SAME);

    /** The reports of the programs without an oracle, by hand. */
    static final Map<String, String> REPORTS = Map.of(
            // The empty trace of p in two executions, with two objects.
            "review/message-without-equals", "table 1, process 3 r1, key start 0 [], differs in [END]: [] none, S0:"
                    + C8Adapter.NO_MESSAGE + " / [] none, S0:" + C8Adapter.NO_MESSAGE,
            // The client declares c at the start and after one round, and then sends another object.
            "review/message-without-equals-in-a-loop", "table 2, process 2 r0, key <c> 0 [], differs in [END]: [] <c>, "
                    + "S1:" + C8Adapter.NO_MESSAGE + " / [S1:Msg R3@1] <c>, S1:" + C8Adapter.NO_MESSAGE,
            // [S] in two executions; before it p declares d.
            "review/message-without-equals-after-a-state", "table 1, process 3 r1, key <d> 1 [-], differs in [END]: "
                    + "[S0:1/2] none, S0:" + C8Adapter.NO_MESSAGE + " / [S0:1/2] none, S0:" + C8Adapter.NO_MESSAGE);

    static {
        // (a) q: choose(2); p: send(q, new Msg()). The first execution has p's entry (start, no answer): send of one
        // object, the second one the send of another. The text of 4.6 makes this INCONSISTENT for every B: the two
        // entries under one key differ. O-D is not violated: there is no declaration. T0's P_p(empty) is one action, so
        // up to ValueKey p is no function of its answers (A-det).
        ALL.put("review/message-without-equals", new Prog("review/message-without-equals", null, m -> () -> {
            Tid q = MpProcess.spawn("r0", () -> Nondet.chooseIndex(2)).tid();
            MpProcess.spawn("r1", () -> Channel.send(m, q, new Msg()));
        }, 1, 1, null, 0, null, -1));
        // The same after a declaration and a send that is equal in both executions; the second segment differs. 1
        // event.
        ALL.put("review/message-without-equals-after-a-state", new Prog("review/message-without-equals-after-a-state",
                null, m -> () -> {
            Tid q = MpProcess.spawn("r0", () -> Nondet.chooseIndex(2)).tid();
            MpProcess.spawn("r1", () -> {
                MpProcess.checkpoint(state("d"));
                Channel.send(m, q, msg(1));
                Channel.send(m, q, new Msg());
            });
        }, 1, 1, null, 0, null, -1));
        ALL.put("review/message-without-equals-in-a-loop", new Prog("review/message-without-equals-in-a-loop",
                null, m -> () -> {
            MpProcess.Pending c = MpProcess.create("r0");
            MpProcess.Pending s = MpProcess.create("r1");
            Tid client = c.tid();
            Tid server = s.tid();
            c.start(() -> {
                while (true) {
                    MpProcess.checkpoint(state("c"));
                    Channel.send(m, server, new Msg());
                    Channel.recv(m, x -> true);
                }
            });
            s.start(() -> {
                while (true) {
                    MpProcess.checkpoint(state("idle"));
                    Channel.recv(m, x -> true);
                    Channel.send(m, client, msg(ACK));
                }
            });
        }, 2, 2, null, 0, null, -1));
        // (b) The last declaration that the failed segment really made is e (4.6), so e: failed and e: send. 1 event.
        // In the theory the action err comes when the throwable leaves the body (DESIGN-A.md 7), so the code of the
        // finally block is in the segment before it: C_p(0) = C_p(1) = e, and O-D is violated, as for
        // checkpoint(e); throw.
        ALL.put("review/checkpoint-in-finally", new Prog("review/checkpoint-in-finally",
                m -> new C5Program("f", m, List.of((env, got) -> got.isEmpty() ? new Choose(2) : got.size() > 1
                        ? new End() : (Integer) got.get(0) == 0
                        ? declares("d", declares("e", THROW)) : declares("e", new Send(1, msg(1))),
                        QUIET)), m -> () -> {
                    MpProcess.Pending p = MpProcess.create("r0");
                    Tid q = MpProcess.create("r1").start(() -> { }).tid();
                    p.start(() -> {
                        if (Nondet.chooseIndex(2) == 0) {
                            MpProcess.checkpoint(state("d"));
                            try {
                                throw new AssertionError("the program's own");
                            } finally {
                                MpProcess.checkpoint(state("e"));
                            }
                        }
                        MpProcess.checkpoint(state("e"));
                        Channel.send(m, q, msg(1));
                    });
                }, 1, 1, null, 0, null, -1));
    }

    // ---------------------------------------------------------------- segments that make no entry

    /** What P does in its last segment before its next request. */
    private interface Odd {
        void run(CommunicationModel m, Tid q);
    }

    /**
     * P declares d and sends, twice; then it does something odd, and asks for a receive. {@code [S]} has the entry (d,
     * send) under (d, sent), and that is also the key of {@code [S S]}. An entry for the odd segment, with <em>none
     * </em> or with what comes later, differs from it, so it would give a false report. With B = 1 P is held before it.
     */
    private static void truncated(String name, String reason, Odd odd) {
        truncated(name, reason, 2, List.of("3 2"), m -> () -> {
            Tid q = MpProcess.spawn("r0", () -> { }).tid();
            MpProcess.spawn("r1", () -> {
                for (int i = 0; i < 2; i++) {
                    MpProcess.checkpoint(state("d"));
                    Channel.send(m, q, msg(1));
                }
                odd.run(m, q);
                Channel.recv(m, x -> true);
            });
        });
    }

    private static void truncated(String name, String reason, int from, List<String> cut,
                                  Function<CommunicationModel, Runnable> init) {
        ALL.put("truncated/" + name, new Prog("truncated/" + name, null, init, NEVER, NEVER, reason, from, cut, -1));
    }

    static {
        truncated("refused", "REFUSED", (m, q) -> MpProcess.spawn("late", () -> { }));
        // The model of a send cannot differ between two entries of a run: the second model is refused.
        truncated("second-model", "REFUSED", (m, q) -> Channel.send(m == CommunicationModel.P2P
                ? CommunicationModel.ASYN : CommunicationModel.P2P, q, msg(1)));
        truncated("time", "TIME", (m, q) -> {
            MpProcess.checkpoint(state("d"));
            while (true) {
                Thread.onSpinWait();
            }
        });
        // The first segment of P is still running when Q ends the run. Whether it is truncated is a matter of time.
        truncated("reset", "UNDECLARED_FAILURE", 1, null, m -> () -> {
            MpProcess.spawn("r0", () -> {
                long end = System.nanoTime() + 1_500_000_000L;
                while (System.nanoTime() < end) {
                    Thread.onSpinWait();
                }
                MpProcess.checkpoint(state("d"));
                Channel.recv(m, x -> true);
            });
            MpProcess.spawn("r1", () -> {
                throw new IllegalStateException("not declared");
            });
        });
    }

    // ---------------------------------------------------------------- the column "normal mode"

    /** The verdicts of a cutoff run with the key modes DECLARED and RAW, by hand. */
    static final Map<String, List<String>> NORMAL = new LinkedHashMap<>();

    static {
        // Rows 1 to 3, 6, 13 and the guard: the client is cut at its first Ack (4 events), and the server at its second
        // Req in the raw mode (6 events). Row 7: both choices are cut under DECLARED, and none under RAW. Row 8: a
        // message is pending after each event. Rows 16 and 17 are finite and nothing repeats.
        for (String safe : List.of("table/counter-assert", "table/ack-mod-2", "table/declares-idle-idle-x",
                "table/fully-declared", "table/row8", "table/row13", "table/row16", "table/row17",
                "unreported/guard-hides-an-error")) {
            NORMAL.put(safe, List.of("SAFE", "SAFE"));
        }
        NORMAL.put("table/row7", List.of("SAFE", "UNSAFE"));
        for (String unsafe : List.of("table/row9", "table/row10", "table/row14", "table/row15")) {
            NORMAL.put(unsafe, List.of("UNSAFE", "UNSAFE"));
        }
    }

    /** {@code c8/<group>/<program>/<model>/<mode>} for {@link C6Cases}. */
    static C6Case normal(String name) {
        String[] f = name.split("/");
        String program = f[1] + "/" + f[2];
        C6Oracle.Mode mode = C6Oracle.Mode.valueOf(f[4]);
        CommunicationModel m = CommunicationModel.valueOf(f[3].toUpperCase(Locale.ROOT));
        Normal n = NORMAL_MORE.get(program);
        if (n != null) {
            C6Case c = new C6Case(name, n.oracle().apply(m), n.init().apply(m)).mode(mode)
                    .verdict(n.verdicts().get(mode == C6Oracle.Mode.DECLARED ? 0 : 1));
            n.more().accept(c);
            return c;
        }
        return new C6Case(name, ALL.get(program).oracle().apply(m)).mode(mode)
                .verdict(NORMAL.get(program).get(mode == C6Oracle.Mode.DECLARED ? 0 : 1));
    }

    /** A program that is written with the API, or that has limits of its own, in a cutoff run. */
    private record Normal(Function<CommunicationModel, C5Program> oracle, Function<CommunicationModel, Runnable> init,
                          List<String> verdicts, Consumer<C6Case> more) {}

    private static final Map<String, Normal> NORMAL_MORE = new LinkedHashMap<>();

    /** As the row, without the checkpoint of main. */
    private static final String NO_CHECKPOINT = "table/main-declares-nothing";

    /** If the program has no oracle, that of another program is used; then no execution completes. */
    private static void normal(String name, String declared, String raw, Consumer<C6Case> more) {
        Prog p = ALL.get(name);
        NORMAL_MORE.put(name, new Normal(p.oracle() != null ? p.oracle()
                : m -> new C5Program(name, m, List.of(seq(choose(2)))), p.init(), List.of(declared, raw), more));
    }

    static List<String> normalNames() {
        List<String> all = new ArrayList<>(NORMAL.keySet());
        all.addAll(NORMAL_MORE.keySet());
        return all;
    }

    private static C6Programs.Hand hand(String asyn, String p2p) {
        return new C6Programs.Hand(asyn, p2p, null, Map.of());
    }

    static {
        // Row 4: main chooses. Rows 11 and 12: the limits of a cutoff run; client and server have 2 events each.
        normal("table/main-chooses", "REFUSED", "REFUSED", c -> { });
        normal("table/row11", "TIME", "TIME", c -> c.limits(C8Child.ITERATION, C8Child.DRAIN));
        normal("table/row12", "BUDGET", "BUDGET", c -> c.budget(3));
        // Row 5: r0 reads the first or, only under asyn, the second message of r1, and both end. Nothing repeats. The
        // same numbers and executions are required without the checkpoint of main.
        normal("table/main-declares-after-spawn", "SAFE", "SAFE", c -> c.hand(hand("0/2/0", "0/1/0")));
        Normal row5 = NORMAL_MORE.get("table/main-declares-after-spawn");
        NORMAL_MORE.put(NO_CHECKPOINT, new Normal(row5.oracle(), m -> () -> usesB(m, 1), row5.verdicts(), row5.more()));
        // The choice 0 is explored first; the class of the first failure is that of row 14.
        NORMAL_MORE.put("table/row14-subclass", new Normal(ALL.get("table/row14").oracle(),
                ALL.get("table/row14-subclass").init(), List.of("UNSAFE", "UNSAFE"), c -> { }));

        // One send of p, never replayed, so the new object is not seen. Both choices of q are complete executions.
        Msg one = new Msg();
        NORMAL_MORE.put("review/message-without-equals", new Normal(m -> new C5Program("a", m,
                List.of(seq(choose(2)), (env, got) -> got.isEmpty() ? new Send(0, one) : new End())),
                ALL.get("review/message-without-equals").init(), List.of("SAFE", "SAFE"),
                c -> c.hand(hand("0/2/0", "0/2/0"))));
        // DECLARED: after the first round all is as at the start, and nothing is pending: cut. RAW: the last answer of
        // the server is another object in each round, so no key comes twice.
        List<Msg> each = Stream.generate(Msg::new).limit(60).toList();
        NORMAL_MORE.put("review/message-without-equals-in-a-loop", new Normal(m -> new C5Program("l", m, List.of(
                (env, got) -> got.size() % 2 == 0 ? new Declare(state("c"), new Send(1,
                        each.get(got.size() / 2))) : RECV,
                server(k -> "idle", n -> ack(ACK)))), ALL.get("review/message-without-equals-in-a-loop").init(),
                List.of("SAFE", "BUDGET"), c -> c.hand(hand("1/0/0", "1/0/0")).budget(50)));
        normal("review/checkpoint-in-finally", "UNSAFE", "UNSAFE", c -> { });
    }

    // ---------------------------------------------------------------- impure code

    /** The number of the iteration, counted by the program: this breaks A-det. */
    private static int iteration;

    /** A state whose hash code tells the program that it was called: this breaks (P). */
    private record Watched(boolean[] called) {
        @Override
        public boolean equals(Object o) {
            return o instanceof Watched;
        }

        @Override
        public int hashCode() {
            called[0] = true;
            return 1;
        }
    }

    /** A state that cannot be compared from the second iteration on: this breaks (P). */
    private static final class Incomparable {
        @Override
        public boolean equals(Object o) {
            if (iteration > 1) {
                throw new IllegalStateException("equals of a state");
            }
            return o instanceof Incomparable;
        }

        @Override
        public int hashCode() {
            return 1;
        }
    }

    private static void impure(String name, String instead, Function<CommunicationModel, Runnable> init) {
        ALL.put("impure/" + name, new Prog("impure/" + name, null, init, NEVER, NEVER, instead, 2, null, -1));
    }

    /** With 1 event there is one iteration; the choice, the second event, gives another, which replays the send. */
    private static Runnable changes(CommunicationModel m, boolean declaration) {
        return () -> {
            int now = ++iteration;
            Tid q = MpProcess.spawn("r0", () -> { }).tid();
            MpProcess.spawn("r1", () -> {
                MpProcess.checkpoint(state(declaration ? "d" + now : "d"));
                Channel.send(m, q, msg(declaration ? 1 : now));
                Nondet.chooseIndex(2);
            });
        };
    }

    private static void inGuide(String name, String instead, Function<CommunicationModel, Runnable> init) {
        ALL.put("impure/" + name, new Prog("impure/" + name, null, init, NEVER, NEVER, instead, 2, List.of("3 0"), -1));
    }

    /** The same, with something done before the send that the second iteration replays. */
    private static Runnable inGuide(CommunicationModel m, Runnable odd) {
        return () -> {
            int now = ++iteration;
            Tid q = MpProcess.spawn("r0", () -> { }).tid();
            MpProcess.spawn("r1", () -> {
                if (now > 1) {
                    odd.run();
                }
                Channel.send(m, q, msg(1));
                Nondet.chooseIndex(2);
            });
        };
    }

    /** What was compared before a DRIFT, {@code complete/blocked/held t1/t2}, and the failures. */
    static final Map<String, String> BEFORE_DRIFT = new LinkedHashMap<>();

    private static void drift(String name, String before, List<String> cut, boolean declares, Odd odd) {
        String full = "drift/" + name;
        ALL.put(full, new Prog(full, null, m -> () -> {
            int now = ++iteration;
            Tid q = MpProcess.spawn("r0", () -> { }).tid();
            MpProcess.spawn("r1", () -> {
                if (declares) {
                    MpProcess.checkpoint(state(now > 1 && odd == null ? "e" : "d"));
                }
                if (now > 1 && odd != null) {
                    odd.run(m, q);
                    return;
                }
                Channel.send(m, q, msg(1));
                Nondet.chooseIndex(2);
            });
        }, NEVER, NEVER, "DRIFT", 2, cut, -1));
        BEFORE_DRIFT.put(full, before);
    }

    static {
        // With 2 events the choice gives a second iteration, whose guide has the send and the choice. The first segment
        // of r1 ends in it in another way than before. A difference from the guide is DRIFT (4.8 (2), (9) and the
        // table of section 6), so the segment is not compared: if it were, the report would be INCONSISTENT for the
        // first two. But its end was reached, so it is not truncated.
        // Entries of iteration 1. Table 1: r0 (start, []), r1 (start, []), and after S and after S 0 one each: 4.
        // Table 2: r1 with d, if it is declared. One execution completed; the second one does not count.
        drift("other-declaration", "1/0/0 4/1", List.of(), true, null);
        drift("other-send", "1/0/0 4/1", List.of(), true, (m, q) -> Channel.send(m, q, msg(2)));
        drift("ends-too-early", "1/0/0 4/0", List.of(), false, (m, q) -> { });
        drift("declares-and-ends-too-early", "1/0/0 4/1", List.of(), true, (m, q) -> { });
        // The segment ends with the same send, and then its declaration cannot be compared with the one before.
        ALL.put("drift/state-without-comparison", new Prog("drift/state-without-comparison", null, m -> () -> {
            ++iteration;
            Tid q = MpProcess.spawn("r0", () -> { }).tid();
            MpProcess.spawn("r1", () -> {
                MpProcess.checkpoint(new Incomparable());
                Channel.send(m, q, msg(1));
                Nondet.chooseIndex(2);
            });
        }, NEVER, NEVER, "EVALUATION", 2, List.of(), -1));
        BEFORE_DRIFT.put("drift/state-without-comparison", "1/0/0 4/1");
        // A failure inside the guide is not confirmed (4.8 (8)): no failure of the program is listed. 4.6 does not fix
        // whether its segment is truncated; it is by the Javadoc of DeclarationCheck.Truncated.
        drift("fails-too-early", "1/0/0 4/0", List.of("3 0"), false, (m, q) -> {
            throw new AssertionError();
        });
    }

    static {
        impure("other-send-in-iteration-2", REJECTED, m -> changes(m, false));
        impure("other-declaration-in-iteration-2", REJECTED, m -> changes(m, true));
        // Inside a guide: the first segment of the second iteration is refused, or does not end. 4.6 counts each
        // segment that a refusal or a limit ends as truncated, also if an earlier execution completed it.
        inGuide("refused-in-a-guide", "REFUSED", m -> inGuide(m, () -> MpProcess.spawn("late", () -> { })));
        inGuide("endless-in-a-guide", "TIME", m -> inGuide(m, () -> {
            while (true) {
                Thread.onSpinWait();
            }
        }));
        // The design allows a rejection and does not demand it.
        impure("hash-code-that-is-seen", ANY, m -> () -> {
            Tid q = MpProcess.spawn("r0", () -> { }).tid();
            MpProcess.spawn("r1", () -> {
                boolean[] called = {false};
                for (int i = 0; i < 4; i++) {
                    MpProcess.checkpoint(new Watched(called));
                    Channel.send(m, q, msg(called[0] ? 2 : 1));
                }
            });
        });
    }
}
