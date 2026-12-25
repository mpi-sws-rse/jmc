package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Watches every piece of program code that the tool runs: the guards, and {@code equals}, {@code hashCode} and {@code
 * toString} of a {@link Leaf} that is inside every message and declared state of the tests. DESIGN-A.md 4.8 (8), (9):
 * each such call is made inside an evaluation scope, none from {@code confirmFailure}, none after a latch was seen; and
 * 4.8 (10): a guard gets a message object that the program sent. One of the calls can be made to misbehave.
 *
 * <p>Static, since a child JVM has one run. Inactive outside a run, so that the oracle can use the same programs.
 */
final class C5Probe {

    /** What the chosen call does. */
    enum Mode {
        /** Throws. */
        THROW,
        /** Never returns. */
        LOOP,
        /** Calls JMC, swallows the refusal, and answers as usual. */
        CALL,
        /** A verdict is latched meanwhile, as by the caller of the run; the call answers as usual. */
        LATCH
    }

    static final class Bomb extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    static volatile boolean active;
    static volatile C5Recorder recorder;
    static volatile String phase = "none";
    static volatile boolean inHook;

    /** The number of the call that misbehaves, from 1; 0 for none. */
    static volatile int bombAt;
    static volatile Mode mode = Mode.THROW;
    static volatile String bombSite;
    /** {@link C5Recorder#state()} at that call. */
    static volatile String bombState;

    private static final ThreadLocal<int[]> SUSPENDED = ThreadLocal.withInitial(() -> new int[1]);
    private static final Queue<String> BAD = new ConcurrentLinkedQueue<>();
    private static final Set<Object> ORIGINALS = Collections.newSetFromMap(new IdentityHashMap<>());
    /** Per site the numbers of its first and last call. */
    private static final Map<String, int[]> SITES = new LinkedHashMap<>();
    private static int calls;

    private C5Probe() {}

    static void bad(String what) {
        if (BAD.size() < 30) {
            BAD.add(what);
        }
    }

    static List<String> problems() {
        return BAD.stream().distinct().toList();
    }

    /** Runs code of the tests that calls program code itself. */
    static <T> T quietly(Supplier<T> s) {
        SUSPENDED.get()[0]++;
        try {
            return s.get();
        } finally {
            SUSPENDED.get()[0]--;
        }
    }

    static synchronized void sent(MpMessage m) {
        ORIGINALS.add(m);
    }

    private static synchronized boolean isOriginal(MpMessage m) {
        return ORIGINALS.contains(m);
    }

    static synchronized int calls() {
        return calls;
    }

    /** {@code site=first,last;...}. */
    static synchronized String sites() {
        return SITES.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()[0] + "," + e.getValue()[1])
                .collect(Collectors.joining(";"));
    }

    /** The place: the phase, the kind of the call, and the engine's methods on the stack (labels only). */
    private static String site(String kind) {
        String where = StackWalker.getInstance().walk(s -> s
                .filter(f -> f.getClassName().startsWith("org.mpi_sws.jmc.strategies.must.")
                        && !f.getClassName().contains(".C5") && !f.getClassName().contains(".RunControl")
                        && !f.getMethodName().startsWith("lambda$"))
                .map(StackWalker.StackFrame::getMethodName).limit(2).collect(Collectors.joining("<")));
        return phase + "/" + kind + "@" + where;
    }

    /** To be called by each method of the program that only the tool calls. */
    static void call(String kind) {
        call(kind, null, null);
    }

    /** As {@link #call(String)}, for a method of {@code self}, with the argument {@code other}. */
    private static void call(String kind, Object self, Object other) {
        C5Recorder r = recorder;
        if (!active || r == null || SUSPENDED.get()[0] > 0) {
            return;
        }
        String site = site(kind);
        if (kind.equals("toString")) {
            bad("a-program-object-was-formatted:" + site);
            return;
        }
        int n;
        synchronized (C5Probe.class) {
            n = ++calls;
            SITES.computeIfAbsent(site, k -> new int[] {n, n})[1] = n;
        }
        // Before the call misbehaves, so that also an evaluation that fails or is latched is tested.
        String ordered = bombState == null ? r.atEvaluation(kind, self, other) : null;
        if (ordered != null) {
            synchronized (C5Probe.class) {
                SITES.computeIfAbsent("order/" + ordered, k -> new int[] {n, n})[1] = n;
            }
        }
        if (C5Adapter.depth(r.control) == 0) {
            bad("program-code-outside-an-evaluation:" + site);
        }
        if (r.exhausted) {
            bad("program-code-after-the-exhaustion:" + site);
        }
        if (inHook) {
            bad("program-code-in-confirmFailure:" + site);
        }
        if (bombState != null) {
            // Each guard is an evaluation of its own, also in the consistency check. Only the rest of the computation of
            // one key may still run, if the call answered as usual.
            if (mode == Mode.THROW || kind.equals("guard")) {
                bad("program-code-after-the-latch:" + site);
            }
        } else if (n == bombAt) {
            bombSite = site;
            bombState = r.state();
            misbehave(r);
        }
    }

    private static void misbehave(C5Recorder r) {
        switch (mode) {
            case THROW -> throw new Bomb();
            case LOOP -> {
                while (true) {
                    Thread.onSpinWait();
                }
            }
            case CALL -> {
                try {
                    switch (bombAt % 3) {
                        case 0 -> Nondet.chooseIndex(2);
                        case 1 -> MpProcess.checkpoint("in an evaluation");
                        default -> Channel.send(CommunicationModel.ASYN, Tid.of(2), new C5Program.Plain());
                    }
                    bad("a-call-of-JMC-in-an-evaluation-returned");
                } catch (Throwable e) {
                    // swallowed by the program
                }
            }
            case LATCH -> r.control.refuse("latched during an evaluation");
        }
    }

    /** A part of a message or state that JMC compares by its own {@code equals}. */
    static final class Leaf {
        private final int v;

        Leaf(int v) {
            this.v = v;
        }

        @Override
        public boolean equals(Object o) {
            call("equals", this, o);
            return o instanceof Leaf l && l.v == v;
        }

        @Override
        public int hashCode() {
            call("hashCode", this, null);
            return v;
        }

        @Override
        public String toString() {
            call("toString");
            return "leaf";
        }
    }

    /** A guard of the program, watched. */
    static final class Guard implements Predicate<MpMessage> {
        private final Predicate<MpMessage> real;

        Guard(Predicate<MpMessage> real) {
            this.real = real;
        }

        @Override
        public boolean test(MpMessage m) {
            if (active && !isOriginal(m)) {
                bad("guard-tested-on-a-copy:" + phase);
            }
            call("guard");
            return real.test(m);
        }

        @Override
        public String toString() {
            call("toString");
            return "guard";
        }
    }
}
