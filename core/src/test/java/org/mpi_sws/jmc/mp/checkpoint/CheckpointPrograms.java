package org.mpi_sws.jmc.mp.checkpoint;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.fixtures.export.J1Fixture.V;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import java.util.stream.IntStream;

/**
 * Programs of the checkpoint tests, each with a hook {@link Ck} at every position: at the start and the end of every
 * body, between any two events, at the top of every loop. With {@link #off()} the hook does nothing and the program is
 * the plain one; with {@link #on()} it declares every state of {@link #fixedStates()} and one naming the caller.
 * No static mutable state.
 */
final class CheckpointPrograms {

    private static final CommunicationModel P2P = CommunicationModel.P2P;

    private CheckpointPrograms() {}

    /** The code at one checkpoint position. */
    interface Ck {
        void at();
    }

    /** A program: its roles in spawn order ({@code null}: not exported) and its body, given the hook. */
    record Program(String name, List<String> roles, Body body) {}

    /** A program body, given the hook. */
    interface Body {
        void run(Ck ck);
    }

    /** An ordinary declared state. */
    record Phase(String name, int round, List<Integer> seen) {}

    /** A declared state that names a process. */
    record Peer(Tid self, int round) {}

    /** A state none of whose {@code Object} methods can be used: any use by JMC is an error in this commit. */
    static final class Hostile {
        @Override
        public boolean equals(Object o) {
            throw new IllegalStateException("equals of a declared state was called");
        }

        @Override
        public int hashCode() {
            throw new IllegalStateException("hashCode of a declared state was called");
        }

        @Override
        public String toString() {
            throw new IllegalStateException("toString of a declared state was called");
        }
    }

    /** {@code null}, a record, a state with a {@code Tid}, a hostile one, a huge one (200,000 elements). */
    static List<Object> fixedStates() {
        return Arrays.asList(null, new Phase("p", 1, List.of(1, 2)), new Peer(Tid.of(2L, "r"), 0), new Hostile(),
                IntStream.range(0, 200_000).boxed().toList());
    }

    static Ck off() {
        return () -> { };
    }

    /** Declares every fixed state, then one naming the calling process. For use inside a run, not in a guard. */
    static Ck on() {
        List<Object> states = fixedStates();
        return () -> {
            states.forEach(MpProcess::checkpoint);
            MpProcess.checkpoint(new Peer(MpProcess.self(), 1));
        };
    }

    private static MpProcess.Handle spawn(String role, Ck ck, Runnable body) {
        ck.at();
        MpProcess.Handle h = MpProcess.spawn(role, () -> {
            ck.at();
            body.run();
            ck.at();
        });
        ck.at();
        return h;
    }

    private static void awaitAll(Ck ck, List<MpProcess.Handle> hs) {
        for (MpProcess.Handle h : hs) {
            ck.at();
            h.await();
        }
        ck.at();
    }

    /** NS+R, the program of {@code fixtures/counts/NSR}: r receives once (with {@code guard}), s_i sends i; p2p. */
    static Program nsr(int n, Predicate<MpMessage> guard) {
        List<String> roles = new ArrayList<>(List.of("r"));
        IntStream.rangeClosed(1, n).forEach(i -> roles.add("s" + i));
        return new Program("nsr", roles, ck -> {
            List<MpProcess.Handle> hs = new ArrayList<>();
            hs.add(spawn("r", ck, () -> Channel.recv(P2P, guard)));
            Tid r = hs.get(0).tid();
            for (int i = 1; i <= n; i++) {
                int v = i;
                hs.add(spawn("s" + i, ck, () -> Channel.send(P2P, r, new V(v))));
            }
            awaitAll(ck, hs);
        });
    }

    /** NS+RN, the program of {@code fixtures/counts/NSRNVariant}, receiver first: r receives n times in a loop. */
    static Program nsrn(int n, CommunicationModel model) {
        List<String> roles = new ArrayList<>(List.of("r"));
        IntStream.rangeClosed(1, n).forEach(i -> roles.add("s" + i));
        return new Program("nsrn-" + model, roles, ck -> {
            List<MpProcess.Handle> hs = new ArrayList<>();
            hs.add(spawn("r", ck, () -> {
                for (int k = 0; k < n; k++) {
                    ck.at();
                    Channel.recv(model);
                }
            }));
            Tid r = hs.get(0).tid();
            for (int i = 1; i <= n; i++) {
                int v = i;
                hs.add(spawn("s" + i, ck, () -> Channel.send(model, r, new V(v))));
            }
            awaitAll(ck, hs);
        });
    }

    /** One sender sends 1 then 2, the receiver receives twice. */
    static Program twoFromOne(CommunicationModel model) {
        return new Program("two-from-one-" + model, List.of("r", "s"), ck -> {
            List<MpProcess.Handle> hs = new ArrayList<>();
            hs.add(spawn("r", ck, () -> {
                for (int k = 0; k < 2; k++) {
                    ck.at();
                    Channel.recv(model);
                }
            }));
            Tid r = hs.get(0).tid();
            hs.add(spawn("s", ck, () -> {
                Channel.send(model, r, new V(1));
                ck.at();
                Channel.send(model, r, new V(2));
            }));
            awaitAll(ck, hs);
        });
    }

    /** Must Ex. 4.3, the program of {@code fixtures/counts/SSRBR}; its search needs a backward revisit. */
    static Program ssrbr() {
        return new Program("ssrbr", List.of("t1", "t2", "t3", "t4", "t5"), ck -> {
            Tid t1 = Tid.of(2);
            Tid t4 = Tid.of(5);
            List<MpProcess.Handle> hs = new ArrayList<>();
            hs.add(spawn("t1", ck, () -> {
                Channel.send(P2P, MpProcess.self(), new V(0));
                ck.at();
                Channel.recv(P2P);
            }));
            hs.add(spawn("t2", ck, () -> Channel.send(P2P, t4, new V(1))));
            hs.add(spawn("t3", ck, () -> Channel.send(P2P, t4, new V(2))));
            hs.add(spawn("t4", ck, () -> Channel.recv(P2P)));
            hs.add(spawn("t5", ck, () -> Channel.send(P2P, t1, new V(42))));
            awaitAll(ck, hs);
        });
    }

    /** The program of {@code fixtures/counts/NondetK(3, true)}. */
    static Program nondet() {
        return new Program("nondet", List.of("r", "s1", "s2"), ck -> {
            List<MpProcess.Handle> hs = new ArrayList<>();
            hs.add(spawn("r", ck, () -> Channel.recv(P2P)));
            Tid r = hs.get(0).tid();
            hs.add(spawn("s1", ck, () -> {
                int x = Nondet.choose(List.of(1, 2, 3));
                ck.at();
                Channel.send(P2P, r, new V(x));
            }));
            hs.add(spawn("s2", ck, () -> Channel.send(P2P, r, new V(9))));
            awaitAll(ck, hs);
        });
    }

    /** The program of {@code fixtures/export/BlockedAlone}: one receive, no send. */
    static Program blockedAlone() {
        return new Program("blocked-alone", null,
                ck -> awaitAll(ck, List.of(spawn("r", ck, () -> Channel.recv(P2P)))));
    }

    /** The program of {@code fixtures/export/BlockedAfterOne}: two receives, one send. */
    static Program blockedAfterOne() {
        return new Program("blocked-after-one", null, ck -> {
            MpProcess.Handle r = spawn("r", ck, () -> {
                Channel.recv(P2P);
                ck.at();
                Channel.recv(P2P);
            });
            MpProcess.Handle s = spawn("s", ck, () -> Channel.send(P2P, r.tid(), new V(1)));
            awaitAll(ck, List.of(s, r));
        });
    }

    /** Main itself receives, in a loop, the messages of two senders. */
    static Program mainLoop() {
        return new Program("main-loop", null, ck -> {
            Tid main = MpProcess.self();
            List<MpProcess.Handle> hs = new ArrayList<>();
            for (int i = 1; i <= 2; i++) {
                int v = i;
                hs.add(spawn("s" + i, ck, () -> Channel.send(P2P, main, new V(v))));
            }
            for (int i = 0; i < 2; i++) {
                ck.at();
                Channel.recv(P2P);
            }
            awaitAll(ck, hs);
        });
    }

    /** A process created and started later, with checkpoints in between, two senders to it, and a daemon. */
    static Program createdAndDaemon() {
        return new Program("created-and-daemon", null, ck -> MpProcess.runMain(() -> {
            ck.at();
            MpProcess.Pending r = MpProcess.create("r");
            ck.at();
            List<MpProcess.Handle> hs = new ArrayList<>();
            for (int i = 1; i <= 2; i++) {
                int v = i;
                hs.add(spawn("s" + i, ck, () -> Channel.send(P2P, r.tid(), new V(v))));
            }
            hs.add(r.start(() -> {
                ck.at();
                Channel.recv(P2P);
                ck.at();
            }));
            ck.at();
            MpProcess.Handle d = MpProcess.spawnDaemon(() -> {
                ck.at();
                Channel.recv(P2P);
                ck.at();
            });
            ck.at();
            Channel.send(P2P, d.tid(), new V(7));
            awaitAll(ck, hs);
        }));
    }

    /** NS+R with n = 2 whose receiver fails when it reads 2. */
    static Program failsOnTwo() {
        return new Program("fails-on-two", null, ck -> {
            List<MpProcess.Handle> hs = new ArrayList<>();
            hs.add(spawn("r", ck, () -> {
                MpMessage m = Channel.recv(P2P);
                ck.at();
                if (m.equals(new V(2))) {
                    throw new AssertionError("r read 2");
                }
            }));
            Tid r = hs.get(0).tid();
            hs.add(spawn("s1", ck, () -> Channel.send(P2P, r, new V(1))));
            hs.add(spawn("s2", ck, () -> Channel.send(P2P, r, new V(2))));
            awaitAll(ck, hs);
        });
    }
}
