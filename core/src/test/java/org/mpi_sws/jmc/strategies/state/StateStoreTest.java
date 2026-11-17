package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.minus;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.cli.MpProgram;
import org.mpi_sws.jmc.mp.fixtures.MustSection13;
import org.mpi_sws.jmc.mp.fixtures.export.AwaitAllNormal;
import org.mpi_sws.jmc.mp.fixtures.export.AwaitLate;
import org.mpi_sws.jmc.mp.fixtures.export.BlockedAfterOne;
import org.mpi_sws.jmc.mp.fixtures.export.BlockedAlone;
import org.mpi_sws.jmc.mp.fixtures.export.JoinChainSpawn;
import org.mpi_sws.jmc.mp.fixtures.export.MainRecvThenSpawn;
import org.mpi_sws.jmc.mp.fixtures.export.MainRelay;
import org.mpi_sws.jmc.mp.fixtures.export.MainSendsAfterJoin;
import org.mpi_sws.jmc.mp.fixtures.export.MainSendsBeforeJoin;
import org.mpi_sws.jmc.mp.fixtures.export.MustSection13SendsSwapped;
import org.mpi_sws.jmc.mp.fixtures.export.NondetSend;
import org.mpi_sws.jmc.mp.fixtures.export.SRnb;
import org.mpi_sws.jmc.mp.fixtures.export.SendsTid;
import org.mpi_sws.jmc.mp.fixtures.export.SpawnAfterJoin;
import org.mpi_sws.jmc.mp.fixtures.export.SpawnBeforeJoin;
import org.mpi_sws.jmc.mp.fixtures.export.SpawnFirstThenMainRecv;
import org.mpi_sws.jmc.mp.fixtures.counts.NNR;
import org.mpi_sws.jmc.mp.fixtures.counts.NSR;
import org.mpi_sws.jmc.mp.fixtures.counts.NSRNSel;
import org.mpi_sws.jmc.mp.fixtures.counts.NondetK;
import org.mpi_sws.jmc.mp.fixtures.counts.R3Guard;
import org.mpi_sws.jmc.mp.fixtures.counts.SSR;
import org.mpi_sws.jmc.mp.fixtures.counts.SSRBR;
import org.mpi_sws.jmc.mp.state.Identity;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.mp.state.StateKey;
import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Soundness of the value store: what the search keeps with states compared by value is what it finds
 * without a store, and errors that only a value-exact key exposes are found.
 *
 * <p><b>What is compared.</b> Keys of the two identities are not comparable, so both runs are mapped to
 * one observable: the <em>value image</em> of a terminal graph with its status. For every task (main
 * included) it lists each event: a send with its model, destination and the value key of its message; a
 * receive with its model, blocking flag and the value key of the message read (no sender, no index), or
 * nothing read; a choice with its answer; a block. It adds the spawn and join edges, and the messages
 * left unread: per destination as a bag under asyn and cd, per channel as a sequence under p2p, per
 * destination as a bag under mbox. Every part of it is a function of the terminal configuration's value
 * key (the traces with value keys, the buffers reduced to value keys), so equal value keys give equal
 * images: if the value store lost a terminal configuration whose image no kept configuration shares, the
 * two image sets differ. The image is coarser than the key in two places, the emission order of unread
 * mbox messages and the clocks of cd programs; there the count check is an inequality.
 */
class StateStoreTest {

    private static final long LONG = 840;

    /**
     * A program for the comparison.
     *
     * @param name its name
     * @param body main's body
     * @param exact whether the value image is as fine as the value key (no mbox, no cd)
     */
    record P(String name, Supplier<Runnable> body, boolean exact) {}

    static P existing(String name, Supplier<MpProgram> p) {
        return new P(name, () -> p.get()::run, true);
    }

    /** The value image of a graph with its status. */
    static Object image(GraphCanon c, boolean blocked) {
        Map<Long, List<Object>> tasks = new TreeMap<>();
        Set<EventKey> read = new HashSet<>(c.rf().values());
        Map<Object, Object> unread = new HashMap<>();
        c.labels().forEach((t, ls) -> {
            List<Object> l = new ArrayList<>();
            for (int i = 0; i < ls.size(); i++) {
                MpLabel x = ls.get(i);
                EventKey k = new EventKey(t, i);
                if (x instanceof MpLabel.Send s) {
                    l.add(List.of("S", s.model(), s.dst().raw(), ValueKey.of(s.value())));
                    if (!read.contains(k)) {
                        Object slot = switch (s.model()) {
                            case P2P -> List.of("p2p", t, s.dst().raw());
                            default -> List.of(s.model().toString(), s.dst().raw());
                        };
                        if (s.model() == CommunicationModel.P2P) {
                            @SuppressWarnings("unchecked")
                            List<Object> q = (List<Object>) unread.computeIfAbsent(slot, z -> new ArrayList<>());
                            q.add(ValueKey.of(s.value()));
                        } else {
                            @SuppressWarnings("unchecked")
                            Map<Object, Integer> bag = (Map<Object, Integer>) unread.computeIfAbsent(slot,
                                    z -> new HashMap<>());
                            bag.merge(ValueKey.of(s.value()), 1, Integer::sum);
                        }
                    }
                } else if (x instanceof MpLabel.Recv r) {
                    EventKey src = c.rf().get(k);
                    if (src != null) {
                        MpLabel.Send s = (MpLabel.Send) c.labels().get(src.tid()).get((int) src.idx());
                        l.add(List.of("R", r.model(), r.blocking(), ValueKey.of(s.value())));
                    } else {
                        l.add(List.of("R-bottom", r.model()));
                    }
                } else {
                    l.add(x);
                }
            }
            tasks.put(t, l);
        });
        return List.of(blocked, tasks, new HashSet<>(c.hb()), unread);
    }

    static Set<Object> images(StateRun r) {
        Set<Object> out = new HashSet<>();
        r.complete().forEach(c -> out.add(image(c, false)));
        r.blocked().forEach(c -> out.add(image(c, true)));
        return out;
    }

    static List<String> compare(P p) throws Exception {
        List<String> f = new ArrayList<>();
        StateRun off = runState(p.name() + " OFF", p.body().get(), options(Granularity.BIG_STEP, Store.OFF));
        StateRun val = runState(p.name() + " VALUE", p.body().get(), options(Granularity.BIG_STEP, Store.VALUE));
        for (StateRun r : List.of(off, val)) {
            if (r.thrown() != null || r.status() != Search.Status.COMPLETE) {
                f.add(r.describe());
            }
        }
        Set<Object> io = images(off);
        Set<Object> iv = images(val);
        int valueKeys = val.s().terminalStates().size();
        System.out.println("STORE " + p.name() + ": off images " + io.size() + " value images " + iv.size()
                + " value terminal keys " + valueKeys + " off states " + off.s().search().states()
                + " value states " + val.s().search().states() + " exact " + p.exact());
        if (!io.equals(iv)) {
            f.add(p.name() + ": images differ: only without store " + minus(io, iv).size() + ", only with value store "
                    + minus(iv, io).size() + "; e.g. " + minus(io, iv).stream().findFirst().orElse(minus(iv,
                            io).stream().findFirst().orElse(null)));
        }
        if (p.exact() ? valueKeys != io.size() : valueKeys < io.size()) {
            f.add(p.name() + ": value terminal keys " + valueKeys + (p.exact() ? " != " : " < ") + "images "
                    + io.size());
        }
        Set<Object> wrong = new HashSet<>(io);
        wrong.add("an image no run has");
        if (wrong.equals(iv)) {
            f.add("negative control misfired");
        }
        return f;
    }

    static void compareAll(List<P> ps) throws Exception {
        List<String> f = new ArrayList<>();
        for (P p : ps) {
            List<String> g = compare(p);
            g.forEach(x -> System.out.println("  FAILURE " + x));
            f.addAll(g);
        }
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /** The litmus programs, the two-senders example, the chain under p2p and the cut programs. */
    static List<P> litmusAndChain() {
        return List.of(
                new P("NS+R 3", () -> StateLitmus.nsr(3), true),
                new P("NNR 3", () -> StateLitmus.nnr(3), true),
                new P("NS+RN-SEL 3", () -> StateLitmus.nsrnSel(3), true),
                new P("S+S+R", StateLitmus::ssr, true),
                new P("S+S+R monitor sends", StateLitmus::ssrMonitorSends, false),
                new P("S+S+R monitor all", StateLitmus::ssrMonitorAll, false),
                new P("1.3 p2p", () -> StateLitmus.section13(CommunicationModel.P2P), true),
                new P("1.3 cd", () -> StateLitmus.section13(CommunicationModel.CD), false),
                new P("S+R^nb", StateLitmus::srnb, true),
                new P("Example 2.12", StateLitmus::example212, false),
                new P("MBOX-2+1", StateLitmus::mbox21, false),
                new P("P2P->MBOX relay", StateLitmus::p2pMboxRelay, false),
                new P("MBOX-first relay", StateLitmus::mboxFirstRelay, false),
                new P("two unread mbox", StateLitmus::twoUnreadMbox, false),
                new P("nb then recv asyn", () -> StateLitmus.nbThenRecv(CommunicationModel.ASYN), true),
                new P("nb then recv p2p", () -> StateLitmus.nbThenRecv(CommunicationModel.P2P), true),
                new P("daemon reader", StateLitmus::daemonReader, true),
                new P("X1 p2p 1,2", () -> StateLitmus.x1(CommunicationModel.P2P, 1, 2), true),
                new P("X1 p2p 1,1", () -> StateLitmus.x1(CommunicationModel.P2P, 1, 1), true),
                new P("X1 asyn 1,1", () -> StateLitmus.x1(CommunicationModel.ASYN, 1, 1), true),
                new P("X1 mbox 1,1", () -> StateLitmus.x1(CommunicationModel.MBOX, 1, 1), false),
                new P("O2 mutual deadlock p2p", () -> O2.program(StateO2Test.mutualDeadlock(CommunicationModel.P2P)),
                        true),
                new P("O2 mixed", () -> O2.program(StateO2Test.mixed()), false),
                new P("chain p2p", () -> ChainReplicationTest.chain(CommunicationModel.P2P), true),
                new P("cut program a first", () -> StateCutTest.cutProgram(true), false),
                new P("cut program a second", () -> StateCutTest.cutProgram(false), false),
                new P("mbox order, numbers", () -> mboxOrder(false), false),
                new P("mbox order, two tids", () -> mboxOrder(true), false));
    }

    /** The error-free programs of the existing suite in which only main creates processes. */
    static List<P> existingPrograms() {
        return List.of(
                existing("NSR(3)", () -> new NSR(3)),
                existing("NNR(3)", () -> new NNR(3)),
                existing("NSRNSel(3,true)", () -> new NSRNSel(3, true)),
                existing("NSRNSel(3,false)", () -> new NSRNSel(3, false)),
                existing("SSR(2,1,true)", () -> new SSR(2, 1, true)),
                existing("SSR(2,2,true)", () -> new SSR(2, 2, true)),
                existing("SSR(0,1,true)", () -> new SSR(0, 1, true)),
                existing("SSR(1,1,true)", () -> new SSR(1, 1, true)),
                existing("SSR(2,1,false)", () -> new SSR(2, 1, false)),
                existing("SSRBR", SSRBR::new),
                existing("NondetK(2,true)", () -> new NondetK(2, true)),
                existing("NondetK(3,false)", () -> new NondetK(3, false)),
                existing("SRnb", SRnb::new),
                existing("MustSection13", MustSection13::new),
                existing("MustSection13SendsSwapped", MustSection13SendsSwapped::new),
                existing("BlockedAlone", BlockedAlone::new),
                existing("BlockedAfterOne", BlockedAfterOne::new),
                existing("AwaitAllNormal", AwaitAllNormal::new),
                existing("AwaitLate", AwaitLate::new),
                existing("MainRelay", MainRelay::new),
                existing("MainSendsBeforeJoin", MainSendsBeforeJoin::new),
                existing("MainSendsAfterJoin", MainSendsAfterJoin::new),
                existing("NondetSend", NondetSend::new),
                existing("SendsTid", SendsTid::new),
                existing("SpawnAfterJoin", SpawnAfterJoin::new),
                existing("SpawnBeforeJoin", SpawnBeforeJoin::new),
                existing("JoinChainSpawn", JoinChainSpawn::new),
                existing("MainRecvThenSpawn", MainRecvThenSpawn::new),
                existing("SpawnFirstThenMainRecv", SpawnFirstThenMainRecv::new),
                existing("R3Guard(true,false)", () -> new R3Guard(true, false)),
                existing("R3Guard(false,false)", () -> new R3Guard(false, false)));
    }

    /** The litmus programs, the two-senders example, and the chain under p2p. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueStore_litmusAndChain() throws Exception {
        compareAll(litmusAndChain());
    }

    /** The error-free programs of the existing suite in which only main creates processes. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueStore_existingPrograms() throws Exception {
        compareAll(existingPrograms());
    }

    // ------------------------------------------------------------------ store soundness on exact keys

    /** Wall time of a run without a store under every step a decision, beyond which the program is skipped. */
    static final long NO_STORE_MILLIS = 30_000L;

    /**
     * Store soundness as the plan states it: the terminal {@code VALUE} keys, each with its status, of the
     * run with the value store equal those of the run without a store whose keys are {@code VALUE} keys
     * (the image under the value identity of every terminal configuration). Under every step a decision a
     * program whose run without a store does not end within {@link #NO_STORE_MILLIS} is skipped and named.
     *
     * @return the failures
     */
    static List<String> exactKeys(P p, Granularity g, List<String> skipped) throws Exception {
        List<String> f = new ArrayList<>();
        StateStrategy.Options withStore = options(g, Store.VALUE);
        StateStrategy.Options without = g == Granularity.EVENT
                ? new StateStrategy.Options(g, Store.OFF, Identity.VALUE, true, withStore.maxDepth(),
                        withStore.maxStates(), withStore.maxEagerSteps(), NO_STORE_MILLIS)
                : withStore.withoutStore(Identity.VALUE);
        StateRun off = runState(p.name() + " " + g + " no store, VALUE keys", p.body().get(), without);
        if (off.status() == Search.Status.ERROR) {
            // Some existing programs send to a process id fixed in advance; when every step is a decision a
            // sender can run before main has created that process, and the send is the program's error.
            // Both runs must then report the same error.
            StateRun val = runState(p.name() + " " + g + " VALUE store", p.body().get(), withStore);
            System.out.println("EXACT " + p.name() + " " + g + ": an error of the program in both runs: "
                    + off.s().errorMessage() + " / " + val.s().errorMessage());
            if (val.status() != Search.Status.ERROR || !java.util.Objects.equals(off.s().errorMessage(),
                    val.s().errorMessage())) {
                f.add(p.name() + " " + g + ": the run without a store found '" + off.s().errorMessage()
                        + "', the run with the store " + val.describe());
            }
            skipped.add(p.name() + " (error of the program: " + off.s().errorMessage() + ")");
            return f;
        }
        if (off.status() != Search.Status.COMPLETE || off.thrown() != null) {
            if (g == Granularity.EVENT && off.thrown() == null && off.status() == Search.Status.BOUNDED) {
                skipped.add(p.name());
                return f;
            }
            f.add(p.name() + " " + g + ": the run without a store did not complete: " + off.describe());
            return f;
        }
        StateRun val = runState(p.name() + " " + g + " VALUE store", p.body().get(), withStore);
        if (val.status() != Search.Status.COMPLETE || val.thrown() != null) {
            f.add(p.name() + " " + g + ": the run with the value store did not complete: " + val.describe());
            return f;
        }
        Map<StateKey, Boolean> mo = new HashMap<>(off.s().terminalStates());
        Map<StateKey, Boolean> mv = new HashMap<>(val.s().terminalStates());
        System.out.println("EXACT " + p.name() + " " + g + ": keys without store " + mo.size() + " with store "
                + mv.size() + " states " + off.s().search().states() + " / " + val.s().search().states()
                + " equal " + mo.equals(mv));
        if (!mo.equals(mv)) {
            Set<StateKey> lost = minus(mo.keySet(), mv.keySet());
            Set<StateKey> extra = minus(mv.keySet(), mo.keySet());
            long flipped = mo.keySet().stream().filter(k -> mv.containsKey(k) && !mv.get(k).equals(mo.get(k)))
                    .count();
            f.add(p.name() + " " + g + ": terminal VALUE keys differ: " + lost.size() + " only without the store, "
                    + extra.size() + " only with it, " + flipped + " with another status");
        }
        if (!mo.isEmpty()) {
            Map<StateKey, Boolean> wrong = new HashMap<>(mo);
            StateKey k = wrong.keySet().iterator().next();
            wrong.put(k, !wrong.get(k));
            if (wrong.equals(mv)) {
                f.add(p.name() + " " + g + ": negative control (one status exchanged) misfired");
            }
        }
        return f;
    }

    static void exactAll(List<P> ps, Granularity g) throws Exception {
        List<String> f = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (P p : ps) {
            List<String> x = exactKeys(p, g, skipped);
            x.forEach(y -> System.out.println("  FAILURE " + y));
            f.addAll(x);
        }
        System.out.println("EXACT " + g + ": " + (ps.size() - skipped.size()) + " compared, not compared (no store"
                + " did not end in time, or an error of the program) " + skipped);
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_litmusAndChain_bigStep() throws Exception {
        exactAll(litmusAndChain(), Granularity.BIG_STEP);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_existingPrograms_bigStep() throws Exception {
        exactAll(existingPrograms(), Granularity.BIG_STEP);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_litmusAndChain_event() throws Exception {
        exactAll(litmusAndChain(), Granularity.EVENT);
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void valueKeys_existingPrograms_event() throws Exception {
        exactAll(existingPrograms(), Granularity.EVENT);
    }

    // ------------------------------------------------------------------ errors only exact keys expose

    /** A message carrying a process id. */
    public record TidMsg(Tid t) implements MpMessage {}

    /** A message carrying a set of process ids. */
    public record TidSetMsg(Set<Tid> s) implements MpMessage {}

    /** A message carrying a set of numbers. */
    public record IntSetMsg(Set<Integer> s) implements MpMessage {}

    /** A go signal. */
    public record Go() implements MpMessage {}

    private static boolean roleIsQ(MpMessage m) {
        if (m instanceof TidMsg x) {
            return "q".equals(x.t().role());
        }
        Tid t = ((TidSetMsg) m).s().iterator().next();
        return "q".equals(t.role());
    }

    /**
     * Two ids of Q that are equal but differ in their role: P (task 2) sends Q's id from Q's handle (role
     * "q"), Q (task 3) sends its own id ({@code self()}, no role), both to R (task 4) under asyn. R
     * receives one, makes a choice, and asserts the role is "q". In a set when {@code inSet}.
     */
    static Runnable twoTidAfterChoice(boolean inSet) {
        return () -> {
            MpProcess.Pending pp = MpProcess.create("p");
            MpProcess.Pending pq = MpProcess.create("q");
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tq = pq.tid();
            Tid tr = pr.tid();
            MpProcess.Handle hp = pp.start(() -> Channel.send(CommunicationModel.ASYN, tr,
                    inSet ? new TidSetMsg(Set.of(tq)) : new TidMsg(tq)));
            MpProcess.Handle hq = pq.start(() -> Channel.send(CommunicationModel.ASYN, tr,
                    inSet ? new TidSetMsg(Set.of(MpProcess.self())) : new TidMsg(MpProcess.self())));
            MpProcess.Handle hr = pr.start(() -> {
                MpMessage m = Channel.recv(CommunicationModel.ASYN);
                Nondet.chooseBoolean();
                if (!roleIsQ(m)) {
                    throw new AssertionError("role lost: " + m);
                }
            });
            hp.await();
            hq.await();
            hr.await();
        };
    }

    /**
     * The same two ids, told apart only by the order of two mbox emissions: P (task 2) sends Q's id with
     * its role to R under mbox, then a go signal under p2p; Q (task 3) sends its own id (no role) to R
     * under mbox; R (task 4) receives the go signal, then the earliest mbox message, and asserts its role
     * is "q". Only the emission order Q before P fails, and in it the processes' traces are those of the
     * order P before Q: only the mbox buffer differs.
     */
    static Runnable twoTidMboxOrder(boolean inSet) {
        return () -> {
            MpProcess.Pending pp = MpProcess.create("p");
            MpProcess.Pending pq = MpProcess.create("q");
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tq = pq.tid();
            Tid tr = pr.tid();
            MpProcess.Handle hp = pp.start(() -> {
                Channel.send(CommunicationModel.MBOX, tr, inSet ? new TidSetMsg(Set.of(tq)) : new TidMsg(tq));
                Channel.send(CommunicationModel.P2P, tr, new Go());
            });
            MpProcess.Handle hq = pq.start(() -> Channel.send(CommunicationModel.MBOX, tr,
                    inSet ? new TidSetMsg(Set.of(MpProcess.self())) : new TidMsg(MpProcess.self())));
            MpProcess.Handle hr = pr.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                MpMessage m = Channel.recv(CommunicationModel.MBOX);
                if (!roleIsQ(m)) {
                    throw new AssertionError("role lost: " + m);
                }
            });
            hp.await();
            hq.await();
            hr.await();
        };
    }

    /**
     * The two-tid mbox-order shape without an assertion: P (task 2) sends R a message under mbox, then a go
     * signal under p2p; Q (task 3) sends R a message under mbox; R (task 4) receives the go signal, then
     * the earliest mbox message. With {@code tids} the two messages are Q's id with its role and Q's own id
     * (equal, not value-identical); otherwise 1 and 2. R reads Q's message only in the emission order Q
     * before P, whose traces are those of the order P before Q: the two configurations differ only in the
     * order of the mbox buffer, and only the value key of the buffer (its order, its entries' value
     * identity) keeps them apart.
     */
    static Runnable mboxOrder(boolean tids) {
        return () -> {
            MpProcess.Pending pp = MpProcess.create("p");
            MpProcess.Pending pq = MpProcess.create("q");
            MpProcess.Pending pr = MpProcess.create("r");
            Tid tq = pq.tid();
            Tid tr = pr.tid();
            MpProcess.Handle hp = pp.start(() -> {
                Channel.send(CommunicationModel.MBOX, tr, tids ? new TidMsg(tq) : new Msg(1));
                Channel.send(CommunicationModel.P2P, tr, new Go());
            });
            MpProcess.Handle hq = pq.start(() -> Channel.send(CommunicationModel.MBOX, tr,
                    tids ? new TidMsg(MpProcess.self()) : new Msg(2)));
            MpProcess.Handle hr = pr.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.recv(CommunicationModel.MBOX);
            });
            hp.await();
            hq.await();
            hr.await();
        };
    }

    /**
     * The set-order program: A sends R two equal sets, iterating [1, 2] and [2, 1] (unmodifiable views of
     * linked hash sets), under asyn; R receives one, makes a choice, and forwards its elements in
     * iteration order to C under p2p; C asserts the first is that of A's first set ({@code variant} 1) or
     * of its second ({@code variant} 2).
     */
    static Runnable setOrder(int variant) {
        return () -> {
            MpProcess.Pending pa = MpProcess.create("a");
            MpProcess.Pending pr = MpProcess.create("r");
            MpProcess.Pending pc = MpProcess.create("c");
            Tid tr = pr.tid();
            Tid tc = pc.tid();
            MpProcess.Handle ha = pa.start(() -> {
                Channel.send(CommunicationModel.ASYN, tr,
                        new IntSetMsg(Collections.unmodifiableSet(new LinkedHashSet<>(List.of(1, 2)))));
                Channel.send(CommunicationModel.ASYN, tr,
                        new IntSetMsg(Collections.unmodifiableSet(new LinkedHashSet<>(List.of(2, 1)))));
            });
            MpProcess.Handle hr = pr.start(() -> {
                IntSetMsg m = (IntSetMsg) Channel.recv(CommunicationModel.ASYN);
                Nondet.chooseBoolean();
                for (int e : m.s()) {
                    Channel.send(CommunicationModel.P2P, tc, new Msg(e));
                }
            });
            MpProcess.Handle hc = pc.start(() -> {
                Msg first = (Msg) Channel.recv(CommunicationModel.P2P);
                Channel.recv(CommunicationModel.P2P);
                int want = variant == 1 ? 1 : 2;
                if (first.v() != want) {
                    throw new AssertionError("first element " + first.v() + ", expected " + want);
                }
            });
            ha.await();
            hr.await();
            hc.await();
        };
    }

    /** S+S+R where R asserts that it first reads 1: false when S2's message is read first. */
    static Runnable ssrAssertFirst() {
        return () -> StateLitmus.threads(new String[] {"r", "s1", "s2"}, (i, t) -> i == 0
                ? () -> {
                    Msg m = (Msg) Channel.recv(CommunicationModel.P2P);
                    Channel.recv(CommunicationModel.P2P);
                    if (m.v() != 1) {
                        throw new AssertionError("read " + m.v() + " first");
                    }
                }
                : () -> Channel.send(CommunicationModel.P2P, t[0], new Msg(i)));
    }

    static List<String> errorEverywhere(String name, Supplier<Runnable> body, String text) throws Exception {
        List<String> f = new ArrayList<>();
        for (StateStrategy.Options o : List.of(options(Granularity.BIG_STEP, Store.OFF),
                options(Granularity.BIG_STEP, Store.FINE), options(Granularity.BIG_STEP, Store.VALUE),
                options(Granularity.EVENT, Store.FINE), options(Granularity.EVENT, Store.VALUE))) {
            StateRun r = runState(name + " " + o.granularity() + "/" + o.store(), body.get(), o);
            String msg = (Objects.toString(r.s().errorMessage(), "") + " "
                    + (r.thrown() == null ? "" : Objects.toString(r.thrown().getMessage(), "")));
            System.out.println("STORE error " + name + " " + o.granularity() + "/" + o.store() + ": " + r.status()
                    + " states " + r.s().search().states() + " cex " + r.s().counterexample());
            if (r.status() != Search.Status.ERROR || !msg.contains(text)) {
                f.add(name + " " + o.granularity() + "/" + o.store() + ": expected an error with '" + text + "'; "
                        + r.describe());
            }
        }
        return f;
    }

    /** Every error program: the error is found with every store and in both granularities. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void errorsFound_everyStore() throws Exception {
        List<String> f = new ArrayList<>();
        f.addAll(errorEverywhere("S+S+R assert first", StateStoreTest::ssrAssertFirst, "read 2 first"));
        f.addAll(errorEverywhere("two tid after choice", () -> twoTidAfterChoice(false), "role lost"));
        f.addAll(errorEverywhere("two tid in set after choice", () -> twoTidAfterChoice(true), "role lost"));
        f.addAll(errorEverywhere("two tid mbox order", () -> twoTidMboxOrder(false), "role lost"));
        f.addAll(errorEverywhere("two tid in set mbox order", () -> twoTidMboxOrder(true), "role lost"));
        f.addAll(errorEverywhere("set order variant 1", () -> setOrder(1), "first element 2"));
        f.addAll(errorEverywhere("set order variant 2", () -> setOrder(2), "first element 1"));
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }
}
