package org.mpi_sws.jmc.strategies.state;

import static org.mpi_sws.jmc.mp.events.Annotation.DEFAULT;
import static org.mpi_sws.jmc.mp.events.Annotation.INVISIBLE;
import static org.mpi_sws.jmc.mp.events.Annotation.VISIBLE;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.MODES;
import static org.mpi_sws.jmc.strategies.state.StateReviewTest.report;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.minus;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.recordedInconsistent;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runMust;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Visibility;
import org.mpi_sws.jmc.mp.events.Annotation;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.MustRun;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * The visibility a program gives a send or a receive, under the explicit-state strategy: it is written on the
 * event of the recorded graph, and it is no part of a state.
 *
 * <p>Every program is built twice from one text: annotated, and with the plain operations. In each program main
 * creates the receiver r first (task 2), then the senders s1 (task 3) and s2 (task 4); a task's id is its position
 * among the creations, main being 1.
 *
 * <p><b>If the strategy dropped the annotation</b> every recorded label would be {@code DEFAULT}. Two checks then
 * fail on every annotated program: the comparison of the labels with the program's annotations
 * ({@link #labelFailures}, message "carry the annotations"), and, where {@code must} runs, the equality of the
 * graph sets ("graphs differ"), because {@code must} keeps the annotation and it is part of a label's equality.
 * The state counts would not change.
 */
class StateVisibilityTest {

    private static final long R = 2;
    private static final long S1 = 3;
    private static final long S2 = 4;

    /**
     * A program whose executions are all complete.
     *
     * @param name its name
     * @param body main's body, annotated ({@code true}) or plain
     * @param annotations the annotated form's annotations: per task, those of its events in program order
     * @param graphs its execution graphs, which is also its number of terminal states
     * @param paths its terminal executions with big steps and no store
     */
    record Annotated(String name, Function<Boolean, Runnable> body, Map<Long, List<Annotation>> annotations,
                     int graphs, int paths) {}

    // ------------------------------------------------------------------ operations with a given annotation

    private static Visibility visibility(Annotation a) {
        return a == VISIBLE ? Visibility.VISIBLE : Visibility.INVISIBLE;
    }

    /** A send; {@code DEFAULT} is the plain operation. */
    static void send(CommunicationModel m, Annotation a, Tid dst, int v) {
        if (a == DEFAULT) {
            Channel.send(m, dst, new Msg(v));
        } else {
            Channel.send(m, visibility(a), dst, new Msg(v));
        }
    }

    /** A blocking receive; {@code DEFAULT} is the plain operation. */
    static void recv(CommunicationModel m, Annotation a) {
        if (a == DEFAULT) {
            Channel.recv(m);
        } else {
            Channel.recv(m, visibility(a));
        }
    }

    /** A non-blocking receive; {@code DEFAULT} is the plain operation. */
    static void tryRecv(CommunicationModel m, Annotation a) {
        if (a == DEFAULT) {
            Channel.tryRecv(m);
        } else {
            Channel.tryRecv(m, visibility(a));
        }
    }

    // ------------------------------------------------------------------ programs

    /**
     * s1 sends 1 (invisible) and 2 (plain) to r, s2 sends 3 (visible); r receives three times: invisible, visible,
     * plain. Under {@code p2p} and under {@code cd} s1's messages are read in order and s2's anywhere: C(3, 1) = 3
     * orders, 3 complete graphs. The sends are no decisions of the big steps: 3 paths.
     */
    static Annotated blocking(CommunicationModel m) {
        return new Annotated("three sends, three receives " + m, annotated -> () -> {
            MpProcess.Handle r = MpProcess.spawn("r", () -> {
                recv(m, annotated ? INVISIBLE : DEFAULT);
                recv(m, annotated ? VISIBLE : DEFAULT);
                recv(m, DEFAULT);
            });
            MpProcess.Handle s1 = MpProcess.spawn("s1", () -> {
                send(m, annotated ? INVISIBLE : DEFAULT, r.tid(), 1);
                send(m, DEFAULT, r.tid(), 2);
            });
            MpProcess.Handle s2 = MpProcess.spawn("s2",
                    () -> send(m, annotated ? VISIBLE : DEFAULT, r.tid(), 3));
            r.await();
            s1.await();
            s2.await();
        }, Map.of(R, List.of(INVISIBLE, VISIBLE, DEFAULT), S1, List.of(INVISIBLE, DEFAULT), S2, List.of(VISIBLE)),
                3, 3);
    }

    /**
     * s1 sends 1 (invisible) to r; r makes two non-blocking receives, invisible and visible. The message is read by
     * the first (the second then reads nothing), by the second, or by neither: 3 complete graphs, 3 paths. Each
     * receive reads nothing in two of them, so both annotations are on a receive that read nothing.
     */
    static Annotated bottom() {
        CommunicationModel m = CommunicationModel.P2P;
        return new Annotated("one send, two non-blocking receives", annotated -> () -> {
            MpProcess.Handle r = MpProcess.spawn("r", () -> {
                tryRecv(m, annotated ? INVISIBLE : DEFAULT);
                tryRecv(m, annotated ? VISIBLE : DEFAULT);
            });
            MpProcess.Handle s1 = MpProcess.spawn("s1",
                    () -> send(m, annotated ? INVISIBLE : DEFAULT, r.tid(), 1));
            r.await();
            s1.await();
        }, Map.of(R, List.of(INVISIBLE, VISIBLE), S1, List.of(INVISIBLE)), 3, 3);
    }

    /**
     * s1 (invisible) and s2 (visible) each send r one {@code mbox} message; r receives twice: visible, invisible.
     * r reads in emission order: 2 complete graphs. An {@code mbox} emission is a decision of the big steps. After
     * the first emission (2 choices) r's first receive comes before or after the second emission (2 choices), and
     * r's second receive last: 4 paths.
     */
    static Annotated mbox() {
        CommunicationModel m = CommunicationModel.MBOX;
        return new Annotated("two mbox sends, two receives", annotated -> () -> {
            MpProcess.Handle r = MpProcess.spawn("r", () -> {
                recv(m, annotated ? VISIBLE : DEFAULT);
                recv(m, annotated ? INVISIBLE : DEFAULT);
            });
            MpProcess.Handle s1 = MpProcess.spawn("s1",
                    () -> send(m, annotated ? INVISIBLE : DEFAULT, r.tid(), 1));
            MpProcess.Handle s2 = MpProcess.spawn("s2",
                    () -> send(m, annotated ? VISIBLE : DEFAULT, r.tid(), 2));
            r.await();
            s1.await();
            s2.await();
        }, Map.of(R, List.of(VISIBLE, INVISIBLE), S1, List.of(INVISIBLE), S2, List.of(VISIBLE)), 2, 4);
    }

    // ------------------------------------------------------------------ checks

    /** The annotations of a graph's events, per task in program order; a label that has none fails the caller. */
    static Map<Long, List<Annotation>> annotationsOf(ExecutionGraph g) {
        Map<Long, List<Annotation>> out = new java.util.TreeMap<>();
        for (Map.Entry<Long, List<GraphEvent>> e : g.threads().entrySet()) {
            List<Annotation> as = new ArrayList<>();
            for (GraphEvent ev : e.getValue()) {
                if (ev.label() instanceof MpLabel.Send s) {
                    as.add(s.annotation());
                } else if (ev.label() instanceof MpLabel.Recv r) {
                    as.add(r.annotation());
                } else {
                    throw new AssertionError("unexpected event " + ev + " in a graph of sends and receives");
                }
            }
            if (!as.isEmpty()) {
                out.put(e.getKey(), as);
            }
        }
        return out;
    }

    /** Every recorded graph's labels must carry exactly the annotations {@code expected}. */
    static List<String> labelFailures(StateRun r, Map<Long, List<Annotation>> expected) {
        List<String> f = new ArrayList<>();
        for (ExecutionGraph g : r.s().terminalGraphs()) {
            Map<Long, List<Annotation>> got = annotationsOf(g);
            if (!got.equals(expected)) {
                f.add(r.label() + ": the recorded labels do not carry the annotations the program gave: " + got
                        + ", expected " + expected);
            }
        }
        return f;
    }

    /** Exhausted without an error, with the derived numbers of graphs, terminal states and executions. */
    static void counts(Annotated p, StateRun r, Options o, List<String> f) {
        Search q = r.s().search();
        long ends = o.store() == Store.OFF ? p.paths() : p.graphs();
        if (r.thrown() != null || r.status() != Search.Status.COMPLETE) {
            f.add("not exhausted without an error: " + r.describe());
        }
        if (r.complete().size() != p.graphs() || !r.blocked().isEmpty() || r.keys().size() != p.graphs()
                || q.completeTerminals() != ends || q.blockedTerminals() != 0) {
            f.add("derived " + p.graphs() + " complete graphs and terminal states, " + ends
                    + " terminal executions, none blocked; " + r.describe());
        }
        recordedInconsistent(r).forEach(x -> f.add(r.label() + ": inconsistent recorded graph: " + x));
    }

    /**
     * In the four modes: the derived counts for both forms, the labels of both (all {@code DEFAULT} for the plain
     * form), and the same states: equal numbers and equal terminal keys.
     */
    static void labelsAndStates(Annotated p, List<String> f) throws Exception {
        Map<Long, List<Annotation>> plainLabels = new java.util.TreeMap<>();
        p.annotations().forEach((t, as) -> plainLabels.put(t, as.stream().map(a -> DEFAULT).toList()));
        for (Options o : MODES) {
            String mode = " " + o.granularity() + "/" + o.store();
            StateRun a = runState(p.name() + ", annotated" + mode, p.body().apply(true), o);
            StateRun b = runState(p.name() + ", plain" + mode, p.body().apply(false), o);
            System.out.println("VISIBILITY " + a.describe());
            System.out.println("VISIBILITY " + b.describe());
            counts(p, a, o, f);
            counts(p, b, o, f);
            f.addAll(labelFailures(a, p.annotations()));
            f.addAll(labelFailures(b, plainLabels));
            if (!a.numbers().equals(b.numbers())) {
                f.add(a.label() + ": the annotations change the numbers: " + a.numbers() + ", plain " + b.numbers());
            }
            if (!a.keys().equals(b.keys())) {
                f.add(a.label() + ": the annotations change the terminal states");
            }
        }
    }

    /** The annotated form's graphs, with big steps and no store, are {@code must}'s. */
    static void sameAsMust(Annotated p, List<String> f) throws Exception {
        StateRun s = runState(p.name() + ", annotated, for must", p.body().apply(true),
                options(Granularity.BIG_STEP, Store.OFF));
        MustRun m = runMust(p.name() + ", annotated, must", p.body().apply(true));
        System.out.println("VISIBILITY " + m.describe());
        if (m.thrown() != null || !m.s().exhausted() || m.complete().size() != p.graphs()
                || !m.blocked().isEmpty()) {
            f.add("must: derived " + p.graphs() + " complete graphs, none blocked; " + m.describe());
        }
        if (!m.complete().equals(s.complete()) || !m.blocked().equals(s.blocked())) {
            f.add(p.name() + ": graphs differ: only in must " + minus(m.complete(), s.complete())
                    + minus(m.blocked(), s.blocked()) + "; only in state " + minus(s.complete(), m.complete())
                    + minus(s.blocked(), m.blocked()));
        }
    }

    // ------------------------------------------------------------------ tests

    /**
     * Blocking receives, {@code p2p} and {@code cd} (whose first event restarts the search with clocks): 3 graphs,
     * 3 paths, the labels as given, the states of the plain program; see {@link #blocking}.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void blockingReceives_labelsKept_statesUnchanged() throws Exception {
        List<String> f = new ArrayList<>();
        labelsAndStates(blocking(CommunicationModel.P2P), f);
        labelsAndStates(blocking(CommunicationModel.CD), f);
        report(f);
    }

    /** Receives that read nothing: 3 graphs, 3 paths, the labels as given; see {@link #bottom}. */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void nonBlockingReceives_labelsKept_statesUnchanged() throws Exception {
        List<String> f = new ArrayList<>();
        labelsAndStates(bottom(), f);
        report(f);
    }

    /**
     * {@code mbox} sends, deferred by the big steps and emitted at once when every step is a decision: 2 graphs,
     * 4 paths, the labels as given in both; see {@link #mbox}. {@code must} refuses {@code mbox}, so there is no
     * comparison with it.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void mboxSends_labelsKept_statesUnchanged() throws Exception {
        List<String> f = new ArrayList<>();
        labelsAndStates(mbox(), f);
        report(f);
    }

    /**
     * The graph sets of the annotated programs equal {@code must}'s: 3 graphs each. {@code must} runs here without
     * declared roles, where it accepts {@code VISIBLE} on any process, so both annotations are compared.
     */
    @Test
    @Timeout(value = 300, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void annotatedGraphs_equalMust() throws Exception {
        List<String> f = new ArrayList<>();
        sameAsMust(blocking(CommunicationModel.P2P), f);
        sameAsMust(blocking(CommunicationModel.CD), f);
        sameAsMust(bottom(), f);
        report(f);
    }
}
