package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.firstLine;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.inconsistent;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.minus;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runMust;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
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
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.mp.state.StateKey;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.Guards;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.MustRun;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * The explicit-state strategy on thread-style litmus programs: graph counts derived by hand, graph sets
 * against {@code must}, terminal configurations of the per-event reference against the big-step
 * semantics, consistency of every recorded graph, determinism of repeated explorations, the computed
 * two-senders example with hand-computed state counts, and a program that does not repeat itself.
 *
 * <p>Each row method checks one program under all modes and collects every failure before it fails, so
 * one run reports every disagreement. Each also evaluates its count check against a deliberately wrong
 * expectation on the same results and requires that to fail (a check that cannot fail is a defect).
 */
class StateLitmusTest {

    private static final long LONG = 840;

    /**
     * One litmus row.
     *
     * @param name the row's name
     * @param body main's body, made fresh for every run
     * @param complete distinct complete graphs, derived by hand
     * @param blocked distinct blocked graphs, derived by hand
     * @param must whether {@code must} applies (p2p and asyn only)
     * @param terminalKeys distinct terminal configurations under fine identity, derived by hand; -1 if not derived
     * @param guards the receive predicates, to rebuild graphs for the consistency check
     */
    record Row(String name, Supplier<Runnable> body, int complete, int blocked, boolean must, int terminalKeys,
               Guards guards) {}

    /** NS+RN-SEL's receiver is task 2; its k-th receive (from 0) accepts only the value k + 1. */
    private static final Guards NSRN_SEL_GUARDS = (tid, k) -> tid == 2
            ? m -> m instanceof Msg x && x.v() == k + 1
            : m -> true;

    /** The failures of the count check of a row on a run with store off. */
    static List<String> countFailures(StateRun off, int complete, int blocked) {
        List<String> f = new ArrayList<>();
        if (off.complete().size() != complete) {
            f.add(off.label() + ": complete graphs " + off.complete().size() + ", expected " + complete);
        }
        if (off.blocked().size() != blocked) {
            f.add(off.label() + ": blocked graphs " + off.blocked().size() + ", expected " + blocked);
        }
        return f;
    }

    static void requireComplete(StateRun r, List<String> f) {
        if (r.thrown() != null || r.status() != Search.Status.COMPLETE) {
            f.add(r.describe());
        }
    }

    static void requireSame(StateRun a, StateRun b, List<String> f) {
        if (!a.numbers().equals(b.numbers())) {
            f.add("determinism: " + a.label() + " [" + a.numbers() + "] vs [" + b.numbers() + "]");
        }
        if (!a.keys().equals(b.keys())) {
            f.add("determinism: terminal keys differ between " + a.label() + " and " + b.label());
        }
        if (!a.complete().equals(b.complete()) || !a.blocked().equals(b.blocked())) {
            f.add("determinism: graph sets differ between " + a.label() + " and " + b.label());
        }
    }

    /** The failures of comparing the maps terminal key -> blocked of two runs. */
    static List<String> sameTerminalMaps(String what, StateRun a, StateRun b) {
        Map<StateKey, Boolean> ma = a.s().terminalStates();
        Map<StateKey, Boolean> mb = b.s().terminalStates();
        if (ma.equals(mb)) {
            return List.of();
        }
        long flipped = ma.keySet().stream().filter(k -> mb.containsKey(k) && !mb.get(k).equals(ma.get(k))).count();
        return List.of(what + ": terminal maps differ: " + ma.size() + " vs " + mb.size() + " keys, only in the first "
                + minus(ma.keySet(), mb.keySet()).size() + ", only in the second " + minus(mb.keySet(),
                        ma.keySet()).size()
                + ", " + flipped + " with another status");
    }

    static void row(Row r) throws Exception {
        List<String> f = new ArrayList<>();
        StateRun off1 = runState(r.name() + " BIG_STEP/OFF #1", r.body().get(), options(Granularity.BIG_STEP,
                Store.OFF));
        StateRun off2 = runState(r.name() + " BIG_STEP/OFF #2", r.body().get(), options(Granularity.BIG_STEP,
                Store.OFF));
        StateRun fine1 = runState(r.name() + " BIG_STEP/FINE #1", r.body().get(), options(Granularity.BIG_STEP,
                Store.FINE));
        StateRun fine2 = runState(r.name() + " BIG_STEP/FINE #2", r.body().get(), options(Granularity.BIG_STEP,
                Store.FINE));
        StateRun ev1 = runState(r.name() + " EVENT/FINE #1", r.body().get(), options(Granularity.EVENT, Store.FINE));
        StateRun ev2 = runState(r.name() + " EVENT/FINE #2", r.body().get(), options(Granularity.EVENT, Store.FINE));
        for (StateRun x : List.of(off1, off2, fine1, fine2, ev1, ev2)) {
            requireComplete(x, f);
        }

        // Hand counts.
        f.addAll(countFailures(off1, r.complete(), r.blocked()));
        if (countFailures(off1, off1.complete().size() + 1, r.blocked()).isEmpty()) {
            f.add("negative control: the count check accepted a wrong expectation");
        }
        if (r.terminalKeys() >= 0 && off1.keys().size() != r.terminalKeys()) {
            f.add("terminal fine keys " + off1.keys().size() + ", expected " + r.terminalKeys());
        }

        // Determinism.
        requireSame(off1, off2, f);
        requireSame(fine1, fine2, f);
        requireSame(ev1, ev2, f);

        // R versus G: the maps terminal fine key -> blocked.
        f.addAll(sameTerminalMaps("R vs G: EVENT/FINE vs BIG_STEP/FINE", ev1, fine1));
        f.addAll(sameTerminalMaps("BIG_STEP/FINE vs BIG_STEP/OFF", fine1, off1));
        if (!fine1.s().terminalStates().isEmpty()) {
            Map<StateKey, Boolean> wrong = new HashMap<>(fine1.s().terminalStates());
            StateKey k = wrong.keySet().iterator().next();
            wrong.put(k, !wrong.get(k));
            if (wrong.equals(ev1.s().terminalStates())) {
                f.add("negative control: the map comparison accepted an exchanged status");
            }
        }
        // R versus G: terminal fine keys, and terminal counts where comparable.
        if (!ev1.keys().equals(fine1.keys())) {
            f.add("R vs G: EVENT/FINE keys (" + ev1.keys().size() + ") != BIG_STEP/FINE keys (" + fine1.keys().size()
                    + "); only in EVENT: " + minus(ev1.keys(), fine1.keys()).size() + ", only in BIG_STEP: "
                    + minus(fine1.keys(), ev1.keys()).size());
        }
        if (!fine1.keys().equals(off1.keys())) {
            f.add("R vs G: BIG_STEP/FINE keys (" + fine1.keys().size() + ") != BIG_STEP/OFF keys ("
                    + off1.keys().size() + ")");
        }
        Search e = ev1.s().search();
        Search g = fine1.s().search();
        if (e.completeTerminals() != g.completeTerminals() || e.blockedTerminals() != g.blockedTerminals()) {
            f.add("R vs G: terminal counts EVENT/FINE " + e.completeTerminals() + "/" + e.blockedTerminals()
                    + " != BIG_STEP/FINE " + g.completeTerminals() + "/" + g.blockedTerminals());
        }
        if (g.completeTerminals() + g.blockedTerminals() != fine1.keys().size()) {
            f.add("BIG_STEP/FINE: terminal counts " + g.completeTerminals() + "+" + g.blockedTerminals()
                    + " != distinct terminal keys " + fine1.keys().size());
        }
        Search o = off1.s().search();
        if ((o.blockedTerminals() > 0) != (r.blocked() > 0) || (o.completeTerminals() > 0) != (r.complete() > 0)) {
            f.add("BIG_STEP/OFF: terminal statuses " + o.completeTerminals() + "/" + o.blockedTerminals()
                    + " disagree with the graph classes expected");
        }

        // Consistency of every recorded graph, with its recorded guards.
        for (StateRun x : List.of(off1, ev1)) {
            StateTestSupport.recordedInconsistent(x).forEach(bad -> f.add(x.label() + ": inconsistent recorded graph: "
                    + bad));
        }
        // Consistency of every recorded graph, rebuilt from its canonical form.
        Set<GraphCanon> all = new HashSet<>(off1.complete());
        all.addAll(off1.blocked());
        all.addAll(ev1.complete());
        all.addAll(ev1.blocked());
        for (String bad : inconsistent(all, r.guards())) {
            f.add("inconsistent graph: " + bad);
        }

        // must.
        if (r.must()) {
            MustRun m = runMust(r.name() + " must", r.body().get());
            if (m.thrown() != null || !m.s().exhausted()) {
                f.add("must did not finish cleanly: " + m.describe());
            }
            if (!m.complete().equals(off1.complete())) {
                f.add("must vs GraphRecorder: complete sets differ: must " + m.complete().size() + ", state "
                        + off1.complete().size() + "; only in must " + minus(m.complete(), off1.complete())
                        + "; only in state " + minus(off1.complete(), m.complete()));
            }
            if (!m.blocked().equals(off1.blocked())) {
                f.add("must vs GraphRecorder: blocked sets differ: must " + m.blocked().size() + ", state "
                        + off1.blocked().size() + "; only in must " + minus(m.blocked(), off1.blocked())
                        + "; only in state " + minus(off1.blocked(), m.blocked()));
            }
        }

        System.out.println("ROW " + r.name() + " | OFF " + off1.numbers() + " | FINE " + fine1.numbers()
                + " | EVENT " + ev1.numbers() + " | failures " + f.size());
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(r.name() + ": " + f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ litmus rows

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_nsr3() throws Exception {
        row(new Row("NS+R N=3 p2p", () -> StateLitmus.nsr(3), 3, 0, true, 3, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_nnr3() throws Exception {
        row(new Row("NNR N=3 asyn", () -> StateLitmus.nnr(3), 1, 0, true, 1, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_nsrnSel3() throws Exception {
        row(new Row("NS+RN-SEL N=3 p2p", () -> StateLitmus.nsrnSel(3), 1, 0, true, 1, NSRN_SEL_GUARDS));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_ssr() throws Exception {
        row(new Row("S+S+R p2p", StateLitmus::ssr, 2, 0, true, 2, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_ssrMonitorSends() throws Exception {
        row(new Row("S+S+R monitor of sends p2p+cd", StateLitmus::ssrMonitorSends, 4, 0, false, -1, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_ssrMonitorAll() throws Exception {
        row(new Row("S+S+R monitor of sends and receives p2p+cd", StateLitmus::ssrMonitorAll, 6, 0, false, -1,
                Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_section13_p2p() throws Exception {
        row(new Row("Must 1.3 p2p", () -> StateLitmus.section13(CommunicationModel.P2P), 2, 0, true, 2, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_section13_cd() throws Exception {
        row(new Row("Must 1.3 cd", () -> StateLitmus.section13(CommunicationModel.CD), 1, 0, false, 1, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_srnb() throws Exception {
        row(new Row("S+R^nb asyn", StateLitmus::srnb, 2, 0, true, 2, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_example212() throws Exception {
        row(new Row("Example 2.12 p2p+cd", StateLitmus::example212, 2, 0, false, -1, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_mbox21() throws Exception {
        row(new Row("MBOX-2+1", StateLitmus::mbox21, 3, 0, false, 3, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_p2pMboxRelay() throws Exception {
        row(new Row("P2P->MBOX relay", StateLitmus::p2pMboxRelay, 2, 0, false, 2, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_mboxFirstRelay() throws Exception {
        row(new Row("MBOX-first relay", StateLitmus::mboxFirstRelay, 1, 0, false, 1, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_twoUnreadMbox() throws Exception {
        row(new Row("two unread mbox emissions", StateLitmus::twoUnreadMbox, 1, 0, false, 2, Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_nbThenRecv_asyn() throws Exception {
        row(new Row("nb then recv asyn", () -> StateLitmus.nbThenRecv(CommunicationModel.ASYN), 1, 1, true, 2,
                Guards.ANY));
    }

    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_nbThenRecv_p2p() throws Exception {
        row(new Row("nb then recv p2p", () -> StateLitmus.nbThenRecv(CommunicationModel.P2P), 1, 1, true, 2,
                Guards.ANY));
    }

    /** The one program here with a daemon, so that main's final request is exercised. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void litmus_daemonReader() throws Exception {
        row(new Row("daemon reader p2p", StateLitmus::daemonReader, 1, 0, true, 1, Guards.ANY));
    }

    // ------------------------------------------------------------------ GraphRecorder versus must, first

    /**
     * The graphs the strategy records equal {@code must}'s as canonical values, on S+S+R (complete runs
     * only) and on a program with one complete and one blocked graph. Every differing canon is printed.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void graphRecorder_equalsMust_ssr_and_blocked() throws Exception {
        List<String> f = new ArrayList<>();
        compareWithMust("S+S+R", StateLitmus::ssr, 2, 0, f);
        compareWithMust("nb then recv p2p", () -> StateLitmus.nbThenRecv(CommunicationModel.P2P), 1, 1, f);
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    static void compareWithMust(String name, Supplier<Runnable> body, int complete, int blocked, List<String> f)
            throws Exception {
        StateRun s = runState(name + " BIG_STEP/OFF", body.get(), options(Granularity.BIG_STEP, Store.OFF));
        MustRun m = runMust(name + " must", body.get());
        requireComplete(s, f);
        if (m.complete().size() != complete || m.blocked().size() != blocked) {
            f.add(name + ": must counts " + m.complete().size() + "/" + m.blocked().size() + ", expected "
                    + complete + "/" + blocked);
        }
        f.addAll(countFailures(s, complete, blocked));
        for (GraphCanon c : minus(m.complete(), s.complete())) {
            f.add(name + ": complete canon only in must: " + c);
        }
        for (GraphCanon c : minus(s.complete(), m.complete())) {
            f.add(name + ": complete canon only in state: " + c);
        }
        for (GraphCanon c : minus(m.blocked(), s.blocked())) {
            f.add(name + ": blocked canon only in must: " + c);
        }
        for (GraphCanon c : minus(s.blocked(), m.blocked())) {
            f.add(name + ": blocked canon only in state: " + c);
        }
        for (GraphCanon c : s.complete()) {
            System.out.println("  CANON complete " + name + ": " + c);
        }
        for (GraphCanon c : s.blocked()) {
            System.out.println("  CANON blocked " + name + ": " + c);
        }
    }

    // ------------------------------------------------------------------ must versus G on existing programs

    /**
     * Error-free p2p and asyn programs of the existing test suite in which only main creates processes:
     * equal complete and blocked graph sets under {@code must} and under the strategy (big steps, store
     * off), and every graph consistent: the recorded graphs ({@code terminalGraphs()}, with their receive
     * predicates) for every program, guarded ones included, and the graphs rebuilt from their canonical
     * forms for the programs without receive predicates (a canonical form drops the predicates).
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void existingPrograms_mustEqualsState() throws Exception {
        record P(String name, Supplier<MpProgram> program, boolean guarded) {}

        List<P> programs = List.of(
                new P("NSR(3)", () -> new NSR(3), false),
                new P("NNR(3)", () -> new NNR(3), false),
                new P("NSRNSel(3,true)", () -> new NSRNSel(3, true), true),
                new P("NSRNSel(3,false)", () -> new NSRNSel(3, false), false),
                new P("SSR(2,1,true)", () -> new SSR(2, 1, true), false),
                new P("SSR(2,2,true)", () -> new SSR(2, 2, true), false),
                new P("SSR(0,1,true)", () -> new SSR(0, 1, true), false),
                new P("SSR(1,1,true)", () -> new SSR(1, 1, true), false),
                new P("SSR(2,1,false)", () -> new SSR(2, 1, false), false),
                new P("SSRBR", SSRBR::new, false),
                new P("NondetK(2,true)", () -> new NondetK(2, true), false),
                new P("NondetK(3,false)", () -> new NondetK(3, false), false),
                new P("SRnb", SRnb::new, false),
                new P("MustSection13", MustSection13::new, false),
                new P("MustSection13SendsSwapped", MustSection13SendsSwapped::new, false),
                new P("BlockedAlone", BlockedAlone::new, false),
                new P("BlockedAfterOne", BlockedAfterOne::new, false),
                new P("AwaitAllNormal", AwaitAllNormal::new, false),
                new P("AwaitLate", AwaitLate::new, false),
                new P("MainRelay", MainRelay::new, false),
                new P("MainSendsBeforeJoin", MainSendsBeforeJoin::new, false),
                new P("MainSendsAfterJoin", MainSendsAfterJoin::new, false),
                new P("NondetSend", NondetSend::new, false),
                new P("SendsTid", SendsTid::new, false),
                new P("SpawnAfterJoin", SpawnAfterJoin::new, false),
                new P("SpawnBeforeJoin", SpawnBeforeJoin::new, false),
                new P("JoinChainSpawn", JoinChainSpawn::new, false),
                new P("MainRecvThenSpawn", MainRecvThenSpawn::new, false),
                new P("SpawnFirstThenMainRecv", SpawnFirstThenMainRecv::new, false),
                new P("R3Guard(true,false)", () -> new R3Guard(true, false), true),
                new P("R3Guard(false,false)", () -> new R3Guard(false, false), true));
        List<String> f = new ArrayList<>();
        for (P p : programs) {
            MpProgram a = p.program().get();
            MpProgram b = p.program().get();
            StateRun s = runState(p.name() + " BIG_STEP/OFF", a::run, options(Granularity.BIG_STEP, Store.OFF));
            MustRun m = runMust(p.name() + " must", b::run);
            List<String> g = new ArrayList<>();
            requireComplete(s, g);
            if (m.thrown() != null || !m.s().exhausted()) {
                g.add("must did not finish cleanly: " + m.describe());
            }
            if (!m.complete().equals(s.complete())) {
                g.add("complete sets differ: must " + m.complete().size() + ", state " + s.complete().size()
                        + "; only in must " + minus(m.complete(), s.complete()) + "; only in state "
                        + minus(s.complete(), m.complete()));
            }
            if (!m.blocked().equals(s.blocked())) {
                g.add("blocked sets differ: must " + m.blocked().size() + ", state " + s.blocked().size()
                        + "; only in must " + minus(m.blocked(), s.blocked()) + "; only in state "
                        + minus(s.blocked(), m.blocked()));
            }
            StateTestSupport.recordedInconsistent(s).forEach(x -> g.add("inconsistent recorded graph: " + x));
            if (!p.guarded()) {
                Set<GraphCanon> all = new HashSet<>(s.complete());
                all.addAll(s.blocked());
                inconsistent(all, Guards.ANY).forEach(x -> g.add("inconsistent graph: " + x));
            }
            System.out.println("PROGRAM " + p.name() + " must " + m.complete().size() + "/" + m.blocked().size()
                    + " state " + s.complete().size() + "/" + s.blocked().size() + " failures " + g.size());
            g.forEach(x -> f.add(p.name() + ": " + x));
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ two senders, one receiver

    /** One row of the two-senders example: numbers derived by hand. */
    record X1(String name, CommunicationModel m, int a, int b, Store store, long states, int keys, long iterations,
              long cuts) {}

    static List<String> x1Failures(StateRun r, X1 x) {
        List<String> f = new ArrayList<>();
        Search q = r.s().search();
        if (r.thrown() != null || q.status() != Search.Status.COMPLETE) {
            f.add(x.name() + ": " + r.describe());
        }
        if (q.states() != x.states() || q.terminalKeys().size() != x.keys() || q.iterations() != x.iterations()
                || q.cuts() != x.cuts()) {
            f.add(x.name() + ": states/keys/iterations/cuts " + q.states() + "/" + q.terminalKeys().size() + "/"
                    + q.iterations() + "/" + q.cuts() + ", expected " + x.states() + "/" + x.keys() + "/"
                    + x.iterations() + "/" + x.cuts());
        }
        return f;
    }

    /**
     * The two-senders example in four configurations (the last in both models), each with its identity;
     * graphs with the store off.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void x1_fourRows() throws Exception {
        List<X1> rows = List.of(
                new X1("p2p a!=b VALUE", CommunicationModel.P2P, 1, 2, Store.VALUE, 5, 2, 2, 0),
                new X1("p2p a=b VALUE", CommunicationModel.P2P, 1, 1, Store.VALUE, 4, 1, 2, 1),
                new X1("asyn a=b VALUE", CommunicationModel.ASYN, 1, 1, Store.VALUE, 3, 1, 2, 1),
                new X1("asyn a=b FINE", CommunicationModel.ASYN, 1, 1, Store.FINE, 5, 2, 2, 0),
                new X1("p2p a=b FINE", CommunicationModel.P2P, 1, 1, Store.FINE, 5, 2, 2, 0));
        List<String> f = new ArrayList<>();
        for (X1 x : rows) {
            StateRun r = runState("X1 " + x.name(), StateLitmus.x1(x.m(), x.a(), x.b()),
                    options(Granularity.BIG_STEP, x.store()));
            f.addAll(x1Failures(r, x));
            X1 wrong = new X1(x.name(), x.m(), x.a(), x.b(), x.store(), x.states() + 1, x.keys(), x.iterations(),
                    x.cuts());
            if (x1Failures(r, wrong).isEmpty()) {
                f.add("negative control: the X1 check accepted a wrong state count for " + x.name());
            }
        }
        for (X1 x : List.of(rows.get(0), rows.get(1), rows.get(2))) {
            StateRun r = runState("X1 graphs " + x.name(), StateLitmus.x1(x.m(), x.a(), x.b()),
                    options(Granularity.BIG_STEP, Store.OFF));
            requireComplete(r, f);
            f.addAll(countFailures(r, 2, 0));
            MustRun m = runMust("X1 must " + x.name(), StateLitmus.x1(x.m(), x.a(), x.b()));
            if (!m.complete().equals(r.complete()) || !m.blocked().isEmpty()) {
                f.add("X1 " + x.name() + ": must graphs " + m.complete().size() + "/" + m.blocked().size()
                        + " differ from the state's " + r.complete().size());
            }
        }
        StateRun ev = runState("X1 p2p a!=b EVENT/FINE", StateLitmus.x1(CommunicationModel.P2P, 1, 2),
                options(Granularity.EVENT, Store.FINE));
        requireComplete(ev, f);
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    // ------------------------------------------------------------------ drift

    /** Whether a run ended as a reported non-determinism (drift), as required of a program that does not repeat. */
    static List<String> driftFailures(StateRun r) {
        List<String> f = new ArrayList<>();
        Search.Status st = r.status();
        String text = (Objects.toString(r.s().errorMessage(), "") + " "
                + Objects.toString(r.s().search().driftMessage(), "")
                + " " + (r.thrown() == null ? "" : Objects.toString(r.thrown().getMessage(), ""))).toLowerCase();
        if (st != Search.Status.DRIFT && st != Search.Status.ERROR) {
            f.add(r.label() + ": status " + st + ", expected DRIFT (or ERROR naming the drift); " + r.describe());
        }
        if (!(text.contains("drift") || text.contains("determin") || text.contains("repeat"))) {
            f.add(r.label() + ": no message names the non-determinism: '" + firstLine(text.trim()) + "'");
        }
        return f;
    }

    /**
     * A program that changes its sends from one execution to the next (a static counter) ends as a
     * drift, in every mode, both for a changed value and for a changed event structure; a program that
     * repeats itself does not pass the same check.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void drift_staticCounter_isReported() throws Exception {
        List<String> f = new ArrayList<>();
        for (Granularity gr : Granularity.values()) {
            for (Store st : List.of(Store.OFF, Store.FINE, Store.VALUE)) {
                if (gr == Granularity.EVENT && st == Store.OFF) {
                    continue;
                }
                StateLitmus.resetDrift();
                f.addAll(driftFailures(runState("drift value " + gr + "/" + st, StateLitmus.driftingValue(),
                        options(gr, st))));
                StateLitmus.resetDrift();
                f.addAll(driftFailures(runState("drift structure " + gr + "/" + st, StateLitmus.driftingStructure(),
                        options(gr, st))));
            }
        }
        StateRun control = runState("no drift (X1)", StateLitmus.x1(CommunicationModel.P2P, 1, 2),
                options(Granularity.BIG_STEP, Store.OFF));
        if (driftFailures(control).isEmpty()) {
            f.add("negative control: the drift check accepted a program that repeats itself");
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }
}
