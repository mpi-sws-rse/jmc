package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.O2.notifySend;
import static org.mpi_sws.jmc.strategies.state.O2.recv;
import static org.mpi_sws.jmc.strategies.state.O2.send;
import static org.mpi_sws.jmc.strategies.state.O2.tryRecv;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.minus;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runMust;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.graph.GraphCanon;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.O2.Echo;
import org.mpi_sws.jmc.strategies.state.O2.Op;
import org.mpi_sws.jmc.strategies.state.O2.Prog;
import org.mpi_sws.jmc.strategies.state.O2.Proj;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.MustRun;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The declarative enumerator against hand counts and {@code must} (its own validation), then the
 * explicit-state strategy (big steps, no store) against the enumerator on every litmus row in the
 * enumerator's domain, in the enumerator's projection.
 */
class StateO2Test {

    private static final long LONG = 840;
    private static final CommunicationModel P2P = CommunicationModel.P2P;
    private static final CommunicationModel ASYN = CommunicationModel.ASYN;
    private static final CommunicationModel CD = CommunicationModel.CD;
    private static final CommunicationModel MBOX = CommunicationModel.MBOX;

    /**
     * One row.
     *
     * @param prog the program as data
     * @param body main's body under test (a handwritten thread-style program, or the interpreted data)
     * @param complete complete graphs, by hand
     * @param blocked blocked graphs, by hand
     * @param must whether must applies (p2p and asyn only)
     */
    record Row(Prog prog, Supplier<Runnable> body, int complete, int blocked, boolean must) {}

    @SafeVarargs
    private static List<List<Op>> procs(List<Op>... ps) {
        return List.of(ps);
    }

    static Prog nsr3() {
        return new Prog("NS+R N=3", procs(List.of(recv(P2P)), List.of(send(P2P, 0, 1)), List.of(send(P2P, 0, 2)),
                List.of(send(P2P, 0, 3))));
    }

    static Prog nnr3() {
        return new Prog("NNR N=3", procs(List.of(tryRecv(ASYN)), List.of(tryRecv(ASYN)), List.of(tryRecv(ASYN))));
    }

    static Prog nsrnSel3() {
        List<Op> r = new ArrayList<>();
        for (int k = 1; k <= 3; k++) {
            int want = k;
            r.add(new O2.Recv(P2P, true, m -> m instanceof Msg x && x.v() == want));
        }
        return new Prog("NS+RN-SEL N=3", procs(r, List.of(send(P2P, 0, 1)), List.of(send(P2P, 0, 2)),
                List.of(send(P2P, 0, 3))));
    }

    static Prog ssr() {
        return new Prog("S+S+R", procs(List.of(recv(P2P), recv(P2P)), List.of(send(P2P, 0, 1)), List.of(send(P2P, 0,
                2))));
    }

    static Prog ssrMonitorSends() {
        return new Prog("S+S+R monitor of sends", procs(List.of(recv(P2P), recv(P2P)),
                List.of(notifySend(1, 3, 0, new Msg(1)), send(P2P, 0, 1)),
                List.of(notifySend(2, 3, 0, new Msg(2)), send(P2P, 0, 2)),
                List.of(recv(CD), recv(CD))));
    }

    static Prog ssrMonitorAll() {
        return new Prog("S+S+R monitor of sends and receives", procs(
                List.of(recv(P2P), new Echo(3, 0), recv(P2P), new Echo(3, 2)),
                List.of(notifySend(1, 3, 0, new Msg(1)), send(P2P, 0, 1)),
                List.of(notifySend(2, 3, 0, new Msg(2)), send(P2P, 0, 2)),
                List.of(recv(CD), recv(CD), recv(CD), recv(CD))));
    }

    static Prog section13(CommunicationModel m) {
        return new Prog("Must 1.3 " + m, procs(List.of(send(m, 2, 1), send(m, 1, 2)), List.of(recv(m), send(m, 2, 3)),
                List.of(recv(m), recv(m))));
    }

    static Prog srnb() {
        return new Prog("S+R^nb", procs(List.of(send(ASYN, 1, 1)), List.of(tryRecv(ASYN))));
    }

    static Prog example212() {
        return new Prog("Example 2.12", procs(
                List.of(notifySend(0, 3, 2, new Msg(1)), send(P2P, 2, 1), send(P2P, 1, 1)),
                List.of(recv(P2P), notifySend(1, 3, 2, new Msg(2)), send(P2P, 2, 2)),
                List.of(recv(P2P)),
                List.of(recv(CD), recv(CD))));
    }

    static Prog mbox21() {
        return new Prog("MBOX-2+1", procs(List.of(send(MBOX, 1, 1), send(MBOX, 1, 2)),
                List.of(recv(MBOX), recv(MBOX), recv(MBOX)), List.of(send(MBOX, 1, 3))));
    }

    static Prog p2pMboxRelay() {
        return new Prog("P2P->MBOX relay", procs(List.of(send(P2P, 1, 10), send(MBOX, 2, 1)),
                List.of(recv(P2P), send(MBOX, 2, 2)), List.of(recv(MBOX), recv(MBOX))));
    }

    static Prog mboxFirstRelay() {
        return new Prog("MBOX-first relay", procs(List.of(send(MBOX, 2, 1), send(P2P, 1, 10)),
                List.of(recv(P2P), send(MBOX, 2, 2)), List.of(recv(MBOX), recv(MBOX))));
    }

    static Prog twoUnreadMbox() {
        return new Prog("two unread mbox", procs(List.of(), List.of(send(MBOX, 0, 1)), List.of(send(MBOX, 0, 2))));
    }

    static Prog nbThenRecv(CommunicationModel m) {
        return new Prog("nb then recv " + m, procs(List.of(send(m, 1, 1)), List.of(tryRecv(m), recv(m))));
    }

    /** Each process receives, then sends to the other: nothing can be read. */
    static Prog mutualDeadlock(CommunicationModel m) {
        return new Prog("mutual receive deadlock " + m, procs(List.of(recv(m), send(m, 1, 1)), List.of(recv(m),
                send(m, 0, 2))));
    }

    /** One send, two receives: the block of the first receive is not maximal (the send is unread). */
    static Prog oneSendTwoRecvs(CommunicationModel m) {
        return new Prog("one send two receives " + m, procs(List.of(send(m, 1, 1)), List.of(recv(m), recv(m))));
    }

    /** A send its only receive's guard refuses: the block stays, with the send unread. */
    static Prog guardRefuses() {
        return new Prog("guard refuses p2p", procs(List.of(send(P2P, 1, 1)),
                List.of(new O2.Recv(P2P, true, m -> m instanceof Msg x && x.v() == 2))));
    }

    /**
     * Mixed models: A sends 1 under p2p and 2 under asyn to B; B receives under asyn, then under p2p, then
     * makes a non-blocking cd receive that nothing can answer.
     */
    static Prog mixed() {
        return new Prog("mixed p2p/asyn/cd", procs(List.of(send(P2P, 1, 1), send(ASYN, 1, 2)),
                List.of(recv(ASYN), recv(P2P), tryRecv(CD))));
    }

    static List<Row> rows() {
        return List.of(
                new Row(nsr3(), () -> StateLitmus.nsr(3), 3, 0, true),
                new Row(nnr3(), () -> StateLitmus.nnr(3), 1, 0, true),
                new Row(nsrnSel3(), () -> StateLitmus.nsrnSel(3), 1, 0, true),
                new Row(ssr(), StateLitmus::ssr, 2, 0, true),
                new Row(ssrMonitorSends(), StateLitmus::ssrMonitorSends, 4, 0, false),
                new Row(ssrMonitorAll(), StateLitmus::ssrMonitorAll, 6, 0, false),
                new Row(section13(P2P), () -> StateLitmus.section13(P2P), 2, 0, true),
                new Row(section13(CD), () -> StateLitmus.section13(CD), 1, 0, false),
                new Row(srnb(), StateLitmus::srnb, 2, 0, true),
                new Row(example212(), StateLitmus::example212, 2, 0, false),
                new Row(mbox21(), StateLitmus::mbox21, 3, 0, false),
                new Row(p2pMboxRelay(), StateLitmus::p2pMboxRelay, 2, 0, false),
                new Row(mboxFirstRelay(), StateLitmus::mboxFirstRelay, 1, 0, false),
                new Row(twoUnreadMbox(), StateLitmus::twoUnreadMbox, 1, 0, false),
                new Row(nbThenRecv(ASYN), () -> StateLitmus.nbThenRecv(ASYN), 1, 1, true),
                new Row(nbThenRecv(P2P), () -> StateLitmus.nbThenRecv(P2P), 1, 1, true),
                interpreted(mutualDeadlock(P2P), 0, 1, true),
                interpreted(mutualDeadlock(CD), 0, 1, false),
                interpreted(mutualDeadlock(MBOX), 0, 1, false),
                interpreted(oneSendTwoRecvs(P2P), 0, 1, true),
                interpreted(oneSendTwoRecvs(MBOX), 0, 1, false),
                interpreted(guardRefuses(), 0, 1, true),
                interpreted(mixed(), 1, 0, false));
    }

    private static Row interpreted(Prog p, int complete, int blocked, boolean must) {
        return new Row(p, () -> O2.program(p), complete, blocked, must);
    }

    static Set<Proj> project(Set<GraphCanon> cs) {
        Set<Proj> out = new HashSet<>();
        for (GraphCanon c : cs) {
            out.add(O2.project(c));
        }
        return out;
    }

    /** The enumerator itself: hand counts on every row, and equal projected sets with must where it applies. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void o2_againstHandCountsAndMust() throws Exception {
        List<String> f = new ArrayList<>();
        for (Row r : rows()) {
            O2.Result o = O2.enumerate(r.prog());
            System.out.println("O2 " + r.prog().name() + " candidates " + o.candidates() + " consistent "
                    + o.consistent()
                    + " graphs " + o.complete().size() + "/" + o.blocked().size());
            if (o.complete().size() != r.complete() || o.blocked().size() != r.blocked()) {
                f.add(r.prog().name() + ": O2 " + o.complete().size() + "/" + o.blocked().size() + ", by hand "
                        + r.complete() + "/" + r.blocked() + "; " + o.complete() + " " + o.blocked());
            }
            if (o.complete().size() + 1 == r.complete() && o.blocked().size() == r.blocked()) {
                f.add("negative control misfired");
            }
            if (r.must()) {
                MustRun m = runMust(r.prog().name() + " must", r.body().get());
                Set<Proj> mc = project(m.complete());
                Set<Proj> mb = project(m.blocked());
                if (!mc.equals(o.complete()) || !mb.equals(o.blocked())) {
                    f.add(r.prog().name() + ": O2 vs must differ: only in O2 " + minus(o.complete(), mc)
                            + minus(o.blocked(), mb)
                            + "; only in must " + minus(mc, o.complete()) + minus(mb, o.blocked()));
                }
            }
        }
        // A deliberately wrong program text must disagree with the hand count (S+S+R with one sender).
        O2.Result wrong = O2.enumerate(new Prog("S+R", procs(List.of(recv(P2P), recv(P2P)), List.of(send(P2P, 0, 1)))));
        if (wrong.complete().size() == 2) {
            f.add("negative control: a one-sender program has S+S+R's count");
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /** The strategy (big steps, no store) against the enumerator, every row, projected graph sets. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void state_equalsO2() throws Exception {
        List<String> f = new ArrayList<>();
        for (Row r : rows()) {
            O2.Result o = O2.enumerate(r.prog());
            StateRun s = runState(r.prog().name() + " BIG_STEP/OFF", r.body().get(), options(Granularity.BIG_STEP,
                    Store.OFF));
            if (s.thrown() != null || s.status() != Search.Status.COMPLETE) {
                f.add(s.describe());
            }
            Set<Proj> sc = project(s.complete());
            Set<Proj> sb = project(s.blocked());
            boolean eq = sc.equals(o.complete()) && sb.equals(o.blocked());
            System.out.println("O2 vs state " + r.prog().name() + ": O2 " + o.complete().size() + "/"
                    + o.blocked().size()
                    + " state " + sc.size() + "/" + sb.size() + " equal " + eq);
            if (!eq) {
                f.add(r.prog().name() + ": only in O2 " + minus(o.complete(), sc) + minus(o.blocked(), sb)
                        + "; only in state " + minus(sc, o.complete()) + minus(sb, o.blocked()));
            }
            Set<Proj> wrong = new HashSet<>(o.complete());
            wrong.addAll(o.blocked());
            if (!o.blocked().isEmpty() && !o.complete().isEmpty() && sc.equals(wrong)) {
                f.add("negative control misfired");
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }
}
