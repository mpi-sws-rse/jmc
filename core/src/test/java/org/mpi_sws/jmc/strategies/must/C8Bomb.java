package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;

/**
 * Messages and declared states with code of the program that only the tool calls: {@code equals} and {@code
 * hashCode} of a part, and the traversal of a list. One of the calls misbehaves as {@link C5Probe.Mode}
 * says. By 4.6, step 3, and 4.8 (9) each call is an evaluation, also on the way through the tables: a call that throws
 * or calls JMC gives EVALUATION, one that never ends gives TIME, and a verdict latched meanwhile stays, whatever the
 * comparison finds.
 */
final class C8Bomb {

    /** The number of the call that misbehaves, from 1; 0 for none. */
    static volatile int at;
    static volatile C5Probe.Mode mode;
    static volatile RunControl control;
    private static volatile boolean exploded;
    /** It misbehaved while a segment, which is complete then, was compared. */
    static volatile boolean onTable;
    private static int calls;
    private static final List<Integer> ON_TABLE = new ArrayList<>();
    private static final List<String> BAD = Collections.synchronizedList(new ArrayList<>());

    private C8Bomb() {}

    /** The number of calls so far, and the numbers of those in a use of the tables. */
    static synchronized String calls() {
        return "calls=" + calls + " table=" + ON_TABLE.toString().replace(" ", "");
    }

    static List<String> problems() {
        List<String> all = new ArrayList<>(BAD);
        if (at > 0 && !exploded) {
            all.add("the call " + at + " was not made");
        }
        return all;
    }

    private static void hit(String kind) {
        RunControl c = control;
        if (c == null) {
            return;
        }
        int n;
        synchronized (C8Bomb.class) {
            n = ++calls;
            if (C8Adapter.onTable()) {
                ON_TABLE.add(n);
            }
        }
        if (C5Adapter.depth(c) == 0) {
            BAD.add(kind + " outside an evaluation, call " + n);
        }
        if (exploded && mode == C5Probe.Mode.THROW) {
            BAD.add(kind + " after an evaluation that failed, call " + n);
        }
        if (n != at) {
            return;
        }
        exploded = true;
        onTable = C8Adapter.onTable();
        switch (mode) {
            case THROW -> throw new C5Probe.Bomb();
            case LOOP -> {
                while (true) {
                    Thread.onSpinWait();
                }
            }
            case CALL -> {
                try {
                    Nondet.chooseIndex(2);
                    BAD.add("a call of JMC in an evaluation returned");
                } catch (Throwable e) {
                    // swallowed by the program
                }
            }
            case LATCH -> c.refuse("latched during an evaluation");
        }
    }

    private static final class Part {
        private final int v;

        Part(int v) {
            this.v = v;
        }

        @Override
        public boolean equals(Object o) {
            hit("equals");
            return o instanceof Part p && p.v == v;
        }

        @Override
        public int hashCode() {
            hit("hashCode");
            return v;
        }

        @Override
        public String toString() {
            BAD.add("a value was formatted");
            return "";
        }
    }

    private static final class Many extends AbstractList<Object> {
        private final int v;

        Many(int v) {
            this.v = v;
        }

        @Override
        public Iterator<Object> iterator() {
            hit("traversal");
            return super.iterator();
        }

        @Override
        public Object get(int i) {
            return v;
        }

        @Override
        public int size() {
            return 1;
        }

        @Override
        public String toString() {
            BAD.add("a value was formatted");
            return "";
        }
    }

    private record Loaded(int n, Part part, Many many) implements MpMessage {
        Loaded(int n) {
            this(n, new Part(n), new Many(n));
        }
    }

    private record Held(String name, Part part, Many many) {
        Held(String name) {
            this(name, new Part(name.length()), new Many(name.length()));
        }
    }

    /**
     * X2 with these values. With {@code mod2} the n-th answer of the server is n mod 2, as in the row of that name:
     * inconsistent from B = 3 on; else consistent.
     */
    static Runnable program(CommunicationModel m, boolean mod2) {
        return () -> {
            MpProcess.Pending c = MpProcess.create("r0");
            MpProcess.Pending s = MpProcess.create("r1");
            Tid client = c.tid();
            Tid server = s.tid();
            c.start(() -> {
                while (true) {
                    MpProcess.checkpoint(new Held("c"));
                    Channel.send(m, server, new Loaded(1));
                    Channel.recv(m, x -> true);
                }
            });
            s.start(() -> {
                for (int n = 1; ; n++) {
                    MpProcess.checkpoint(new Held("idle"));
                    Channel.recv(m, x -> true);
                    Channel.send(m, client, new Loaded(mod2 ? n % 2 : 9));
                }
            });
        };
    }
}
