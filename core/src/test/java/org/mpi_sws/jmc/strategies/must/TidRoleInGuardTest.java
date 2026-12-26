package org.mpi_sws.jmc.strategies.must;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * A guard that reads the role of a {@link Tid} in the message. The strategy tests a guard on a copy of the message
 * in which the ids are renumbered; the copy must have the roles of the message.
 */
class TidRoleInGuardTest {

    private static final List<CommunicationModel> MODELS =
            List.of(CommunicationModel.P2P, CommunicationModel.ASYN, CommunicationModel.CD);

    private record One(Tid who) implements MpMessage {}

    private record Nested(One one) implements MpMessage {}

    private record Listed(List<Tid> who) implements MpMessage {}

    private record InSet(Set<Tid> who) implements MpMessage {}

    private record Maybe(Optional<Tid> who) implements MpMessage {}

    private static JmcModelCheckerReport check(String strategy, Runnable program) throws JmcCheckerException {
        return new JmcModelChecker(new JmcCheckerConfiguration.Builder().strategyType(strategy)
                .numIterations(strategy.equals("must") ? 0 : 20).timeout(Duration.ofSeconds(60)).seed(1L)
                .reportPath("build/test-results/tid-role").build())
                .check(new JmcFunctionalTestTarget("tid-role", program::run));
    }

    /**
     * The process "worker" sends one message to a receiver, which fails if its guard accepts it. The send waits for
     * nothing, so the program fails in every execution if the guard accepts, and in none otherwise.
     */
    private static Runnable oneMessage(CommunicationModel m, Function<Tid, MpMessage> message,
            Predicate<MpMessage> guard) {
        return () -> {
            MpProcess.Pending worker = MpProcess.create("worker");
            MpProcess.Handle receiver = MpProcess.spawn("receiver", () -> {
                Channel.recv(m, guard);
                throw new AssertionError("received");
            });
            worker.start(() -> Channel.send(m, receiver.tid(), message.apply(worker.tid()))).await();
            receiver.await();
        };
    }

    private static void accepted(Function<Tid, MpMessage> message, Predicate<MpMessage> guard) {
        for (CommunicationModel m : MODELS) {
            for (String strategy : List.of("must", "mp-random")) {
                JmcCheckerException e = assertThrows(JmcCheckerException.class,
                        () -> check(strategy, oneMessage(m, message, guard)), strategy + " " + m);
                assertTrue(String.valueOf(e.getMessage()).contains("received"), strategy + " " + m + ": " + e);
            }
        }
    }

    private static void rejected(Function<Tid, MpMessage> message, Predicate<MpMessage> guard) throws Exception {
        for (CommunicationModel m : MODELS) {
            for (String strategy : List.of("must", "mp-random")) {
                JmcModelCheckerReport r = check(strategy, oneMessage(m, message, guard));
                assertEquals(r.getTotalIterations(), r.getBlockedIterations(), strategy + " " + m);
            }
        }
    }

    @Test
    void roleOfTheProcess() throws Exception {
        accepted(One::new, x -> ((One) x).who().role().equals("worker"));
        rejected(One::new, x -> ((One) x).who().role().isEmpty());
    }

    /** The role belongs to the value, not to the process. */
    @Test
    void roleSetByTheProgram() throws Exception {
        accepted(t -> new One(t.withRole("leader")), x -> ((One) x).who().role().equals("leader"));
        accepted(t -> new One(Tid.of(t.raw())), x -> ((One) x).who().role().isEmpty());
        rejected(t -> new One(Tid.of(t.raw())), x -> ((One) x).who().role().equals("worker"));
    }

    @Test
    void roleInsideAContainer() {
        accepted(t -> new Nested(new One(t)), x -> ((Nested) x).one().who().role().equals("worker"));
        accepted(t -> new Listed(List.of(t)), x -> ((Listed) x).who().get(0).role().equals("worker"));
        accepted(t -> new InSet(Set.of(t)), x -> ((InSet) x).who().iterator().next().role().equals("worker"));
        accepted(t -> new Maybe(Optional.of(t)), x -> ((Maybe) x).who().get().role().equals("worker"));
    }

    @Test
    void roleInTheTextOfTheMessage() {
        accepted(One::new, x -> x.toString().contains(":worker)"));
    }

    /**
     * Three senders, two of them with the role that the guard wants. The receive reads each of these two in some
     * execution and never the third.
     */
    @Test
    void everySenderWithTheRoleIsRead() throws Exception {
        for (CommunicationModel m : MODELS) {
            for (String strategy : List.of("must", "mp-random")) {
                Set<String> read = new TreeSet<>();
                JmcModelCheckerReport r = check(strategy, () -> {
                    MpProcess.Pending receiver = MpProcess.create("receiver");
                    MpProcess.Handle a = sender(m, "good", receiver.tid());
                    MpProcess.Handle b = sender(m, "bad", receiver.tid());
                    MpProcess.Handle c = sender(m, "good", receiver.tid());
                    MpProcess.Handle h = receiver.start(() -> {
                        One got = (One) Channel.recv(m, x -> ((One) x).who().role().equals("good"));
                        read.add(got.who().equals(a.tid()) ? "a" : got.who().equals(c.tid()) ? "c" : "b");
                    });
                    a.await();
                    b.await();
                    c.await();
                    h.await();
                });
                assertEquals(Set.of("a", "c"), read, strategy + " " + m);
                assertEquals(0, r.getBlockedIterations(), strategy + " " + m);
                if (strategy.equals("must")) {
                    assertEquals(2, r.getTotalIterations(), m.toString());
                }
            }
        }
    }

    private static MpProcess.Handle sender(CommunicationModel m, String role, Tid to) {
        MpProcess.Pending p = MpProcess.create(role);
        return p.start(() -> Channel.send(m, to, new One(p.tid())));
    }
}
