package org.mpi_sws.jmc.strategies.must;

import static org.mpi_sws.jmc.strategies.must.C5Program.msg;
import static org.mpi_sws.jmc.strategies.must.C5Program.n;
import static org.mpi_sws.jmc.strategies.must.C5Program.state;
import static org.mpi_sws.jmc.strategies.must.C5Programs.act;
import static org.mpi_sws.jmc.strategies.must.C5Programs.choose;
import static org.mpi_sws.jmc.strategies.must.C5Programs.in;
import static org.mpi_sws.jmc.strategies.must.C5Programs.r;
import static org.mpi_sws.jmc.strategies.must.C5Programs.s;
import static org.mpi_sws.jmc.strategies.must.C5Programs.seq;
import static org.mpi_sws.jmc.strategies.must.C6Machine.heads;
import static org.mpi_sws.jmc.strategies.must.C6Machine.proc;
import static org.mpi_sws.jmc.strategies.must.C6Machine.then;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.strategies.must.C5Program.Act;
import org.mpi_sws.jmc.strategies.must.C5Program.Assume;
import org.mpi_sws.jmc.strategies.must.C5Program.Behaviour;
import org.mpi_sws.jmc.strategies.must.C5Program.Choose;
import org.mpi_sws.jmc.strategies.must.C5Program.Declare;
import org.mpi_sws.jmc.strategies.must.C5Program.End;
import org.mpi_sws.jmc.strategies.must.C5Program.Env;
import org.mpi_sws.jmc.strategies.must.C5Program.Fail;
import org.mpi_sws.jmc.strategies.must.C5Program.Kind;
import org.mpi_sws.jmc.strategies.must.C5Program.M;
import org.mpi_sws.jmc.strategies.must.C5Program.Recv;
import org.mpi_sws.jmc.strategies.must.C5Program.Send;
import org.mpi_sws.jmc.strategies.must.C6Machine.Proc;
import org.mpi_sws.jmc.strategies.must.C6Machine.Step;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/**
 * The programs of the commit-6 tests. {@link #MACHINES} respect O-D by construction; {@link #HIDDEN} do not, or need the
 * number of events, and test what the definition of the cut says for them. {@link #HAND} has the numbers {@code
 * cut/complete/blocked} and of events per terminal execution that were derived by hand before the oracle was run.
 */
final class C6Programs {

    private C6Programs() {}

    /**
     * @param asyn the counts under asyn, or null
     * @param p2p the counts under p2p, or null
     * @param stuck the blocked ones as {@link C6Oracle#stuck}, for both models; or null
     * @param sizes how many terminal executions have so many events, for each model with counts; empty: not derived
     */
    record Hand(String asyn, String p2p, String stuck, Map<Integer, Integer> sizes) {
        String counts(CommunicationModel m) {
            return m == CommunicationModel.P2P ? p2p : asyn;
        }
    }

    static final Map<String, C6Machine> MACHINES = new LinkedHashMap<>();
    /** By name for the default key; {@code raw/<name>} for the raw one. */
    static final Map<String, Hand> HAND = new LinkedHashMap<>();
    static final Map<String, Function<CommunicationModel, C5Program>> HIDDEN = new LinkedHashMap<>();

    /** The machines about the kinds of ends of an execution (DESIGN-A.md 4.3). */
    static final List<String> ENDS = new ArrayList<>();

    /** The machines that need unboundedly many events in spite of the cut. */
    static final List<String> UNBOUNDED = List.of("backlog", "backlog-consumer-first", "no-checkpoint");

    /** The machines with a reachable failure. */
    static List<String> unsafe() {
        return MACHINES.keySet().stream().filter(x -> x.startsWith("bad-")).toList();
    }

    static List<String> safe() {
        return MACHINES.keySet().stream().filter(x -> !x.startsWith("bad-") && !UNBOUNDED.contains(x)).toList();
    }

    private static void machine(String name, Proc... processes) {
        MACHINES.put(name, new C6Machine(name, List.of(processes)));
    }

    private static void hand(String name, String asyn, String p2p, Map<Integer, Integer> sizes) {
        HAND.put(name, new Hand(asyn, p2p, null, sizes));
    }

    /** As the next one, with the kinds of the blocked ends, {@code receive/assume}. */
    private static void ends(String name, String both, String stuck, Map<Integer, Integer> sizes) {
        HAND.put(name, new Hand(both, both, stuck, sizes));
        ENDS.add(name);
    }

    private static void hand(String name, String both, Map<Integer, Integer> sizes) {
        hand(name, both, both, sizes);
    }

    // ---------------------------------------------------------------- actions

    private static final Act RECV = new Recv(true, m -> true);
    private static final Act TRY = new Recv(false, m -> true);
    private static final Act END = new End();
    private static final Act FAIL = new Fail(Kind.ASSERT);

    private static final Act ASSUME = new Assume();

    private static Act send(int dst, int value) {
        return new Send(dst, msg(value));
    }

    /** A message that names its sender. */
    private static Act send(Env env, int dst, int value, int self) {
        return new Send(dst, msg(value, env.tid(self), List.of()));
    }

    private static int who(Object message) {
        return (int) ((M) message).who().raw() - 2;
    }

    private static boolean is(Object message, int value) {
        return n(message) == value;
    }

    private static int last(String state) {
        return state.charAt(state.length() - 1) - '0';
    }

    // ---------------------------------------------------------------- processes

    /** {@code loop { cp(h); send Req; receive }}. */
    private static Proc client(int self, int server) {
        return heads("h", (env, s) -> s.equals("h") ? send(env, server, 1, self) : RECV,
                then(s -> s.equals("h") ? "w" : "h"), "h");
    }

    /** {@code loop { cp(s); receive; send Ack }}. */
    private static Proc server(boolean declares) {
        return new Proc("s", (env, s) -> s.equals("s") ? RECV : send(last(s), 5),
                (s, a) -> s.equals("s") ? "a" + who(a) : "s", s -> declares && s.equals("s"));
    }

    private static Proc[] requestReply(int clients) {
        List<Proc> all = new ArrayList<>();
        IntStream.range(0, clients).forEach(i -> all.add(client(i, clients)));
        all.add(server(true));
        return all.toArray(new Proc[0]);
    }

    /** Does the actions in order, each in a state of its own, and ends; the states are declared. */
    private static Proc line(Act... acts) {
        return proc("0", (env, s) -> Integer.parseInt(s) < acts.length ? acts[Integer.parseInt(s)] : END,
                then(s -> Integer.toString(Integer.parseInt(s) + 1)));
    }

    private static Proc station(int self, int processes) {
        return proc(self == 0 ? "t" : "w", (env, s) -> s.equals("t") ? send((self + 1) % processes, 1) : RECV,
                then(s -> s.equals("t") ? "w" : "t"));
    }

    private static final int REQ = 1;
    private static final int GRANT = 2;
    private static final int REL = 3;
    private static final int ENTER = 4;
    private static final int OK = 5;
    private static final int LEAVE = 6;

    /** The lock server; a {@code broken} one takes the next request without waiting for the release. */
    private static Proc lock(boolean broken) {
        return proc("free", (env, s) -> {
            if (s.equals("free")) {
                return new Recv(true, m -> broken || is(m, REQ));
            }
            return s.startsWith("grant") ? send(last(s), GRANT)
                    : new Recv(true, m -> is(m, REL) && who(m) == last(s));
        }, (s, a) -> {
            if (s.equals("free")) {
                return is(a, REQ) ? "grant" + who(a) : "free";
            }
            return s.startsWith("grant") && !broken ? "busy" + last(s) : "free";
        });
    }

    /**
     * Another broken lock server for the users 0 and 1: it grants the lock while the other one has it, but takes the
     * release of a user before its next request, so the pending messages are bounded. States: {@code h} and the
     * holders; {@code g}, the holders and the user to be answered.
     */
    private static Proc doubleLock() {
        return proc("h", (env, s) -> s.charAt(0) == 'g' ? send(last(s), GRANT)
                : new Recv(true, m -> is(m, s.contains(Integer.toString(who(m))) ? REL : REQ)), (s, a) -> {
                    if (s.charAt(0) == 'g') {
                        return "h" + s.substring(1, s.length() - 1);
                    }
                    String user = Integer.toString(who(a));
                    if (is(a, REL)) {
                        return s.replace(user, "");
                    }
                    String others = s.substring(1);
                    return "g" + (user.equals("0") ? user + others : others + user) + user;
                });
    }

    private static Proc user(int self, int server) {
        return proc("i", (env, s) -> s.equals("i") ? send(env, server, REQ, self)
                : s.equals("c") ? send(env, server, REL, self) : RECV,
                then(s -> s.equals("i") ? "w" : s.equals("w") ? "c" : "i"));
    }

    /** As {@link #user}; in the critical section it enters and leaves the resource, with an answer each time. */
    private static Proc userOf(int self, int server, int resource) {
        List<String> order = List.of("i", "w", "enter", "ok1", "leave", "ok2", "rel");
        return proc("i", (env, s) -> switch (s) {
            case "i" -> send(env, server, REQ, self);
            case "enter" -> send(env, resource, ENTER, self);
            case "leave" -> send(env, resource, LEAVE, self);
            case "rel" -> send(env, server, REL, self);
            default -> RECV;
        }, then(s -> order.get((order.indexOf(s) + 1) % order.size())));
    }

    /** Fails if one enters while another is inside. */
    private static Proc resource() {
        return proc("empty", (env, s) -> s.equals("bad") ? FAIL : s.startsWith("answer") ? send(last(s), OK) : RECV,
                (s, a) -> {
                    if (s.startsWith("answerIn")) {
                        return "in" + last(s);
                    }
                    if (s.startsWith("answer")) {
                        return "empty";
                    }
                    if (s.equals("empty")) {
                        return "answerIn" + who(a);
                    }
                    return is(a, LEAVE) && who(a) == last(s) ? "answerOut" + who(a) : "bad";
                });
    }

    /** Sends the token 1 and waits; takes 1 as the token, and on 7 waits for the token and then does {@code finish}. */
    private static Proc holder(int partner, Act finish) {
        return proc("t", (env, s) -> switch (s) {
            case "t" -> send(partner, 1);
            case "z" -> finish;
            default -> RECV;
        }, (s, a) -> switch (s) {
            case "t" -> "w";
            case "w" -> is(a, 1) ? "t" : "y";
            default -> "z";
        });
    }

    private static Proc partner(int holder) {
        return proc("w", (env, s) -> s.equals("w") ? RECV : send(holder, 1), then(s -> s.equals("w") ? "t" : "w"));
    }

    /** A server of one client, all states declared. */
    private static Proc serverOf(int client) {
        return proc("s", (env, s) -> s.equals("s") ? RECV : send(client, 5), then(s -> s.equals("s") ? "a" : "s"));
    }

    /** A server of one client that fails at the k-th request. */
    private static Proc counting(int client, int k) {
        return proc("s0", (env, s) -> s.charAt(0) == 's' ? RECV : last(s) == k ? FAIL : send(client, 5),
                then(s -> s.charAt(0) == 's' ? "a" + (last(s) + 1) : "s" + last(s)));
    }

    /**
     * {@code loop { checkpoint(s); check(inv(s)); m = receive(); s = f(s, m); answer }}: the state is 2 and the number
     * of requests of client 0 minus those of client 1. The invariant is that the difference is less than 2.
     */
    private static Proc balance(Act otherwise) {
        return new Proc("s2", (env, s) -> s.charAt(0) == 'a' ? send(s.charAt(1) - '0', 5)
                : last(s) == 0 || last(s) == 4 ? otherwise : RECV, (s, a) -> s.charAt(0) == 'a' ? "s" + last(s)
                : "a" + who(a) + (last(s) + (who(a) == 0 ? 1 : -1)), s -> s.charAt(0) == 's');
    }

    /** Remembers in 1 that the last request was of client 0, in 2 that the last two were of 0 and 1. */
    private static Proc history(boolean fails) {
        return proc("s0", (env, s) -> s.charAt(0) == 's' ? RECV : s.equals("bad") ? FAIL
                : send(s.charAt(1) - '0', 5), (s, a) -> {
                    if (s.charAt(0) == 'a') {
                        return "s" + last(s);
                    }
                    int client = who(a);
                    if (last(s) == 2 && client == 0 && fails) {
                        return "bad";
                    }
                    return "a" + client + (client == 0 ? 1 : last(s) == 1 ? 2 : 0);
                });
    }

    // ---------------------------------------------------------------- automata

    static {
        // T1, T2, T3 of 10.3; T0.md 12.5: the n! orders of service, 4n events, each client cut after its first ack.
        machine("reply1", requestReply(1));
        hand("reply1", "1/0/0", Map.of(4, 1));
        machine("reply2", requestReply(2));
        hand("reply2", "2/0/0", Map.of(8, 2));
        // The server makes a choice of 3 before each answer; the receive of a request can be read again, and then the
        // choice after it is deleted. 2 orders, 3 * 3 choices.
        machine("reply2-choose3", client(0, 2), client(1, 2), heads("s", (env, s) -> s.equals("s") ? RECV
                : s.charAt(0) == 'q' ? new Choose(3) : send(last(s), 5), (s, a) -> s.equals("s") ? "q" + who(a)
                : s.charAt(0) == 'q' ? "a" + last(s) : "s", "s"));
        hand("reply2-choose3", "18/0/0", Map.of(10, 18));
        // The same with the server first, so that the second request comes after the choice.
        machine("choose3-reply2", heads("s", (env, s) -> s.equals("s") ? RECV : s.charAt(0) == 'q' ? new Choose(3)
                : send(last(s), 5), (s, a) -> s.equals("s") ? "q" + who(a) : s.charAt(0) == 'q' ? "a" + last(s)
                : "s", "s"), client(1, 0), client(2, 0));
        hand("choose3-reply2", "18/0/0", Map.of(10, 18));
        machine("reply3", requestReply(3));
        hand("reply3", "6/0/0", Map.of(12, 6));
        machine("reply4", requestReply(4));
        hand("reply4", "24/0/0", Map.of(16, 24));
        // The raw key: T0.md 7.2 and the table of 10.3.
        hand("raw/reply1", "1/0/0", Map.of(6, 1));
        hand("raw/reply2", "8/0/0", Map.of(7, 2, 11, 2, 15, 4));
        // From the table of T0.md 12.5; the oracle may give up on these.
        hand("raw/reply3", "153/0/0", "417/0/0", Map.of());
        // T4. q = 0: send, receive, choice, ack, receive of the ack: the client is cut. q = 1: the server has another
        // state before that receive, so the client sends again.
        machine("assume", client(0, 1), heads("s", (env, s) -> switch (s) {
            case "s" -> RECV;
            case "q" -> new Choose(2);
            case "dead" -> new Assume();
            default -> send(0, 5);
        }, (s, a) -> switch (s) {
            case "s" -> "q";
            case "q" -> "ack" + a;
            default -> s.equals("ack0") ? "s" : "dead";
        }, "s"));
        // In the second one the client waits for the answer of the server at the failed assume: at a receive, too.
        ends("assume", "1/0/1", "1/0", Map.of(5, 1, 6, 1));
        hand("raw/assume", "1/0/1", Map.of(7, 1, 6, 1));
        // The same with all states declared, also the one at the failed assume.
        machine("assume-declared", client(0, 1), proc("s", (env, s) -> switch (s) {
            case "s" -> RECV;
            case "q" -> new Choose(2);
            case "dead" -> ASSUME;
            default -> send(0, 5);
        }, (s, a) -> switch (s) {
            case "s" -> "q";
            case "q" -> "ack" + a;
            default -> s.equals("ack0") ? "s" : "dead";
        }));
        ends("assume-declared", "1/0/1", "1/0", Map.of(5, 1, 6, 1));
        // A process at a failed assume is in the past of a cutoff, with its declared state: a send, the receive of it,
        // and a choice with the value of that receive.
        machine("assume-in-the-key", line(send(1, 1), ASSUME), proc("w", (env, s) -> s.equals("w") ? RECV
                : new Choose(2), then(s -> "l")));
        ends("assume-in-the-key", "2/0/0", "0/0", Map.of(3, 2));
        // T5.
        machine("both-wait", line(RECV), line(RECV));
        ends("both-wait", "0/0/1", "1/0", Map.of(0, 1));
        // The other ends of one execution, with both orders of the processes.
        machine("both-assume", line(ASSUME), line(ASSUME));
        ends("both-assume", "0/0/1", "0/1", Map.of(0, 1));
        machine("assume-and-end", line(ASSUME), line());
        ends("assume-and-end", "0/0/1", "0/1", Map.of(0, 1));
        machine("assume-and-wait", line(ASSUME), line(RECV));
        ends("assume-and-wait", "0/0/1", "1/0", Map.of(0, 1));
        machine("wait-and-assume", line(RECV), line(ASSUME));
        ends("wait-and-assume", "0/0/1", "1/0", Map.of(0, 1));
        // The client is cut after its first ack, and the server waits; the third process stands at a failed assume.
        machine("cut-and-assume", client(0, 1), server(true), line(ASSUME));
        ends("cut-and-assume", "1/0/0", "0/0", Map.of(4, 1));
        machine("assume-and-cut", line(ASSUME), client(1, 2), serverOf(1));
        ends("assume-and-cut", "1/0/0", "0/0", Map.of(4, 1));
        // Only a cut process and one at a failed assume.
        machine("cut-and-assume-only", proc("l", (env, s) -> new Choose(2), then(s -> s)), line(ASSUME));
        ends("cut-and-assume-only", "2/0/0", "0/0", Map.of(1, 2));
        // The same process at a failed assume in one execution, and at a receive in the other: by a choice, by a revisit.
        machine("assume-or-wait", proc("i", (env, s) -> s.equals("i") ? new Choose(2) : s.equals("a") ? ASSUME : RECV,
                (s, a) -> (Integer) a == 0 ? "a" : "w"), line());
        ends("assume-or-wait", "0/0/2", "1/1", Map.of(1, 2));
        machine("assume-or-wait-by-a-revisit", proc("i", (env, s) -> s.equals("i") ? RECV : s.equals("a") ? ASSUME
                : new Recv(true, m -> is(m, 3)), (s, a) -> is(a, 1) ? "a" : "w"), line(send(0, 1)), line(send(0, 2)));
        ends("assume-or-wait-by-a-revisit", "0/0/2", "1/1", Map.of(3, 2));
        // All ends in one program; the last branch has two.
        machine("every-end", proc("i", (env, s) -> switch (s) {
            case "i" -> new Choose(4);
            case "a" -> ASSUME;
            case "w" -> RECV;
            case "l" -> new Choose(2);
            default -> END;
        }, (s, a) -> s.equals("i") ? List.of("e", "a", "w", "l").get((Integer) a) : "l"));
        ends("every-end", "2/1/2", "1/1", Map.of(1, 3, 2, 2));
        hand("raw/both-wait", "0/0/1", Map.of(0, 1));
        // T6: a process without an event, whose initial state is part of every key.
        machine("reply-and-waiting", client(0, 1), server(true), line(RECV));
        hand("reply-and-waiting", "1/0/0", Map.of(4, 1));
        hand("raw/reply-and-waiting", "1/0/0", Map.of(6, 1));
        // T0.md 7.1, with a non-blocking receive that never finds a message.
        machine("ping", heads("a", (env, s) -> s.equals("a") ? send(1, 1) : RECV, then(s -> s.equals("a") ? "w" : "a"),
                "a"), heads("c", (env, s) -> switch (s) {
                    case "c" -> RECV;
                    case "d" -> TRY;
                    case "bad" -> FAIL;
                    default -> send(0, 2);
                }, (s, a) -> switch (s) {
                    case "c" -> "d";
                    case "d" -> a == C5Program.BOTTOM ? "e" : "bad";
                    default -> "c";
                }, "c"));
        hand("ping", "1/0/0", Map.of(5, 1));
        hand("raw/ping", "1/0/0", Map.of(7, 1));
        // T9, T10: finite, so no cut. Three senders and one receive; three senders; two senders and one receive.
        machine("senders3", line(send(3, 1)), line(send(3, 2)), line(send(3, 3)), line(RECV));
        hand("senders3", "0/3/0", Map.of(4, 3));
        machine("no-receiver", line(send(0, 1)), line(send(0, 2)), line(send(0, 3)));
        hand("no-receiver", "0/1/0", Map.of(3, 1));
        machine("senders2", line(send(2, 1)), line(send(2, 2)), line(RECV));
        hand("senders2", "0/2/0", Map.of(3, 2));
        machine("silent", line(), line());
        hand("silent", "0/1/0", Map.of(0, 1));
        // One send and one receive per station; the last receive has the initial value.
        machine("ring3", station(0, 3), station(1, 3), station(2, 3));
        hand("ring3", "1/0/0", Map.of(6, 1));
        // The server is cut when it has the release of the first round, whose past is that round only. The user of it
        // asks again; the others have asked. 3 + 4 + (k - 1) events, one execution for each first user.
        machine("mutex2", user(0, 2), user(1, 2), lock(false));
        hand("mutex2", "2/0/0", Map.of(8, 2));
        machine("mutex3", user(0, 3), user(1, 3), user(2, 3), lock(false));
        hand("mutex3", "3/0/0", Map.of(9, 3));
        // As before, with 4 more events of the user and 4 of the resource: 3 + 8 + 4 + 1.
        machine("resource", userOf(0, 2, 3), userOf(1, 2, 3), lock(false), resource());
        hand("resource", "2/0/0", Map.of(16, 2));
        // A window of two items. p2p: the producer is cut when it has the first ack: its state is 1 again, with one item
        // unread. The consumer goes on: 3 + 4 events.
        machine("window2", proc("2", (env, s) -> s.equals("0") ? RECV : send(1, 1),
                then(s -> s.equals("0") ? "1" : Integer.toString(last(s) - 1))), serverOf(0));
        hand("window2", null, "1/0/0", Map.of(7, 1));
        // The witness is not the initial one but the first event: 2 * 2 choices.
        machine("lasso", proc("i", (env, s) -> new Choose(2), then(s -> "l")));
        hand("lasso", "4/0/0", Map.of(2, 4));
        // A cut iteration before a complete one, and after it.
        machine("cut-then-complete", proc("i", (env, s) -> s.equals("e") ? END : new Choose(2),
                (s, a) -> s.equals("l") || (Integer) a == 0 ? "l" : "e"));
        hand("cut-then-complete", "2/1/0", Map.of(2, 2, 1, 1));
        machine("complete-then-cut", proc("i", (env, s) -> s.equals("e") ? END : new Choose(2),
                (s, a) -> s.equals("l") || (Integer) a == 1 ? "l" : "e"));
        hand("complete-then-cut", "2/1/0", Map.of(2, 2, 1, 1));
        // The same value in another execution is no witness.
        machine("other-execution", proc("x", (env, s) -> s.equals("x") ? new Choose(2) : s.equals("y") ? new Choose(3)
                : END, then(s -> s.equals("x") ? "y" : "z")));
        hand("other-execution", "0/6/0", Map.of(2, 6));
        // The receive that takes the token back is a cutoff; the same receive with 7 is none. In the first program a
        // later send revisits the cutoff; in the second one the send of the token revisits the other.
        machine("revisit-uncuts", holder(1, END), partner(0), line(send(0, 7)));
        hand("revisit-uncuts", "1/0/1", Map.of(5, 1, 6, 1));
        machine("revisit-cuts", line(send(1, 7)), holder(2, END), partner(1));
        hand("revisit-cuts", "1/0/1", Map.of(5, 1, 6, 1));
        // A revisit changes what is before the cutoff of the client: its witness is first the initial execution, then
        // the server's receive of 7.
        machine("revisit-moves-witness", proc("s", (env, s) -> s.length() == 1 ? RECV : send(1, 5),
                (s, a) -> s.length() == 2 ? s.substring(0, 1) : is(a, 7) ? "t" : s + "a"), client(1, 0),
                line(send(0, 7)));
        hand("revisit-moves-witness", "2/0/0", Map.of(6, 2));
        // T0.md section 2: the second send of A is a cutoff, and B reads it. If B chooses as before, its receive is a
        // cutoff (8 events), else its next send (9).
        machine("cutoff-send-is-read", heads("i", (env, s) -> s.equals("a") ? RECV : send(1, 1),
                then(s -> s.equals("a") ? "x" : "a"), "a"), heads("b", (env, s) -> switch (s) {
                    case "b" -> new Choose(2);
                    case "c" -> RECV;
                    default -> send(0, 2);
                }, then(s -> s.equals("b") ? "c" : s.equals("c") ? "d" : "b"), "b"));
        hand("cutoff-send-is-read", "4/0/0", Map.of(8, 2, 9, 2));
        // The last process can still send when the client is cut and the server waits; also as the first process.
        machine("one-cut-one-goes-on", client(0, 1), server(true), line(send(2, 1)));
        hand("one-cut-one-goes-on", "1/0/0", Map.of(5, 1));
        machine("one-goes-on-one-cut", line(send(0, 1)), client(1, 2), serverOf(1));
        hand("one-goes-on-one-cut", "1/0/0", Map.of(5, 1));
        // The same two messages are pending in the other order: equal under asyn, not under p2p.
        machine("rotating-queue", proc("p1", (env, s) -> s.equals("wait") ? RECV : send(1, last(s)),
                (s, a) -> s.equals("p1") ? "p2" : s.equals("wait") ? "again" + (n(a) - 10) : "wait"),
                proc("b", (env, s) -> s.equals("b") ? RECV : send(0, 10 + last(s)),
                        (s, a) -> s.equals("b") ? "k" + n(a) : "b"));
        // Two independent pairs: one is cut, and the other goes on until it is cut too.
        machine("two-pairs", client(0, 1), serverOf(0), client(2, 3), serverOf(2));
        hand("two-pairs", "1/0/0", Map.of(8, 1));
        // checkpoint(s); check(inv(s)) in a loop, with an invariant that holds: the state is the number of requests
        // modulo 3. The first value that comes again is the initial one, after three rounds of 4 events.
        machine("checked", client(0, 1), new Proc("0", (env, s) -> s.equals("3") ? FAIL : s.length() == 1 ? RECV
                : send(0, 5), then(s -> s.length() == 1 ? "a" + (last(s) + 1) % 3 : s.substring(1)),
                s -> s.length() == 1));
        hand("checked", "1/0/0", Map.of(12, 1));
        // The same shape with an assume that fails when one client was served twice more than the other.
        machine("checked-by-assume", client(0, 2), client(1, 2), balance(ASSUME));
        // The server remembers the last clients served, so its state repeats late.
        machine("history", client(0, 2), client(1, 2), history(false));

        // ------------------------------------------------------------ failures

        // T7: at the third tick, 4 + 4 + 2 events.
        machine("bad-tick", proc("s0", (env, s) -> s.equals("s3") ? END : s.charAt(0) == 's' ? send(1, last(s)) : RECV,
                then(s -> s.charAt(0) == 's' ? "w" + last(s) : "s" + (last(s) + 1))),
                proc("s", (env, s) -> s.equals("s") ? RECV : s.equals("v2") ? FAIL : send(0, 5),
                        (s, a) -> s.equals("s") ? "v" + n(a) : "s"));
        // At the fifth request: 4 * 4 + 2 events.
        machine("bad-counter", client(0, 1), counting(0, 5));
        // T11: 4 events.
        machine("bad-collector", line(send(2, 1)), line(send(2, 1)), line(RECV, RECV, FAIL));
        machine("bad-behind-a-repeated-state", proc("i", (env, s) -> s.equals("i") ? new Choose(2)
                : s.equals("bad") ? FAIL : new Choose(3), (s, a) -> s.equals("i") || (Integer) a < 2 ? "l" : "bad"));
        // checkpoint(s); check(inv(s)) in a loop, and the invariant is broken: the state that fails is declared.
        machine("bad-checked", client(0, 2), client(1, 2), balance(FAIL));
        machine("bad-checked-choice", proc("0", (env, s) -> s.equals("2") ? FAIL : new Choose(3),
                (s, a) -> (Integer) a == 0 ? "0" : (Integer) a == 1 ? Integer.toString(last(s) + 1) : s));
        // The process that fails is in the past of a cutoff of the other one.
        machine("bad-in-the-key", line(send(1, 1), FAIL), proc("w", (env, s) -> s.equals("w") ? RECV : new Choose(2),
                then(s -> "l")));
        machine("bad-history", client(0, 2), client(1, 2), history(true));
        // After the cut of the first pair the other one needs three rounds.
        machine("bad-after-a-cut-elsewhere", client(0, 1), serverOf(0), client(2, 3), counting(2, 3));
        machine("bad-after-a-revisited-cutoff", holder(1, FAIL), partner(0), line(send(0, 7)));
        machine("bad-before-a-revisiting-cutoff", line(send(1, 7)), holder(2, FAIL), partner(1));
        // Before the failure of the third process: the first one has ended after events that are not before it.
        machine("bad-with-noise", line(send(0, 1), send(0, 2)), line(send(2, 1)), line(RECV, FAIL), line());
        // Branches with other numbers of each end: 1 complete, 2 blocked, 2 * 2 cut; and a failure.
        machine("bad-after-every-end", proc("i", (env, s) -> switch (s) {
            case "i" -> new Choose(6);
            case "a" -> ASSUME;
            case "w" -> RECV;
            case "l" -> new Choose(2);
            case "bad" -> FAIL;
            default -> END;
        }, (s, a) -> s.equals("i") ? List.of("e", "a", "w", "l", "l", "bad").get((Integer) a) : "l"));
        machine("bad-double-lock", userOf(0, 2, 3), userOf(1, 2, 3), doubleLock(), resource());
        // Under asyn the server need not take a release before the next request, so releases pile up: N is infinite, and
        // no search ends. Any verdict but SAFE is right.
        machine("bad-lock", userOf(0, 2, 3), userOf(1, 2, 3), lock(true), resource());
        // The server remembers the last value and fails if 2 comes after 1: two rounds.
        machine("bad-order-of-choices", proc("h", (env, s) -> switch (s) {
            case "h" -> new Choose(3);
            case "w" -> RECV;
            default -> send(1, last(s));
        }, (s, a) -> s.equals("h") ? "send" + a : s.equals("w") ? "h" : "w"), heads("0", (env, s) -> s.equals("bad")
                ? FAIL : s.startsWith("ack") ? send(0, 5) : RECV, (s, a) -> s.startsWith("ack") ? "" + last(s)
                : last(s) == 1 && n(a) == 2 ? "bad" : "ack" + n(a), "0", "1", "2"));

        // ------------------------------------------------------------ no bound

        machine("backlog", proc("p", (env, s) -> send(1, 1), then(s -> s)), proc("c", (env, s) -> RECV, then(s -> s)));
        machine("backlog-consumer-first", proc("c", (env, s) -> RECV, then(s -> s)),
                proc("p", (env, s) -> send(0, 1), then(s -> s)));
        // T8.
        machine("no-checkpoint", client(0, 1), server(false));
    }

    /** 13 sends and then 13 receives per round: by hand 28 events under p2p, and the first process is cut. */
    static C6Machine longBacklog() {
        Step round = then(s -> Integer.toString((Integer.parseInt(s) + 1) % 14));
        return new C6Machine("long-backlog", List.of(
                proc("0", (env, s) -> s.equals("13") ? RECV : send(1, 1), round),
                proc("0", (env, s) -> s.equals("13") ? send(0, 1) : RECV, round)));
    }

    // ---------------------------------------------------------------- programs with a wrong or a missing declaration

    private static void hidden(String name, Behaviour... processes) {
        HIDDEN.put(name, model -> new C5Program(name, model, List.of(processes)));
    }

    /** The client of request and reply with another action after {@code k} events; its state is declared before it. */
    private static Behaviour clientUntil(int k, Act then) {
        return (env, got) -> got.size() == k ? new Declare(state("h"), then) : got.size() % 2 == 0
                ? new Declare(state("h"), send(env, 1, 1, 0)) : RECV;
    }

    private static final Behaviour SERVER = (env, got) -> got.size() % 2 == 0 ? new Declare(state("s"), RECV)
            : send(0, 5);

    static {
        // Projection cases of 10.3. These violate O-D: a process fails, or stands at a failed assume, behind a cutoff.
        // T0.md says nothing about them, and its P^c has no failure in bad-cutoff-then-failure; the tool sees it.
        hidden("cutoff-then-assume", clientUntil(2, new Assume()), SERVER);
        hand("cutoff-then-assume", "1/0/0", Map.of(4, 1));
        hidden("assume-after-the-second-send", (env, got) -> got.size() == 3 ? new Assume()
                : clientUntil(-1, END).next(env, got), SERVER);
        hand("assume-after-the-second-send", "1/0/0", Map.of(4, 1));
        hand("raw/assume-after-the-second-send", "1/0/0", Map.of(6, 1));
        hidden("bad-cutoff-then-failure", clientUntil(2, FAIL), SERVER);
        // The last event of an ended process has the value of an earlier one: not cut (4.1, step 2).
        Behaviour endsInACutoff = seq(in("s", choose(2)), in("s", act(END)));
        hidden("ended-cutoff", endsInACutoff);
        hand("ended-cutoff", "0/2/0", Map.of(1, 2));
        hidden("ended-cutoff-and-stuck", endsInACutoff, seq(r()));
        hand("ended-cutoff-and-stuck", "0/0/2", Map.of(1, 2));
        // A and B send equal messages and declare what they declared before. Under asyn the two sends have the same
        // value, but neither is before the other: no cutoff, both choose. 2 * 2 executions of 4 events.
        Behaviour sendsAndChooses = seq(in("a", s(2, 1)), in("a", choose(2)));
        hidden("equal-value-not-before", sendsAndChooses, sendsAndChooses, seq());
        hand("equal-value-not-before", "0/4/0", Map.of(4, 4));
        hidden("bad-equal-value-not-before", sendsAndChooses, seq(in("a", s(2, 1)), in("a", choose(2)),
                (env, got) -> (Integer) got.get(1) == 1 ? FAIL : END), seq());
        // As equal-value-not-before, but the past of the last send of A has the first event of B, and the next event of B
        // has the value of that send: A and B at a and b, the messages 1 to A and 2 to C pending. It is not before the
        // send, though B went one step further in the same execution; so no cutoff, and A chooses. asyn only: under p2p
        // the two messages have other senders, so the values differ. 2 + 4 events.
        Behaviour sendsTwice = seq(in("b0", s(1, 1)), in("b", s(2, 2)), in("b", act(END)));
        Behaviour sendsTheSame = seq(in("a", r()), in("a1", s(2, 2)), in("a2", s(1, 1)), in("a", choose(2)));
        hidden("equal-value-one-step-later", sendsTwice, sendsTheSame, seq());
        hand("equal-value-one-step-later", "0/2/0", Map.of(6, 2));
        // The same, and A fails after the choice: a cut would hide the failure.
        hidden("bad-equal-value-one-step-later", sendsTwice, seq(in("a", r()), in("a1", s(2, 2)), in("a2", s(1, 1)),
                in("a", choose(2)), act(FAIL)), seq());
        // The only process is cut, and stands at a failed assume: a cut iteration without any process at a receive.
        hidden("cutoff-then-only-assume", seq(in("s", choose(2)), in("s", act(ASSUME))));
        hand("cutoff-then-only-assume", "2/0/0", Map.of(1, 2));
        // Each send leaves one message more, so the sender is not cut. p2p: the first receive has the initial value.
        Behaviour ping = in("same", s(1, 1));
        Behaviour pong = in("same", r());
        hidden("repeated", seq(ping, ping, ping), seq(pong, pong, pong));
        hand("repeated", null, "1/0/0", Map.of(4, 1));
        // The declaration does not say that the process fails after three rounds. O-D is violated: the failure is
        // missed, as the premise allows.
        hidden("failure-after-repetition", seq(ping, ping, ping), seq(pong, pong, pong, in("same", act(FAIL))));
        hand("failure-after-repetition", null, "1/0/0", Map.of(4, 1));
        hidden("failure-behind-a-wrong-state", clientUntil(-1, END), (env, got) -> got.size() == 7 ? FAIL
                : SERVER.next(env, got));
        hand("failure-behind-a-wrong-state", "1/0/0", Map.of(4, 1));
        // The same, with one process: cut before its second choice, which has another bound.
        hidden("another-choice-behind-a-wrong-state", seq(in("d", choose(2)), in("d", choose(3))));
        hand("another-choice-behind-a-wrong-state", "2/0/0", Map.of(1, 2));
        // The receive is selected when both messages are there.
        hidden("try-with-two-sources", seq(s(2, 1)), seq(s(2, 2)), seq(C5Programs.t()));
        hand("try-with-two-sources", "0/3/0", Map.of(3, 3));
        hidden("try-with-two-of-one-sender", seq(s(1, 1), s(1, 2)), seq(C5Programs.t()));
        hand("try-with-two-of-one-sender", "0/3/0", "0/2/0", Map.of());
        // A replayed receive that passes over an earlier message, or comes after the receive that took it. Pure guards:
        // no drift. The choice of the last process makes the replay.
        hidden("passes-over", seq(r(2), r()), seq(s(0, 1), s(0, 2)), seq(choose(2)));
        hand("passes-over", "0/2/0", Map.of(5, 2));
        hidden("comes-after", seq(r(), r()), seq(s(0, 1), s(0, 2)), seq(choose(2)));
        hand("comes-after", "0/4/0", "0/2/0", Map.of());
        hidden("leaves-one", seq(r(2)), seq(s(0, 1), s(0, 2)), seq(choose(2)));
        hand("leaves-one", "0/2/0", Map.of(4, 2));
    }

    // ---------------------------------------------------------------- random programs

    /** Small random automata; each state is declared, or only some, also those that fail or assume. O-D holds. */
    static C6Machine random(long seed, boolean failures) {
        return random(seed, failures, new StringBuilder());
    }

    /** The same program in words: per process and state its action, and the next state for the answers 0, 1, 2, other. */
    static String randomText(long seed, boolean failures) {
        StringBuilder text = new StringBuilder();
        random(seed, failures, text);
        return text.toString();
    }

    private static C6Machine random(long seed, boolean failures, StringBuilder text) {
        Random x = new Random(seed);
        x.nextInt();
        int processes = 2 + x.nextInt(2);
        List<Proc> all = new ArrayList<>();
        for (int p = 0; p < processes; p++) {
            int states = 2 + x.nextInt(3);
            Act[] acts = new Act[states];
            int[][] next = new int[states][4];
            boolean[] declares = new boolean[states];
            boolean everywhere = x.nextInt(3) > 0;
            text.append(p == 0 ? "" : " || ").append('p').append(p).append(':');
            for (int s = 0; s < states; s++) {
                text.append(' ').append(s).append('=');
                acts[s] = randomAct(x, processes, failures, text);
                declares[s] = everywhere || x.nextInt(3) > 0;
                for (int i = 0; i < 4; i++) {
                    next[s][i] = x.nextInt(states);
                }
                text.append(declares[s] ? " declared" : "").append("->").append(next[s][0]).append(next[s][1])
                        .append(next[s][2]).append(next[s][3]).append(';');
            }
            all.add(new Proc("0", (env, s) -> acts[Integer.parseInt(s)], (s, a) -> Integer.toString(
                    next[Integer.parseInt(s)][branch(a)]), s -> declares[Integer.parseInt(s)]));
        }
        return new C6Machine("random" + seed, all);
    }

    private static int branch(Object answer) {
        return answer instanceof M m ? m.n() : answer instanceof Integer i ? i : 3;
    }

    private static Act randomAct(Random x, int processes, boolean failures, StringBuilder text) {
        int k = x.nextInt(100);
        if (k < 40) {
            int dst = x.nextInt(processes);
            int value = x.nextInt(3);
            text.append("send ").append(value).append(" to p").append(dst);
            return send(dst, value);
        }
        if (k < 82) {
            int v = x.nextInt(3);
            int g = x.nextInt(4);
            Predicate<MpMessage> guard = switch (g) {
                case 0, 1 -> m -> true;
                case 2 -> m -> is(m, v);
                default -> m -> !is(m, v);
            };
            text.append(k < 72 ? "recv" : "tryRecv").append(g < 2 ? "" : g == 2 ? " only " + v : " not " + v);
            return new Recv(k < 72, guard);
        }
        if (k < 92) {
            text.append("choose 2");
            return new Choose(2);
        }
        if (k < 94) {
            text.append("assume false");
            return new Assume();
        }
        text.append(k < 98 && failures ? "fail" : "end");
        return k < 98 && failures ? FAIL : END;
    }

    /** What a random program is picked for. */
    enum Pick { OK, FAIL, BUDGET }

    /** The budgets, and a limit of partial executions, so that every picked program is explored quickly. */
    static final int RANDOM_EVENTS = 14;
    static final int SMALL_BUDGET = 6;
    private static final int RANDOM_LIMIT = 6_000;

    /** The first random program from a seed on that has a cut, or needs more events than the small budget. */
    static C6Machine pick(int number, CommunicationModel model, Pick kind) {
        boolean budget = kind == Pick.BUDGET;
        for (long seed = 1_000_000L * (number + 1); ; seed++) {
            C6Machine m = random(seed, kind == Pick.FAIL);
            C6Oracle.Result o = C6Oracle.explore(m.program(model), C6Oracle.Mode.DECLARED,
                    budget ? SMALL_BUDGET : RANDOM_EVENTS, RANDOM_LIMIT);
            if (o.overflow() || o.exceeded() != budget || o.kinds().isEmpty() == (kind == Pick.FAIL)) {
                continue;
            }
            boolean cuts = o.status().values().stream().anyMatch(s -> s.indexOf('#') >= 0);
            if (budget ? o.status().size() >= 10 : cuts && o.terminals().size() >= 2 && o.terminals().size() <= 80) {
                return m;
            }
        }
    }
}
