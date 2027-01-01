package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.MpProcess;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.ThreadExit;
import org.mpi_sws.jmc.strategies.must.C5Probe.Leaf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;

/**
 * A program as the theory sees it (DESIGN-A.md section 7): for each process its next action as a function of the
 * answers it got. {@link C5Oracle} enumerates it; {@link #init()} is the same program written with the API.
 * Processes are numbered from 0; process {@code p} is task {@code p + 2} with the role {@code "r" + p}.
 */
record C5Program(String name, CommunicationModel model, List<Behaviour> processes) {

    /** The answer of a send. */
    static final Object SENT = "sent";
    /** The answer of a receive that read nothing. */
    static final Object BOTTOM = "bottom";

    /** The next action of a process after the answers {@code got}: a message, an index, {@link #SENT}, {@link #BOTTOM}. */
    interface Behaviour {
        Act next(Env env, List<Object> got);
    }

    /** What a process knows from the start: the ids that the initialiser handed out. */
    record Env(List<Tid> tids) {
        Tid tid(int p) {
            return tids.get(p);
        }
    }

    sealed interface Act permits Send, Recv, Choose, Assume, Fail, End, Declare {}

    record Send(int dst, MpMessage value) implements Act {}

    record Recv(boolean blocking, Predicate<MpMessage> guard) implements Act {}

    record Choose(int options) implements Act {}

    /** {@code assume(false)}. */
    record Assume() implements Act {}

    record Fail(Kind kind) implements Act {}

    record End() implements Act {}

    /** A checkpoint before the action. */
    record Declare(Object state, Act then) implements Act {}

    // ---------------------------------------------------------------- messages

    /** A message whose text the tests make themselves, without a method that JMC could call as well. */
    interface Shown extends MpMessage {
        String text();
    }

    /** The usual message. It always has a {@code Tid} with a role inside, so that a normalised copy is another object. */
    record M(int n, Tid who, List<Tid> via, Leaf leaf) implements Shown {
        @Override
        public String text() {
            StringBuilder b = new StringBuilder().append(n).append('/').append(who.raw());
            via.forEach(t -> b.append(',').append(t.raw()));
            return b.toString();
        }
    }

    /** A record whose accessor does not return its component (DESIGN-A.md section 5). */
    record Twist(Tid who, Leaf leaf) implements Shown {
        @Override
        public Tid who() {
            return Tid.of(who.raw(), "twisted");
        }

        String role() {
            return who.role();
        }

        @Override
        public String text() {
            return "twist/" + who.raw();
        }
    }

    record Plain() implements Shown {
        @Override
        public String text() {
            return "plain";
        }
    }

    /** A declared state. */
    record State(String name, Leaf leaf) {}

    static M msg(int n) {
        return msg(n, Tid.of(2, "plain"), List.of());
    }

    static M msg(int n, Tid who, List<Tid> via) {
        return new M(n, who, via, new Leaf(n));
    }

    static State state(String name) {
        return new State(name, new Leaf(name.length()));
    }

    /** The watched part of a message or declared state, or {@code null}. */
    static Leaf leaf(Object value) {
        return value instanceof M m ? m.leaf() : value instanceof Twist t ? t.leaf()
                : value instanceof State s ? s.leaf() : null;
    }

    static int n(Object answer) {
        return ((M) answer).n();
    }

    // ---------------------------------------------------------------- ends of a process

    /** A failure given in {@code Options.failures}. */
    static final class Declared extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    static final class Exit extends RuntimeException implements ThreadExit {
        private static final long serialVersionUID = 1L;
    }

    /**
     * How a body ends other than by a plain return, with the verdict of the tables "BodyEnd" and "Decision at FINISH"
     * of DESIGN-A.md 4.5. {@code reason == null}: UNSAFE.
     */
    enum Kind {
        ASSERT(null, AssertionError.class),
        JMC_ASSERT(null, AssertionError.class),
        DECLARED(null, C5Program.Declared.class),
        UNDECLARED("UNDECLARED_FAILURE", IllegalStateException.class),
        LINKAGE("LINKAGE", NoClassDefFoundError.class),
        STACK("CONTROL", null),
        MEMORY("CONTROL", null),
        HALT_TASK("CONTROL", null),
        HALT_EXECUTION("CONTROL", null),
        HALT_CHECKER("CONTROL", null),
        THREAD_EXIT("LEFTOVER", null),
        /** A call of JMC that failed and was swallowed; then an assertion fails. */
        SWALLOWED_ASSERT("TOOL", null),
        SWALLOWED_RETURN("TOOL", null);

        final String reason;
        final Class<?> thrown;

        Kind(String reason, Class<?> thrown) {
            this.reason = reason;
            this.thrown = thrown;
        }

        boolean isUnsafe() {
            return reason == null;
        }

        private void end(CommunicationModel model) {
            switch (this) {
                case ASSERT -> throw new AssertionError("the program's own");
                case JMC_ASSERT -> JmcAssert.check(false);
                case DECLARED -> throw new C5Program.Declared();
                case UNDECLARED -> throw new IllegalStateException("not declared");
                case LINKAGE -> throw new NoClassDefFoundError("a/B");
                case STACK -> throw new StackOverflowError();
                case MEMORY -> throw new OutOfMemoryError("made by the program");
                case HALT_TASK -> throw HaltTaskException.blocked(2L);
                case HALT_EXECUTION -> throw HaltExecutionException.reexecutionNeeded();
                case HALT_CHECKER -> throw HaltCheckerException.ok();
                case THREAD_EXIT -> throw new Exit();
                case SWALLOWED_ASSERT, SWALLOWED_RETURN -> {
                    try {
                        Channel.send(model, null, new Plain());
                    } catch (NullPointerException e) {
                        // swallowed
                    }
                    if (this == SWALLOWED_ASSERT) {
                        throw new AssertionError("after a failed call");
                    }
                }
            }
        }
    }

    // ---------------------------------------------------------------- the program with the API

    static long task(int process) {
        return process + 2L;
    }

    private static final Object NOT_READ = new Object();

    private List<MpProcess.Handle> start() {
        List<MpProcess.Pending> made = new ArrayList<>();
        List<Tid> tids = new ArrayList<>();
        for (int p = 0; p < processes.size(); p++) {
            MpProcess.Pending q = MpProcess.create("r" + p);
            made.add(q);
            tids.add(q.tid());
        }
        Env env = new Env(Collections.unmodifiableList(tids));
        List<MpProcess.Handle> handles = new ArrayList<>();
        for (int p = 0; p < processes.size(); p++) {
            Behaviour b = processes.get(p);
            handles.add(made.get(p).start(() -> body(b, env)));
        }
        return handles;
    }

    /** The initialiser for {@link CutoffRun}. */
    Runnable init() {
        return this::start;
    }

    /** An ordinary main, which awaits its processes. */
    Runnable main() {
        return () -> start().forEach(MpProcess.Handle::await);
    }

    private void body(Behaviour b, Env env) {
        List<Object> got = new ArrayList<>();
        while (true) {
            Act a = b.next(env, Collections.unmodifiableList(got));
            while (a instanceof Declare d) {
                MpProcess.checkpoint(d.state());
                a = d.then();
            }
            Object answer = NOT_READ;
            if (a instanceof Send s) {
                C5Probe.sent(s.value());
                Channel.send(model, env.tid(s.dst()), s.value());
                answer = SENT;
            } else if (a instanceof Recv r && r.blocking()) {
                answer = Channel.recv(model, new C5Probe.Guard(r.guard()));
            } else if (a instanceof Recv r) {
                MpMessage m = Channel.tryRecv(model, new C5Probe.Guard(r.guard())).orElse(null);
                answer = m == null ? BOTTOM : m;
            } else if (a instanceof Choose c) {
                answer = Nondet.chooseIndex(c.options());
            } else if (a instanceof Assume) {
                MpProcess.assume(false);
            } else if (a instanceof Fail f) {
                f.kind().end(model);
                return;
            } else {
                return;
            }
            got.add(answer);
        }
    }

    // ---------------------------------------------------------------- texts of events and graphs

    static String sendText(int dst, MpMessage value) {
        return "S" + dst + ":" + (value instanceof Shown s ? s.text() : value.getClass().getSimpleName());
    }

    static String readText(boolean blocking, int src, long sendIndex) {
        return (blocking ? "R" : "T") + src + "#" + sendIndex;
    }

    static final String BOTTOM_TEXT = "T_";

    static String choiceText(int options, int chosen) {
        return "N" + options + "=" + chosen;
    }

    /** The events of all processes, without the order between processes. */
    static String join(List<List<String>> events) {
        List<String> parts = new ArrayList<>();
        events.forEach(l -> parts.add(String.join(" ", l)));
        return String.join("|", parts);
    }

    /** The same text for a graph of {@code must}, without main and without {@code Block} nodes. */
    static String graphText(ExecutionGraph g, int processes) {
        return join(graphTexts(g, processes));
    }

    static List<List<String>> graphTexts(ExecutionGraph g, int processes) {
        List<List<String>> all = new ArrayList<>();
        for (int p = 0; p < processes; p++) {
            List<String> texts = new ArrayList<>();
            List<GraphEvent> events = g.threads().getOrDefault(task(p), List.of());
            for (GraphEvent e : events) {
                if (e.label() instanceof MpLabel.Block) {
                    continue;
                }
                texts.add(eventText(g, e));
            }
            all.add(texts);
        }
        return all;
    }

    private static String eventText(ExecutionGraph g, GraphEvent e) {
        if (e.label() instanceof MpLabel.Send s) {
            return sendText((int) s.dst().raw() - 2, s.value());
        }
        if (e.label() instanceof MpLabel.Nondet nd) {
            return choiceText(nd.optionCount(), nd.chosen());
        }
        if (e.label() instanceof MpLabel.Recv r) {
            EventKey s = g.rf(e.key()).orElse(null);
            if (s != null) {
                long index = g.threads().get(s.tid()).stream()
                        .filter(x -> x.isSend() && x.key().idx() < s.idx()).count();
                return readText(r.blocking(), (int) s.tid() - 2, index);
            }
            return g.readsBottom(e.key()) ? r.blocking() ? "R_" : BOTTOM_TEXT : "unanswered";
        }
        return e.label().getClass().getSimpleName();
    }
}
