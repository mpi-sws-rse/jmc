package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.options;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Decision;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * A small chain replication: a client writes twice to the head, each write travels head, middle, tail,
 * the tail applies it and acknowledges it to the client; after both acknowledgements the client reads at
 * the tail and asserts it sees the second write. Correct when channels are FIFO (p2p); under asyn the
 * writes can overtake each other and the read sees the first: an assertion failure.
 */
class ChainReplicationTest {

    private static final long LONG = 840;

    /** A write of {@code v}. */
    public record Write(int v) implements MpMessage {}

    /** The tail's acknowledgement of a write of {@code v}. */
    public record Ack(int v) implements MpMessage {}

    /** A read request. */
    public record Read() implements MpMessage {}

    /** The tail's reply to a read. */
    public record Value(int v) implements MpMessage {}

    /**
     * The chain under one model: head (task 2), middle (3), tail (4), client (5).
     *
     * @param m the model of every message
     * @return main's body
     */
    static Runnable chain(CommunicationModel m) {
        return () -> {
            MpProcess.Pending ph = MpProcess.create("head");
            MpProcess.Pending pm = MpProcess.create("middle");
            MpProcess.Pending pt = MpProcess.create("tail");
            MpProcess.Pending pc = MpProcess.create("client");
            Tid head = ph.tid();
            Tid middle = pm.tid();
            Tid tail = pt.tid();
            Tid client = pc.tid();
            MpProcess.Handle hh = ph.start(() -> {
                for (int i = 0; i < 2; i++) {
                    Channel.send(m, middle, Channel.recv(m, Write.class));
                }
            });
            MpProcess.Handle hm = pm.start(() -> {
                for (int i = 0; i < 2; i++) {
                    Channel.send(m, tail, Channel.recv(m, Write.class));
                }
            });
            MpProcess.Handle ht = pt.start(() -> {
                int value = 0;
                for (int i = 0; i < 2; i++) {
                    Write w = Channel.recv(m, Write.class);
                    value = w.v();
                    Channel.send(m, client, new Ack(w.v()));
                }
                Channel.recv(m, Read.class);
                Channel.send(m, client, new Value(value));
            });
            MpProcess.Handle hc = pc.start(() -> {
                Channel.send(m, head, new Write(1));
                Channel.send(m, head, new Write(2));
                Channel.recv(m, Ack.class);
                Channel.recv(m, Ack.class);
                Channel.send(m, tail, new Read());
                int v = Channel.recv(m, Value.class).v();
                if (v != 2) {
                    throw new AssertionError("chain: read " + v + " after both writes were acknowledged");
                }
            });
            hh.await();
            hm.await();
            ht.await();
            hc.await();
        };
    }

    /** Under p2p: no error, the search complete, with and without a store and in both granularities. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void chain_p2p_noError() throws Exception {
        List<String> f = new ArrayList<>();
        for (StateStrategy.Options o : List.of(options(Granularity.BIG_STEP, Store.OFF),
                options(Granularity.BIG_STEP, Store.VALUE), options(Granularity.EVENT, Store.FINE))) {
            StateRun r = runState("chain p2p " + o.granularity() + "/" + o.store(), chain(CommunicationModel.P2P), o);
            System.out.println("CHAIN p2p " + o.granularity() + "/" + o.store() + ": " + r.numbers() + " ms="
                    + r.millis());
            if (r.status() != Search.Status.COMPLETE || r.thrown() != null) {
                f.add(r.describe());
            }
            if (r.s().completeGraphs().isEmpty() || !r.s().blockedGraphs().isEmpty()) {
                f.add(r.label() + ": expected complete graphs only, got " + r.numbers());
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * Under asyn: the error is found in every mode, its decision path is the same in two runs of a
     * mode, and replaying the path ({@code new StateStrategy(options, path)}) ends in the same error with
     * the same message and the same path, in one iteration.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void chain_asyn_errorFound() throws Exception {
        List<String> f = new ArrayList<>();
        for (StateStrategy.Options o : List.of(options(Granularity.BIG_STEP, Store.OFF),
                options(Granularity.BIG_STEP, Store.VALUE), options(Granularity.EVENT, Store.FINE))) {
            StateRun a = runState("chain asyn #1 " + o.granularity() + "/" + o.store(),
                    chain(CommunicationModel.ASYN), o);
            StateRun b = runState("chain asyn #2 " + o.granularity() + "/" + o.store(),
                    chain(CommunicationModel.ASYN), o);
            List<Decision> cex = a.s().counterexample();
            System.out.println("CHAIN asyn " + o.granularity() + "/" + o.store() + ": " + a.numbers() + " cex " + cex
                    + " error " + a.s().errorMessage());
            String msg = Objects.toString(a.s().errorMessage(), "") + " "
                    + (a.thrown() == null ? "" : Objects.toString(a.thrown().getMessage(), ""));
            if (a.status() != Search.Status.ERROR || !msg.contains("chain: read 1")) {
                f.add(a.label() + ": expected the chain's assertion; " + a.describe());
            }
            if (cex == null || cex.isEmpty()) {
                f.add(a.label() + ": no counterexample");
            } else if (!cex.equals(b.s().counterexample())) {
                f.add(a.label() + ": counterexamples of two runs differ: " + cex + " vs " + b.s().counterexample());
            }
            if (cex != null && o.granularity() == Granularity.BIG_STEP && !overtakes(cex)) {
                f.add(a.label() + ": the counterexample has no delivery of a second write before a first: " + cex);
            }
            if (cex != null) {
                StateRun r = StateTestSupport.runWith("chain asyn replay " + o.granularity() + "/" + o.store(),
                        new StateStrategy(o, cex), chain(CommunicationModel.ASYN), false);
                if (r.status() != Search.Status.ERROR || !Objects.equals(r.s().errorMessage(), a.s().errorMessage())
                        || !cex.equals(r.s().counterexample()) || r.s().search().iterations() != 1) {
                    f.add(r.label() + ": the replay did not give the same error and path in one iteration; "
                            + r.describe() + " path " + r.s().counterexample());
                }
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /**
     * Whether a big-step path delivers, at the head (task 2), the middle (3) or the tail (4), the second message
     * of its sender (send index 1) before the first (index 0): the overtaking the failure needs.
     */
    static boolean overtakes(List<Decision> cex) {
        for (long t : List.of(2L, 3L, 4L)) {
            for (Decision d : cex) {
                if (d.task() == t && d.kind() == Decision.Kind.DELIVER) {
                    if (d.b() == 1) {
                        return true;
                    }
                    break;
                }
            }
        }
        return false;
    }
}
