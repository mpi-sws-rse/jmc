package org.mpi_sws.jmc.strategies.state;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.Monitors;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.consistency.MpConsistency;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;

/**
 * A declarative enumerator of the execution graphs of straight-line message-passing programs, written
 * independently of the explicit-state strategy: it shares with it only {@link MpConsistency}.
 *
 * <p>A program is a list of processes, each a fixed list of operations: sends, receives with guards
 * (blocking or not), and the notification a monitored receive sends after it (whose payload is the
 * message that receive read). Process {@code i} is task {@code i + 2}; main creates, starts and awaits
 * them all and has no events of its own.
 *
 * <p>A <em>candidate</em> chooses, for each process, a prefix of its list that is the whole list or ends
 * just before a blocking receive (that receive becomes a block event, and nothing after it exists), and,
 * for each receive inside a prefix, a send of the candidate that it reads (each send read at most once),
 * or nothing if the receive is non-blocking. A candidate is a graph of the program iff
 * {@link MpConsistency#check} accepts it and it is <em>maximal</em>: for no block of a receive {@code r}
 * is there an unread send {@code s} of the candidate, of {@code r}'s model, to {@code r}'s process and
 * accepted by its guard, such that replacing the block by {@code r} reading {@code s}, all else unchanged,
 * is accepted.
 *
 * <p>Graphs are compared in a projection: the label sequence of every process, reads-from and the
 * receives that read nothing; no event of main and no spawn or join edge.
 */
final class O2 {

    private O2() {}

    /** One operation of a process. */
    sealed interface Op permits Send, Recv, Echo {}

    /**
     * A send.
     *
     * @param model its model
     * @param dst the destination process (index)
     * @param value the message
     */
    record Send(CommunicationModel model, int dst, MpMessage value) implements Op {}

    /**
     * A receive.
     *
     * @param model its model
     * @param blocking whether it blocks
     * @param guard its predicate
     */
    record Recv(CommunicationModel model, boolean blocking, Predicate<MpMessage> guard) implements Op {}

    /**
     * The notification of a monitored receive: a cd send to {@code monitor} of
     * {@code Notification.Recv(self, m)}, where {@code m} is what the receive at position {@code recv} of
     * the same process read.
     *
     * @param monitor the monitor process
     * @param recv the position of the receive
     */
    record Echo(int monitor, int recv) implements Op {}

    /**
     * A program.
     *
     * @param name its name
     * @param procs the processes' operations
     */
    record Prog(String name, List<List<Op>> procs) {}

    static long task(int proc) {
        return proc + 2L;
    }

    static Recv recv(CommunicationModel m) {
        return new Recv(m, true, x -> true);
    }

    static Recv tryRecv(CommunicationModel m) {
        return new Recv(m, false, x -> true);
    }

    static Send send(CommunicationModel m, int dst, int v) {
        return new Send(m, dst, new StateLitmus.Msg(v));
    }

    /** The cd notification of a monitored send by {@code self} of {@code v} to {@code dst}. */
    static Send notifySend(int self, int monitor, int dst, MpMessage v) {
        return new Send(CommunicationModel.CD, monitor,
                new Monitors.Notification.Send(Tid.of(task(self)), Tid.of(task(dst)), v));
    }

    /**
     * A projected graph.
     *
     * @param labels the processes' label sequences, by task (empty sequences dropped)
     * @param rf receive to send, receives of processes only
     * @param bottoms the receives of processes that read nothing
     */
    record Proj(SortedMap<Long, List<MpLabel>> labels, SortedMap<EventKey, EventKey> rf, Set<EventKey> bottoms) {
        @Override
        public String toString() {
            return "{labels=" + labels + ", rf=" + rf + ", bot=" + bottoms + "}";
        }
    }

    /** The projection of a graph the strategy (or {@code must}) recorded: main (task 1) dropped. */
    static Proj project(GraphCanon c) {
        SortedMap<Long, List<MpLabel>> ls = new TreeMap<>();
        c.labels().forEach((t, l) -> {
            if (t != 1L && !l.isEmpty()) {
                ls.put(t, List.copyOf(l));
            }
        });
        SortedMap<EventKey, EventKey> rf = new TreeMap<>();
        c.rf().forEach((r, s) -> {
            if (r.tid() != 1L && s.tid() != 1L) {
                rf.put(r, s);
            }
        });
        Set<EventKey> bot = new TreeSet<>();
        for (EventKey b : c.bottoms()) {
            if (b.tid() != 1L) {
                bot.add(b);
            }
        }
        return new Proj(ls, rf, bot);
    }

    /** The graphs of a program, split into complete and blocked ones. */
    record Result(Set<Proj> complete, Set<Proj> blocked, int candidates, int consistent) {}

    /** One send event of a candidate. */
    private record SendEv(EventKey key, int proc, int pos, Op op) {}

    /** Enumerates the graphs of {@code p}. */
    static Result enumerate(Prog p) {
        int n = p.procs().size();
        List<List<Integer>> prefixes = new ArrayList<>();
        for (List<Op> ops : p.procs()) {
            List<Integer> ks = new ArrayList<>();
            for (int k = 0; k < ops.size(); k++) {
                if (ops.get(k) instanceof Recv r && r.blocking()) {
                    ks.add(k);
                }
            }
            ks.add(ops.size());
            prefixes.add(ks);
        }
        Set<Proj> complete = new HashSet<>();
        Set<Proj> blocked = new HashSet<>();
        int[] counts = new int[2];
        int[] choice = new int[n];
        while (true) {
            int[] len = new int[n];
            for (int i = 0; i < n; i++) {
                len[i] = prefixes.get(i).get(choice[i]);
            }
            enumerateReads(p, len, complete, blocked, counts);
            int i = 0;
            while (i < n && ++choice[i] == prefixes.get(i).size()) {
                choice[i] = 0;
                i++;
            }
            if (i == n) {
                break;
            }
        }
        return new Result(complete, blocked, counts[0], counts[1]);
    }

    private static void enumerateReads(Prog p, int[] len, Set<Proj> complete, Set<Proj> blocked, int[] counts) {
        int n = len.length;
        List<SendEv> sends = new ArrayList<>();
        List<EventKey> recvs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            List<Op> ops = p.procs().get(i);
            for (int k = 0; k < len[i]; k++) {
                Op op = ops.get(k);
                EventKey key = new EventKey(task(i), k);
                if (op instanceof Recv) {
                    recvs.add(key);
                } else {
                    sends.add(new SendEv(key, i, k, op));
                }
            }
        }
        Map<EventKey, EventKey> rf = new HashMap<>();
        assign(p, len, sends, recvs, 0, rf, new HashSet<>(), complete, blocked, counts);
    }

    private static void assign(Prog p, int[] len, List<SendEv> sends, List<EventKey> recvs, int i,
                               Map<EventKey, EventKey> rf, Set<EventKey> read, Set<Proj> complete,
                               Set<Proj> blocked, int[] counts) {
        if (i == recvs.size()) {
            counts[0]++;
            Optional<ExecutionGraph> g = build(p, len, rf, -1, null);
            if (g.isEmpty() || MpConsistency.check(g.get()).isPresent()) {
                return;
            }
            counts[1]++;
            if (!maximal(p, len, sends, rf, read)) {
                return;
            }
            Proj pr = projection(p, len, rf);
            boolean isBlocked = false;
            for (int k = 0; k < len.length; k++) {
                if (len[k] < p.procs().get(k).size()) {
                    isBlocked = true;
                }
            }
            (isBlocked ? blocked : complete).add(pr);
            return;
        }
        EventKey r = recvs.get(i);
        Recv op = (Recv) p.procs().get((int) (r.tid() - 2)).get((int) r.idx());
        for (SendEv s : sends) {
            if (read.contains(s.key()) || !matchesStatically(s, op, (int) (r.tid() - 2))) {
                continue;
            }
            rf.put(r, s.key());
            read.add(s.key());
            assign(p, len, sends, recvs, i + 1, rf, read, complete, blocked, counts);
            read.remove(s.key());
            rf.remove(r);
        }
        if (!op.blocking()) {
            assign(p, len, sends, recvs, i + 1, rf, read, complete, blocked, counts);
        }
    }

    /** Model and destination of a send against a receive of process {@code proc} (the guard is checked later). */
    private static boolean matchesStatically(SendEv s, Recv r, int proc) {
        if (s.op() instanceof Send x) {
            return x.model() == r.model() && x.dst() == proc;
        }
        if (s.op() instanceof Echo e) {
            return r.model() == CommunicationModel.CD && e.monitor() == proc;
        }
        return false;
    }

    /** The value of the send at {@code key}, given reads-from; empty if it cannot be resolved. */
    private static Optional<MpMessage> value(Prog p, EventKey key, Map<EventKey, EventKey> rf, int depth) {
        if (depth > 64) {
            return Optional.empty();
        }
        int proc = (int) (key.tid() - 2);
        Op op = p.procs().get(proc).get((int) key.idx());
        if (op instanceof Send s) {
            return Optional.of(s.value());
        }
        if (op instanceof Echo e) {
            EventKey src = rf.get(new EventKey(key.tid(), e.recv()));
            if (src == null) {
                return Optional.empty();
            }
            return value(p, src, rf, depth + 1).map(v -> new Monitors.Notification.Recv(Tid.of(key.tid()), v));
        }
        return Optional.empty();
    }

    private static CommunicationModel modelOf(Op op) {
        if (op instanceof Send s) {
            return s.model();
        }
        if (op instanceof Recv r) {
            return r.model();
        }
        return CommunicationModel.CD;
    }

    private static Tid dstOf(Op op) {
        if (op instanceof Send s) {
            return Tid.of(task(s.dst()));
        }
        if (op instanceof Echo e) {
            return Tid.of(task(e.monitor()));
        }
        throw new IllegalArgumentException(op.toString());
    }

    /**
     * The graph of a candidate; with {@code extraProc >= 0} the block of that process is replaced by its
     * receive reading {@code extraSend}. Empty if values cannot be resolved, a guard refuses what is read,
     * or po and rf are cyclic.
     */
    private static Optional<ExecutionGraph> build(Prog p, int[] len, Map<EventKey, EventKey> rf0, int extraProc,
                                                  EventKey extraSend) {
        int n = len.length;
        Map<EventKey, EventKey> rf = new HashMap<>(rf0);
        int[] upto = len.clone();
        if (extraProc >= 0) {
            rf.put(new EventKey(task(extraProc), len[extraProc]), extraSend);
            upto[extraProc] = len[extraProc] + 1;
        }
        // Guards and values.
        for (Map.Entry<EventKey, EventKey> e : rf.entrySet()) {
            Recv r = (Recv) p.procs().get((int) (e.getKey().tid() - 2)).get((int) e.getKey().idx());
            Optional<MpMessage> v = value(p, e.getValue(), rf, 0);
            if (v.isEmpty() || !r.guard().test(v.get())) {
                return Optional.empty();
            }
        }
        ExecutionGraph.Builder b = new ExecutionGraph.Builder();
        int[] next = new int[n];
        int total = 0;
        for (int i = 0; i < n; i++) {
            total += upto[i] + (upto[i] < p.procs().get(i).size() ? 1 : 0);
        }
        Set<EventKey> done = new HashSet<>();
        while (done.size() < total) {
            boolean progressed = false;
            for (int i = 0; i < n; i++) {
                int k = next[i];
                boolean hasBlock = upto[i] < p.procs().get(i).size();
                if (k > upto[i] || (k == upto[i] && !hasBlock)) {
                    continue;
                }
                EventKey key = new EventKey(task(i), k);
                if (k == upto[i]) {
                    b.add(GraphEvent.of(key, new MpLabel.Block()));
                } else {
                    Op op = p.procs().get(i).get(k);
                    if (op instanceof Recv r) {
                        EventKey src = rf.get(key);
                        if (src != null && !done.contains(src)) {
                            continue;
                        }
                        b.add(GraphEvent.receive(key, new MpLabel.Recv(r.model(), r.blocking()), r.guard()));
                    } else {
                        b.add(GraphEvent.of(key, new MpLabel.Send(modelOf(op), dstOf(op), value(p, key, rf,
                                0).orElseThrow())));
                    }
                }
                done.add(key);
                next[i] = k + 1;
                progressed = true;
            }
            if (!progressed) {
                return Optional.empty();
            }
        }
        for (int i = 0; i < n; i++) {
            for (int k = 0; k < upto[i]; k++) {
                EventKey key = new EventKey(task(i), k);
                if (p.procs().get(i).get(k) instanceof Recv) {
                    EventKey src = rf.get(key);
                    if (src != null) {
                        b.readsFrom(key, src);
                    } else {
                        b.readsBottom(key);
                    }
                }
            }
        }
        return Optional.of(b.build());
    }

    private static boolean maximal(Prog p, int[] len, List<SendEv> sends, Map<EventKey, EventKey> rf,
            Set<EventKey> read) {
        for (int i = 0; i < len.length; i++) {
            if (len[i] == p.procs().get(i).size()) {
                continue;
            }
            Recv r = (Recv) p.procs().get(i).get(len[i]);
            for (SendEv s : sends) {
                if (read.contains(s.key()) || !matchesStatically(s, r, i)) {
                    continue;
                }
                Optional<ExecutionGraph> g = build(p, len, rf, i, s.key());
                if (g.isPresent() && MpConsistency.check(g.get()).isEmpty()) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Proj projection(Prog p, int[] len, Map<EventKey, EventKey> rf) {
        SortedMap<Long, List<MpLabel>> ls = new TreeMap<>();
        Set<EventKey> bot = new TreeSet<>();
        for (int i = 0; i < len.length; i++) {
            List<MpLabel> l = new ArrayList<>();
            for (int k = 0; k < len[i]; k++) {
                Op op = p.procs().get(i).get(k);
                EventKey key = new EventKey(task(i), k);
                if (op instanceof Recv r) {
                    l.add(new MpLabel.Recv(r.model(), r.blocking()));
                    if (!rf.containsKey(key)) {
                        bot.add(key);
                    }
                } else {
                    l.add(new MpLabel.Send(modelOf(op), dstOf(op), value(p, key, rf, 0).orElseThrow()));
                }
            }
            if (len[i] < p.procs().get(i).size()) {
                l.add(new MpLabel.Block());
            }
            if (!l.isEmpty()) {
                ls.put(task(i), List.copyOf(l));
            }
        }
        return new Proj(ls, new TreeMap<>(rf), bot);
    }

    /**
     * The program as main's body: creates every process, starts each with an interpreter of its
     * operations, and awaits them, in index order.
     */
    static Runnable program(Prog p) {
        int n = p.procs().size();
        String[] roles = new String[n];
        for (int i = 0; i < n; i++) {
            roles[i] = "p" + i;
        }
        return () -> StateLitmus.threads(roles, (i, t) -> () -> {
            List<Op> ops = p.procs().get(i);
            MpMessage[] got = new MpMessage[ops.size()];
            for (int k = 0; k < ops.size(); k++) {
                Op op = ops.get(k);
                if (op instanceof Send s) {
                    Channel.send(s.model(), t[s.dst()], s.value());
                } else if (op instanceof Echo e) {
                    Channel.send(CommunicationModel.CD, t[e.monitor()],
                            new Monitors.Notification.Recv(MpProcess.self(), got[e.recv()]));
                } else {
                    Recv r = (Recv) op;
                    got[k] = r.blocking()
                            ? Channel.recv(r.model(), r.guard())
                            : Channel.tryRecv(r.model(), r.guard()).orElse(null);
                }
            }
        });
    }
}
