package org.mpi_sws.jmc.strategies.state.programs;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.Monitors;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.function.BiFunction;

/**
 * Thread-style litmus programs over the message-passing API, for the explicit-state strategy's tests. In
 * every program main creates all processes first (so that each body can address the others), then starts
 * them in creation order, then awaits them in creation order, all but the daemon of {@link #daemonReader()},
 * which is never awaited; no process creates or awaits another. With main as task 1, the process created
 * {@code i}-th (from 0) is task {@code i + 2} in every execution.
 *
 * <p>The methods that return a {@code Runnable} return main's body; run it with {@code MpProcess.runMain}.
 */
public final class StateLitmus {

    /** Not instantiated: the class only holds programs. */
    private StateLitmus() {}

    /**
     * The message every program sends.
     *
     * @param v its value
     */
    public record Msg(int v) implements MpMessage {}

    /** Accepts every message. */
    private static boolean any(MpMessage m) {
        return true;
    }

    /**
     * Creates {@code roles.length} processes, starts each with {@code body.apply(i, tids)}, and awaits
     * them all, in creation order.
     *
     * @param roles the roles, in creation order
     * @param body the body of process {@code i}, given every process's id
     */
    public static void threads(String[] roles, BiFunction<Integer, Tid[], Runnable> body) {
        int n = roles.length;
        MpProcess.Pending[] p = new MpProcess.Pending[n];
        Tid[] t = new Tid[n];
        for (int i = 0; i < n; i++) {
            p[i] = MpProcess.create(roles[i]);
            t[i] = p[i].tid();
        }
        MpProcess.Handle[] h = new MpProcess.Handle[n];
        for (int i = 0; i < n; i++) {
            h[i] = p[i].start(body.apply(i, t));
        }
        for (int i = 0; i < n; i++) {
            h[i].await();
        }
    }

    /**
     * The given role names as an array.
     *
     * @param r the roles, in creation order
     * @return the array
     */
    private static String[] roles(String... r) {
        return r;
    }

    /**
     * NS+R: {@code n} senders each send their index to R under p2p; R receives once.
     * R is process 0, sender {@code i} is process {@code i}.
     *
     * @param n the number of senders
     * @return main's body
     */
    public static Runnable nsr(int n) {
        return () -> {
            String[] r = new String[n + 1];
            r[0] = "r";
            for (int i = 1; i <= n; i++) {
                r[i] = "s" + i;
            }
            threads(r, (i, t) -> i == 0
                    ? () -> Channel.recv(CommunicationModel.P2P)
                    : () -> Channel.send(CommunicationModel.P2P, t[0], new Msg(i)));
        };
    }

    /**
     * NNR: {@code n} processes each make one non-blocking receive under asyn; nothing is sent.
     *
     * @param n the number of processes
     * @return main's body
     */
    public static Runnable nnr(int n) {
        return () -> {
            String[] r = new String[n];
            for (int i = 0; i < n; i++) {
                r[i] = "r" + i;
            }
            threads(r, (i, t) -> () -> Channel.tryRecv(CommunicationModel.ASYN));
        };
    }

    /**
     * NS+RN-SEL: sender {@code i} (process {@code i}) sends {@code i} to R (process 0) under p2p; R
     * receives {@code n} times, the {@code k}-th receive (from 1) accepting only {@code k}.
     *
     * @param n the number of senders
     * @return main's body
     */
    public static Runnable nsrnSel(int n) {
        return () -> {
            String[] r = new String[n + 1];
            r[0] = "r";
            for (int i = 1; i <= n; i++) {
                r[i] = "s" + i;
            }
            threads(r, (i, t) -> i == 0
                    ? () -> {
                        for (int k = 1; k <= n; k++) {
                            int want = k;
                            Channel.recv(CommunicationModel.P2P, m -> m instanceof Msg x && x.v() == want);
                        }
                    }
                    : () -> Channel.send(CommunicationModel.P2P, t[0], new Msg(i)));
        };
    }

    /**
     * S+S+R: two senders (processes 1, 2) send 1 and 2 to R (process 0) under p2p; R receives twice.
     *
     * @return main's body
     */
    public static Runnable ssr() {
        return () -> threads(roles("r", "s1", "s2"), (i, t) -> i == 0
                ? () -> {
                    Channel.recv(CommunicationModel.P2P);
                    Channel.recv(CommunicationModel.P2P);
                }
                : () -> Channel.send(CommunicationModel.P2P, t[0], new Msg(i)));
    }

    /**
     * S+S+R with a monitor of the sends: each sender notifies the monitor (process 3, under cd) before
     * its p2p send to R; R receives twice without notifying; the monitor receives twice under cd.
     *
     * @return main's body
     */
    public static Runnable ssrMonitorSends() {
        return () -> threads(roles("r", "s1", "s2", "mon"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.recv(CommunicationModel.P2P);
            };
            case 3 -> () -> {
                Channel.recv(CommunicationModel.CD);
                Channel.recv(CommunicationModel.CD);
            };
            default -> () -> Monitors.sendNotified(CommunicationModel.P2P, t[0], new Msg(i), t[3]);
        });
    }

    /**
     * S+S+R with a monitor of the sends and of the receives: as {@link #ssrMonitorSends()}, and R
     * notifies the monitor after each receive; the monitor receives four times under cd.
     *
     * @return main's body
     */
    public static Runnable ssrMonitorAll() {
        return () -> threads(roles("r", "s1", "s2", "mon"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Monitors.recvNotified(CommunicationModel.P2P, StateLitmus::any, t[3]);
                Monitors.recvNotified(CommunicationModel.P2P, StateLitmus::any, t[3]);
            };
            case 3 -> () -> {
                for (int k = 0; k < 4; k++) {
                    Channel.recv(CommunicationModel.CD);
                }
            };
            default -> () -> Monitors.sendNotified(CommunicationModel.P2P, t[0], new Msg(i), t[3]);
        });
    }

    /**
     * A three-process relay under one model: {@code T1: send(T3,1); send(T2,2)},
     * {@code T2: recv(); send(T3,3)}, {@code T3: recv(); recv()}; T1, T2, T3 are processes 0, 1, 2.
     *
     * @param m the model of every event
     * @return main's body
     */
    public static Runnable section13(CommunicationModel m) {
        return () -> threads(roles("t1", "t2", "t3"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Channel.send(m, t[2], new Msg(1));
                Channel.send(m, t[1], new Msg(2));
            };
            case 1 -> () -> {
                Channel.recv(m);
                Channel.send(m, t[2], new Msg(3));
            };
            default -> () -> {
                Channel.recv(m);
                Channel.recv(m);
            };
        });
    }

    /**
     * S+R^nb: S (process 0) sends 1 to R (process 1) under asyn; R makes one non-blocking receive.
     *
     * @return main's body
     */
    public static Runnable srnb() {
        return () -> threads(roles("s", "r"), (i, t) -> i == 0
                ? () -> Channel.send(CommunicationModel.ASYN, t[1], new Msg(1))
                : () -> Channel.tryRecv(CommunicationModel.ASYN));
    }

    /**
     * A three-process relay whose sends to T3 are monitored: {@code T1: sendNotified(T3, 1); send(T2, 1)},
     * {@code T2: recv(); sendNotified(T3, 2)}, {@code T3: recv()}, all under p2p. {@code sendNotified} is
     * {@link Monitors#sendNotified}, which notifies the monitor Tm under cd before it sends. Tm receives
     * twice under cd; T1, T2, T3, Tm are processes 0 to 3.
     *
     * @return main's body
     */
    public static Runnable example212() {
        return () -> threads(roles("t1", "t2", "t3", "tm"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Monitors.sendNotified(CommunicationModel.P2P, t[2], new Msg(1), t[3]);
                Channel.send(CommunicationModel.P2P, t[1], new Msg(1));
            };
            case 1 -> () -> {
                Channel.recv(CommunicationModel.P2P);
                Monitors.sendNotified(CommunicationModel.P2P, t[2], new Msg(2), t[3]);
            };
            case 2 -> () -> Channel.recv(CommunicationModel.P2P);
            default -> () -> {
                Channel.recv(CommunicationModel.CD);
                Channel.recv(CommunicationModel.CD);
            };
        });
    }

    /**
     * MBOX-2+1: A (process 0) sends 1 then 2 to B (process 1), C (process 2) sends 3 to B, all under
     * mbox; B receives three times.
     *
     * @return main's body
     */
    public static Runnable mbox21() {
        return () -> threads(roles("a", "b", "c"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Channel.send(CommunicationModel.MBOX, t[1], new Msg(1));
                Channel.send(CommunicationModel.MBOX, t[1], new Msg(2));
            };
            case 1 -> () -> {
                for (int k = 0; k < 3; k++) {
                    Channel.recv(CommunicationModel.MBOX);
                }
            };
            default -> () -> Channel.send(CommunicationModel.MBOX, t[1], new Msg(3));
        });
    }

    /**
     * P2P to MBOX relay: {@code A: send^p2p(D, 10); send^mbox(B, 1)}, {@code D: recv^p2p();
     * send^mbox(B, 2)}, {@code B: recv^mbox(); recv^mbox()}; A, D, B are processes 0 to 2.
     *
     * @return main's body
     */
    public static Runnable p2pMboxRelay() {
        return () -> threads(roles("a", "d", "b"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Channel.send(CommunicationModel.P2P, t[1], new Msg(10));
                Channel.send(CommunicationModel.MBOX, t[2], new Msg(1));
            };
            case 1 -> () -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.send(CommunicationModel.MBOX, t[2], new Msg(2));
            };
            default -> () -> {
                Channel.recv(CommunicationModel.MBOX);
                Channel.recv(CommunicationModel.MBOX);
            };
        });
    }

    /**
     * MBOX-first relay: {@code A: send^mbox(B, 1); send^p2p(D, 10)}, {@code D: recv^p2p();
     * send^mbox(B, 2)}, {@code B: recv^mbox(); recv^mbox()}; A, D, B are processes 0 to 2.
     *
     * @return main's body
     */
    public static Runnable mboxFirstRelay() {
        return () -> threads(roles("a", "d", "b"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Channel.send(CommunicationModel.MBOX, t[2], new Msg(1));
                Channel.send(CommunicationModel.P2P, t[1], new Msg(10));
            };
            case 1 -> () -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.send(CommunicationModel.MBOX, t[2], new Msg(2));
            };
            default -> () -> {
                Channel.recv(CommunicationModel.MBOX);
                Channel.recv(CommunicationModel.MBOX);
            };
        });
    }

    /**
     * Two unread mbox emissions: A (process 1) and C (process 2) each send one message to B (process
     * 0) under mbox; B's body is empty, so nothing is read.
     *
     * @return main's body
     */
    public static Runnable twoUnreadMbox() {
        return () -> threads(roles("b", "a", "c"), (i, t) -> i == 0
                ? () -> {}
                : () -> Channel.send(CommunicationModel.MBOX, t[0], new Msg(i)));
    }

    /**
     * A non-blocking receive followed by a blocking one: A (process 0) sends 1 to B (process 1); B
     * makes a non-blocking receive, then a blocking receive. If the first reads the message, the
     * second blocks.
     *
     * @param m the model of every event
     * @return main's body
     */
    public static Runnable nbThenRecv(CommunicationModel m) {
        return () -> threads(roles("a", "b"), (i, t) -> i == 0
                ? () -> Channel.send(m, t[1], new Msg(1))
                : () -> {
                    Channel.tryRecv(m);
                    Channel.recv(m);
                });
    }

    /**
     * Two senders and a receiver: {@code A: send(C, a)}, {@code B: send(C, b)}, {@code C: recv(); recv()},
     * under one model; A, B, C are processes 0 to 2.
     *
     * @param m the model
     * @param a A's value
     * @param b B's value
     * @return main's body
     */
    public static Runnable x1(CommunicationModel m, int a, int b) {
        return () -> threads(roles("a", "b", "c"), (i, t) -> switch (i) {
            case 0 -> () -> Channel.send(m, t[2], new Msg(a));
            case 1 -> () -> Channel.send(m, t[2], new Msg(b));
            default -> () -> {
                Channel.recv(m);
                Channel.recv(m);
            };
        });
    }

    /**
     * A daemon reader: main creates a daemon D (task 2) and a process S (task 3); S sends 1 to D under
     * p2p; D receives twice, so its second receive waits for ever; main awaits S and then ends through
     * its final request, which may be answered only when nothing else can move, i.e. after D has read.
     *
     * @return main's body
     */
    public static Runnable daemonReader() {
        return () -> {
            MpProcess.Pending d = MpProcess.createDaemon();
            MpProcess.Pending s = MpProcess.create("s");
            Tid dt = d.tid();
            d.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                Channel.recv(CommunicationModel.P2P);
            });
            MpProcess.Handle hs = s.start(() -> Channel.send(CommunicationModel.P2P, dt, new Msg(1)));
            hs.await();
        };
    }

    /** The drifting program's counter: it survives iterations, which the program model forbids. */
    private static int driftCounter;

    /** Resets the drifting program's counter before a run. */
    public static void resetDrift() {
        driftCounter = 0;
    }

    /**
     * A program that violates isolation: A (process 0) sends a value taken from a static counter that
     * grows with every execution, B (process 1) sends 100, C (process 2) receives once under p2p. The
     * first execution and the second disagree on A's send.
     *
     * @return main's body
     */
    public static Runnable driftingValue() {
        return () -> threads(roles("a", "b", "c"), (i, t) -> switch (i) {
            case 0 -> () -> Channel.send(CommunicationModel.P2P, t[2], new Msg(driftCounter++));
            case 1 -> () -> Channel.send(CommunicationModel.P2P, t[2], new Msg(100));
            default -> () -> Channel.recv(CommunicationModel.P2P);
        });
    }

    /**
     * As {@link #driftingValue()}, but A sends one message in its first execution and two in every
     * later one: the drift is in the structure of the events, not in a value.
     *
     * @return main's body
     */
    public static Runnable driftingStructure() {
        return () -> threads(roles("a", "b", "c"), (i, t) -> switch (i) {
            case 0 -> () -> {
                Channel.send(CommunicationModel.P2P, t[2], new Msg(1));
                if (driftCounter++ > 0) {
                    Channel.send(CommunicationModel.P2P, t[2], new Msg(2));
                }
            };
            case 1 -> () -> Channel.send(CommunicationModel.P2P, t[2], new Msg(100));
            default -> () -> Channel.recv(CommunicationModel.P2P);
        });
    }
}
