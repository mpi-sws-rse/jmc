package org.mpi_sws.jmc.strategies.state;

import static org.junit.jupiter.api.Assertions.fail;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runMust;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runRandom;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runState;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.runStateRaw;
import static org.mpi_sws.jmc.strategies.state.StateTestSupport.statuses;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.state.Search;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Granularity;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Options;
import org.mpi_sws.jmc.strategies.state.StateStrategy.Store;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.MustRun;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.RandomRun;
import org.mpi_sws.jmc.strategies.state.StateTestSupport.StateRun;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus;
import org.mpi_sws.jmc.strategies.state.programs.StateLitmus.Msg;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * Lifecycle rules of the explicit-state strategy: awaits, starts, await cycles, daemons and main's final
 * request, failing processes and main, guards that throw, sends to a task that does not exist. Each shape
 * is run in both granularities (and with and without a store); the statuses found must be the expected
 * ones in every mode. On shapes that obey the lifecycle rules, every status {@code mp-random} samples must
 * be one the strategy found, and {@code must}'s statuses must equal the strategy's.
 *
 * <p>The await-cycle programs hand a process its own handle, or a peer's, through a holder: that is
 * outside the program model on purpose (handles do not travel otherwise), and it is what the rule
 * against await cycles guards.
 */
class StateLifecycleTest {

    private static final long LONG = 240;

    /** The modes every shape is run in. */
    static final List<Options> MODES = List.of(
            StateTestSupport.options(Granularity.BIG_STEP, Store.OFF),
            StateTestSupport.options(Granularity.BIG_STEP, Store.VALUE),
            StateTestSupport.options(Granularity.EVENT, Store.FINE));

    /**
     * One lifecycle shape.
     *
     * @param name its name
     * @param body main's body, made fresh for every run
     * @param raw whether the body is the whole program (not wrapped in {@code MpProcess.runMain})
     * @param expected the statuses every mode must find: "error", or the terminal classes
     * @param message for an error, a fragment its message must contain (case-insensitive)
     * @param parity whether the program obeys the lifecycle rules, so that mp-random and must are compared
     */
    record Shape(String name, Supplier<Runnable> body, boolean raw, Set<String> expected, String message,
                 boolean parity) {}

    static List<String> check(Shape s) throws Exception {
        List<String> f = new ArrayList<>();
        Set<String> found = new java.util.TreeSet<>();
        for (Options o : MODES) {
            String label = s.name() + " " + o.granularity() + "/" + o.store();
            long t0 = System.currentTimeMillis();
            StateRun r = s.raw() ? runStateRaw(label, s.body().get(), o) : runState(label, s.body().get(), o);
            System.out.println("  MODE " + label + " statuses " + statuses(r) + " ms "
                    + (System.currentTimeMillis() - t0));
            found.addAll(statuses(r));
            f.addAll(verdict(label, r, s.expected(), s.message()));
            Set<String> wrong = s.expected().contains("error") ? Set.of("complete") : ERROR;
            if (verdict(label, r, wrong, "no such text").isEmpty()) {
                f.add(label + ": negative control: the status check accepted the wrong expectation " + wrong);
            }
        }
        if (s.parity()) {
            RandomRun rr = runRandom(s.name() + " mp-random", s.body().get(), 200, 7L);
            Set<String> rs = rr.statuses();
            if (!found.containsAll(rs)) {
                f.add(s.name() + ": mp-random found " + rs + ", not all among the strategy's " + found);
            }
            if (NO_MUST.contains(s.name())) {
                System.out.println("PARITY " + s.name() + " mp-random " + rs
                        + " (must not run: it does not end on this program)");
                System.out.println("SHAPE " + s.name() + " failures " + f.size());
                f.forEach(x -> System.out.println("  FAILURE " + x));
                return f;
            }
            MustRun m = runMust(s.name() + " must", s.body().get());
            Set<String> ms = new java.util.TreeSet<>();
            if (m.thrown() != null) {
                ms.add("error");
            }
            if (!m.complete().isEmpty()) {
                ms.add("complete");
            }
            if (!m.blocked().isEmpty()) {
                ms.add("blocked");
            }
            System.out.println("PARITY " + s.name() + " mp-random " + rs + " must " + ms + " expected " + s.expected());
            boolean agree = s.expected().contains("error") ? ms.contains("error") : ms.equals(s.expected());
            if (!agree) {
                f.add(s.name() + ": must found " + ms + ", the strategy " + s.expected() + "; " + m.describe());
            }
        }
        System.out.println("SHAPE " + s.name() + " failures " + f.size());
        f.forEach(x -> System.out.println("  FAILURE " + x));
        return f;
    }

    /** The failures of one run against an expectation. */
    static List<String> verdict(String label, StateRun r, Set<String> expected, String message) {
        List<String> f = new ArrayList<>();
        Set<String> got = statuses(r);
        if (expected.contains("error")) {
            if (r.status() != Search.Status.ERROR) {
                f.add(label + ": status " + r.status() + ", expected ERROR; " + r.describe());
            }
            String text = (Objects.toString(r.s().errorMessage(), "") + " "
                    + (r.thrown() == null ? "" : Objects.toString(r.thrown().getMessage(), ""))).toLowerCase();
            if (!text.contains(message.toLowerCase())) {
                f.add(label + ": the error does not mention '" + message + "': " + r.describe());
            }
        } else {
            if (r.status() != Search.Status.COMPLETE || r.thrown() != null) {
                f.add(label + ": expected COMPLETE without error; " + r.describe());
            }
            if (!got.equals(expected)) {
                f.add(label + ": statuses " + got + ", expected " + expected);
            }
        }
        return f;
    }

    static void run(Shape... shapes) throws Exception {
        List<String> f = new ArrayList<>();
        for (Shape s : shapes) {
            f.addAll(check(s));
        }
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    private static final Set<String> ERROR = Set.of("error");

    /**
     * Shapes on which {@code must} is not run: on a receive guard that throws it did not end within 600 s
     * (its JVM parked main in an await and the receiver at its receive).
     */
    private static final Set<String> NO_MUST = Set.of("throwing guard");

    // ------------------------------------------------------------------ awaits and starts

    /** A process that is never awaited is an error, also when it has finished before main ends. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void unawaited_isError() throws Exception {
        run(new Shape("spawn, no await", () -> () -> MpProcess.spawn(() -> {}), false, ERROR, "awaited", false),
                new Shape("spawn, choice, no await", () -> () -> {
                    MpProcess.spawn(() -> {});
                    Nondet.chooseBoolean();
                }, false, ERROR, "awaited", false));
    }

    /**
     * Main awaits nothing and fails an assume; a daemon awaits the process: the run is blocked, and it is
     * not an error (main never finishes, so no await is required of it).
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemonAwaits_mainAssumeFalse_isBlocked() throws Exception {
        run(new Shape("daemon awaits, main assume(false)", () -> () -> {
            MpProcess.Handle h = MpProcess.spawn(() -> {});
            MpProcess.spawnDaemon(h::await);
            MpProcess.assume(false);
        }, false, Set.of("blocked"), null, true));
    }

    /** A blocked terminal state with a process created and never started is an error. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void blockedWithUnstarted_isError() throws Exception {
        run(new Shape("blocked terminal, created never started", () -> () -> {
            MpProcess.create("x");
            MpProcess.Handle h = MpProcess.spawn(() -> Channel.recv(CommunicationModel.P2P));
            h.await();
        }, false, ERROR, "never started", false));
    }

    // ------------------------------------------------------------------ await cycles

    /** A process awaiting itself: an error at its await request. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitSelf_isError() throws Exception {
        run(new Shape("await self", () -> () -> {
            AtomicReference<MpProcess.Handle> self = new AtomicReference<>();
            MpProcess.Pending p = MpProcess.create("a");
            MpProcess.Handle h = p.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                self.get().await();
            });
            self.set(h);
            Channel.send(CommunicationModel.P2P, h.tid(), new Msg(0));
            h.await();
        }, false, ERROR, "await cycle", false));
    }

    /** B awaits C and C awaits B, and main awaits B: an error at the second request. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitTwoCycle_mainAwaitsMember_isError() throws Exception {
        run(new Shape("B<->C cycle, main awaits B", () -> () -> {
            AtomicReference<MpProcess.Handle> hb = new AtomicReference<>();
            AtomicReference<MpProcess.Handle> hc = new AtomicReference<>();
            MpProcess.Pending pb = MpProcess.create("b");
            MpProcess.Pending pc = MpProcess.create("c");
            MpProcess.Handle b = pb.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                hc.get().await();
            });
            MpProcess.Handle c = pc.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                hb.get().await();
            });
            hb.set(b);
            hc.set(c);
            Channel.send(CommunicationModel.P2P, b.tid(), new Msg(0));
            Channel.send(CommunicationModel.P2P, c.tid(), new Msg(0));
            b.await();
            c.await();
        }, false, ERROR, "await cycle", false));
    }

    /** A cycle of B and C beside a process A at a receive nothing answers, which main awaits: an error. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void awaitCycle_besideBlockedAwaited_isError() throws Exception {
        run(new Shape("B<->C cycle beside blocked A", () -> () -> {
            AtomicReference<MpProcess.Handle> hb = new AtomicReference<>();
            AtomicReference<MpProcess.Handle> hc = new AtomicReference<>();
            MpProcess.Handle a = MpProcess.spawn("a", () -> Channel.recv(CommunicationModel.P2P));
            MpProcess.Pending pb = MpProcess.create("b");
            MpProcess.Pending pc = MpProcess.create("c");
            MpProcess.Handle b = pb.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                hc.get().await();
            });
            MpProcess.Handle c = pc.start(() -> {
                Channel.recv(CommunicationModel.P2P);
                hb.get().await();
            });
            hb.set(b);
            hc.set(c);
            Channel.send(CommunicationModel.P2P, b.tid(), new Msg(0));
            Channel.send(CommunicationModel.P2P, c.tid(), new Msg(0));
            a.await();
            b.await();
            c.await();
        }, false, ERROR, "await cycle", false));
    }

    // ------------------------------------------------------------------ daemons and the final request

    /** A daemon left on a receive: complete. A daemon that fails an assume: blocked. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemons_receiveComplete_assumeBlocked() throws Exception {
        run(new Shape("daemon on receive",
                () -> () -> MpProcess.spawnDaemon(() -> Channel.recv(CommunicationModel.P2P)),
                        false, Set.of("complete"), null, true),
                new Shape("daemon assume(false)", () -> () -> MpProcess.spawnDaemon(() -> MpProcess.assume(false)),
                        false, Set.of("blocked"), null, true),
                new Shape("daemon reader", StateLitmus::daemonReader, false, Set.of("complete"), null, true),
                new Shape("daemon reads one of two, process awaited", () -> () -> {
                    MpProcess.Pending d = MpProcess.createDaemon();
                    Tid dt = d.tid();
                    d.start(() -> {
                        Channel.recv(CommunicationModel.ASYN);
                        Channel.recv(CommunicationModel.ASYN);
                        Channel.recv(CommunicationModel.ASYN);
                    });
                    MpProcess.Handle s = MpProcess.spawn("s", () -> {
                        Channel.send(CommunicationModel.ASYN, dt, new Msg(1));
                        Channel.send(CommunicationModel.ASYN, dt, new Msg(2));
                    });
                    s.await();
                }, false, Set.of("complete"), null, true));
    }

    /** Daemons in a program that does not end through main's final request: an error. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void daemonsWithoutRunMain_isError() throws Exception {
        run(new Shape("daemon without runMain",
                () -> () -> MpProcess.spawnDaemon(() -> Channel.recv(CommunicationModel.P2P)),
                true, ERROR, "runMain", false));
    }

    // ------------------------------------------------------------------ failures

    /** An assertion failing in a process, awaited or not: an error with its message. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void failingProcess_isErrorWithMessage() throws Exception {
        run(new Shape("failing process, awaited", () -> () -> {
                    MpProcess.Handle h = MpProcess.spawn(() -> {
                        throw new AssertionError("boom-awaited");
                    });
                    h.await();
                }, false, ERROR, "boom-awaited", true),
                new Shape("failing process, not awaited, main at a receive", () -> () -> {
                    MpProcess.spawn(() -> {
                        throw new AssertionError("boom-free");
                    });
                    Channel.recv(CommunicationModel.P2P);
                }, false, ERROR, "boom-free", true),
                new Shape("failing process after a choice", () -> () -> {
                    MpProcess.Handle h = MpProcess.spawn(() -> {
                        if (Nondet.chooseIndex(3) == 2) {
                            throw new AssertionError("boom-chosen");
                        }
                    });
                    h.await();
                }, false, ERROR, "boom-chosen", true));
    }

    /** What ended main's receive in the last run of {@link #faultDeliveredToParkedMain()} (test instrumentation). */
    static final AtomicReference<String> MAIN_SAW = new AtomicReference<>();

    /**
     * A process fails while main is paused on a receive: the fault is delivered to main (main is resumed
     * and throws the execution's error), not main blocked. Observed from main's body, which records the
     * class of what ended its receive.
     */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void faultDeliveredToParkedMain() throws Exception {
        List<String> f = new ArrayList<>();
        for (Options o : MODES) {
            MAIN_SAW.set("nothing");
            StateRun r = runState("fault to parked main " + o.granularity() + "/" + o.store(), () -> {
                MpProcess.Handle h = MpProcess.spawn(() -> {
                    throw new AssertionError("boom-parked");
                });
                try {
                    Channel.recv(CommunicationModel.P2P);
                } catch (Throwable t) {
                    MAIN_SAW.set(t.getClass().getSimpleName());
                    throw t;
                }
                h.await();
            }, o);
            System.out.println("  MODE fault to parked main " + o.granularity() + "/" + o.store() + ": main saw "
                    + MAIN_SAW.get() + "; " + r.describe());
            f.addAll(verdict(r.label(), r, ERROR, "boom-parked"));
            if (!"HaltExecutionException".equals(MAIN_SAW.get())) {
                f.add(r.label() + ": main's receive ended with " + MAIN_SAW.get() + ", expected the delivered fault"
                        + " (HaltExecutionException)");
            }
        }
        f.forEach(x -> System.out.println("  FAILURE " + x));
        if (!f.isEmpty()) {
            fail(f.size() + " failures; first: " + f.get(0));
        }
    }

    /** An assertion in main, reached only on the second choice: an error with its message. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void assertionInMain_isError() throws Exception {
        run(new Shape("assertion in main", () -> () -> {
            if (Nondet.chooseIndex(2) == 1) {
                throw new AssertionError("main-boom");
            }
        }, false, ERROR, "main-boom", true));
    }

    /** A receive guard that throws: an error naming the guard. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void throwingGuard_isError() throws Exception {
        run(new Shape("throwing guard", () -> () -> {
            MpProcess.Handle r = MpProcess.spawn("r", () -> Channel.recv(CommunicationModel.P2P, m -> {
                throw new IllegalStateException("guard-boom");
            }));
            MpProcess.Handle s = MpProcess.spawn("s", () -> Channel.send(CommunicationModel.P2P, r.tid(), new Msg(1)));
            r.await();
            s.await();
        }, false, ERROR, "guard", true));
    }

    /** A send to a task id no process has: an error. */
    @Test
    @Timeout(value = LONG, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    void sendToMadeUpTid_isError() throws Exception {
        run(new Shape("send to made-up tid", () -> () -> {
            MpProcess.Handle h = MpProcess.spawn(() -> Channel.send(CommunicationModel.P2P, Tid.of(99), new Msg(1)));
            h.await();
        }, false, ERROR, "99", true));
    }
}
