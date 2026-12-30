package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.MpMessage;
import org.mpi_sws.jmc.strategies.must.C5Program.Act;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The two tables of DESIGN-A.md 4.6, Revision 15, for a {@link C5Program}, from the text and without any code of {@code
 * must}: all executions in which every process has at most B events, without cutoffs, and for each trace {@code u} of a
 * process in them the segment after {@code u}, with its last declaration, or <em>none</em>, and its end.
 *
 * <p><b>Table 1</b> has the key (process, raw key of {@code u}): the last declaration at a position {@code j < |u|} and
 * the answers after it, or {@code start} and all answers. Its entry is the declaration and the end. <b>Table 2</b> has
 * the key (process, declaration of the segment), if there is one, and the end as its entry.
 */
final class C8Oracle {

    /**
     * @param trace the events; a receive with the task and the position of the send that it read
     * @param declared the last declaration of the segment, or {@code none}
     * @param exact the end with all of a message, also what its text leaves out
     * @param suffix the actions of the trace after the declaration of its raw key
     * @param segments the last declarations of the earlier segments, from the start
     * @param models the model of each event and of the end, empty if it has none
     * @param values the message of each event, sent or read; {@link #NO_VALUE} without one
     * @param answers all answers from the start
     */
    record Entry(String trace, String declared, String end, String exact, String suffix, List<String> segments,
                 List<String> models, List<String> values, String answers) {
        boolean is(C8Adapter.Side s) {
            return trace.equals(s.trace()) && declared.equals(s.declared()) && end.equals(s.end())
                    && segments.equals(s.segments()) && models.equals(s.models())
                    && values.equals(s.values());
        }
    }

    /**
     * A key of table 1 or 2.
     *
     * @param shown the declared state, or {@code start}, and the number of answers
     * @param said the answers as texts; {@link #NO_VALUE} for a send and for a receive that read nothing
     */
    record Key(int table, long process, String shown, String answers, List<String> said) {}

    /** Two entries of one key. */
    record Pair(Key key, Entry first, Entry second) {
        /** In which of the compared parts the entries differ. */
        Set<String> differences() {
            Set<String> parts = new TreeSet<>();
            if (key.table() == 1 && !first.declared().equals(second.declared())) {
                parts.add("DECLARATION");
            }
            if (!first.exact().equals(second.exact())) {
                parts.add("END");
            }
            return parts;
        }

        boolean sameTrace() {
            return first.answers().equals(second.answers());
        }

        boolean isFor(C8Adapter.Out o) {
            C8Adapter.Side a = o.sides().get(0);
            C8Adapter.Side b = o.sides().get(1);
            return key.table() == o.table() && key.process() == o.process() && key.shown().equals(o.key())
                    && key.said().equals(o.answers()) && differences().equals(o.differences())
                    && sameTrace() == o.same()
                    && (first.is(a) && second.is(b) || first.is(b) && second.is(a));
        }

        @Override
        public String toString() {
            List<String> sides = new ArrayList<>();
            for (Entry e : List.of(first, second)) {
                sides.add("[" + e.trace() + "] " + e.declared() + ", " + e.end());
            }
            if (!first.exact().equals(second.exact()) && first.end().equals(second.end())) {
                sides.add("[] other class of a container");
            }
            sides.sort(null);
            return "table " + key.table() + ", " + key.process() + ", " + key.shown() + ": "
                    + String.join(" / ", sides);
        }
    }

    /**
     * @param pairs the entries of one key that differ: the inconsistencies of 4.6
     * @param suffixes entries of one key of table 1 that do not differ, but come after different actions since the
     *     declaration; by the text such a difference is never the first one
     * @param failures {@code process class events} for each trace that ends in a failure
     * @param seen the same with {@code x} and the number of executions, in which nothing can go on, that have it
     * @param counts the executions in which nothing can go on, as {@code complete/blocked/held}: held if a process has
     *     B events and has not ended; complete if all have ended, also by a failure
     * @param keys the numbers of keys of the two tables, as {@code t1/t2}
     * @param shared the number of keys with more than one entry
     * @param executions the number of executions in which nothing can go on
     */
    record Table(List<Pair> pairs, List<Pair> suffixes, Set<String> failures, List<String> seen, String counts,
                 String keys, long shared, long executions) {
        List<Pair> of(int table) {
            return pairs.stream().filter(p -> p.key().table() == table).toList();
        }
    }

    private static final int LIMIT = 200_000;

    static final String FINISHED = "finished";
    static final String ASSUME = "assume(false)";
    static final String FAILED = "failed";
    static final String UNDECLARED = "none";
    static final String NO_VALUE = "-";

    /** An execution: for each process the answers, their texts, and the sends. */
    private record Ex(List<List<Object>> got, List<List<String>> events, List<List<C5Oracle.Msg>> sends,
                      List<String> graph) {

        Ex with(int p, Object answer, String event, String inGraph) {
            List<List<Object>> g = new ArrayList<>(got);
            List<List<String>> e = new ArrayList<>(events);
            List<String> t = new ArrayList<>(graph);
            g.set(p, plus(got.get(p), answer));
            e.set(p, plus(events.get(p), event));
            t.set(p, graph.get(p) + " " + inGraph);
            List<List<C5Oracle.Msg>> s = new ArrayList<>();
            for (List<C5Oracle.Msg> l : sends) {
                List<C5Oracle.Msg> c = new ArrayList<>();
                for (C5Oracle.Msg m : l) {
                    C5Oracle.Msg k = new C5Oracle.Msg(m.dst, m.value, m.event);
                    k.read = m.read;
                    c.add(k);
                }
                s.add(c);
            }
            return new Ex(g, e, s, t);
        }

        private static <T> List<T> plus(List<T> l, T x) {
            List<T> r = new ArrayList<>(l);
            r.add(x);
            return r;
        }
    }

    private record Segment(String declared, Act act) {}

    private final C5Program program;
    private final C5Program.Env env;

    private C8Oracle(C5Program program) {
        this.program = program;
        this.env = C6Machine.env(program.processes().size());
    }

    static Table table(C5Program program, int bound) {
        return new C8Oracle(program).explore(bound);
    }

    // ---------------------------------------------------------------- texts

    static String declared(Object state) {
        return state == null ? "null" : C6Oracle.canon(state);
    }

    static String receive(boolean blocking) {
        return blocking ? "receive" : "tryReceive";
    }

    static String choice(int options) {
        return "choose " + options;
    }

    /** @param task the process of the send that was read; {@code event} its position there, from 0 */
    static String read(boolean blocking, long task, int event) {
        return (blocking ? "R" : "T") + task + "@" + event;
    }

    static String end(Act a) {
        if (a instanceof C5Program.Send s) {
            return C5Program.sendText(s.dst(), s.value());
        } else if (a instanceof C5Program.Recv r) {
            return receive(r.blocking());
        } else if (a instanceof C5Program.Choose c) {
            return choice(c.options());
        } else if (a instanceof C5Program.Assume) {
            return ASSUME;
        } else if (a instanceof C5Program.Fail f) {
            return FAILED;
        }
        return FINISHED;
    }

    private static String exact(Act a) {
        return a instanceof C5Program.Send s ? "S" + s.dst() + ":" + C6Oracle.canon(s.value()) : end(a);
    }

    // ---------------------------------------------------------------- the table

    private Segment after(int p, List<Object> got) {
        Act a = program.processes().get(p).next(env, List.copyOf(got));
        String declared = UNDECLARED;
        while (a instanceof C5Program.Declare d) {
            declared = declared(d.state());
            a = d.then();
        }
        if (a instanceof C5Program.Choose c && c.options() < 2) {
            throw new IllegalArgumentException("a choice with one option is no event");
        }
        return new Segment(declared, a);
    }

    private static String answer(Object o) {
        return o instanceof MpMessage ? C6Oracle.canon(o) : String.valueOf(o);
    }

    private static String said(Object o) {
        return o instanceof C5Program.Shown s ? s.text() : o instanceof Integer i ? i.toString() : NO_VALUE;
    }

    private String model(Act a) {
        return a instanceof C5Program.Send || a instanceof C5Program.Recv ? program.model().name() : "";
    }

    private Entry entry(int p, List<Object> got, List<String> events, StringBuilder key,
                        StringBuilder shown, List<String> said) {
        String anchor = "start";
        int from = 0;
        for (int j = got.size() - 1; j >= 0; j--) {
            String d = after(p, got.subList(0, j)).declared();
            if (!d.equals(UNDECLARED)) {
                anchor = d;
                from = j;
                break;
            }
        }
        shown.append(anchor).append(' ').append(got.size() - from);
        key.append('(').append(anchor);
        StringBuilder suffix = new StringBuilder();
        for (int i = from; i < got.size(); i++) {
            key.append(", ").append(answer(got.get(i)));
            said.add(said(got.get(i)));
            suffix.append(exact(after(p, got.subList(0, i)).act())).append(';');
        }
        key.append(')');
        Segment s = after(p, got);
        List<String> segments = new ArrayList<>();
        List<String> models = new ArrayList<>();
        List<String> values = new ArrayList<>();
        for (int j = 0; j < got.size(); j++) {
            Segment before = after(p, got.subList(0, j));
            segments.add(before.declared());
            models.add(model(before.act()));
            values.add(before.act() instanceof C5Program.Send x ? said(x.value()) : got.get(j) instanceof Integer
                    ? NO_VALUE : said(got.get(j)));
        }
        models.add(model(s.act()));
        return new Entry(String.join(" ", events), s.declared(), end(s.act()), exact(s.act()), suffix.toString(),
                segments, models, values, got.stream().map(C8Oracle::answer).toList().toString());
    }

    private Table explore(int bound) {
        int n = program.processes().size();
        List<List<Object>> got = new ArrayList<>();
        List<List<String>> events = new ArrayList<>();
        List<List<C5Oracle.Msg>> sends = new ArrayList<>();
        List<String> graph = new ArrayList<>();
        for (int p = 0; p < n; p++) {
            got.add(List.of());
            events.add(List.of());
            sends.add(List.of());
            graph.add("");
        }
        Tables tables = new Tables();
        long[] ends = new long[3];
        Set<String> traces = new HashSet<>();
        Set<List<String>> seen = new HashSet<>();
        Deque<Ex> open = new ArrayDeque<>();
        open.add(new Ex(got, events, sends, graph));
        seen.add(graph);
        while (!open.isEmpty()) {
            if (seen.size() > LIMIT) {
                throw new IllegalStateException("more than " + LIMIT + " executions");
            }
            Ex e = open.poll();
            boolean moves = false;
            boolean held = false;
            boolean ended = true;
            for (int p = 0; p < n; p++) {
                // One send position can have different messages, so the answers are needed as well.
                if (traces.add(p + " " + e.events.get(p) + e.got.get(p).stream().map(C8Oracle::answer).toList())) {
                    tables.add(p, e.got.get(p), e.events.get(p));
                }
                Act a = after(p, e.got.get(p)).act();
                boolean over = a instanceof C5Program.End || a instanceof C5Program.Fail;
                ended &= over;
                held |= !over && e.got.get(p).size() == bound;
                if (e.got.get(p).size() < bound) {
                    for (Ex x : steps(e, p, a)) {
                        moves = true;
                        if (seen.add(x.graph)) {
                            open.add(x);
                        }
                    }
                }
            }
            if (!moves) {
                ends[ended ? 0 : held ? 2 : 1]++;
                for (int p = 0; p < n; p++) {
                    tables.failure(p, e.got.get(p)).ifPresent(f -> tables.seen.merge(f, 1, Integer::sum));
                }
            }
        }
        return tables.compare(ends[0] + "/" + ends[1] + "/" + ends[2], ends[0] + ends[1] + ends[2]);
    }

    private final class Tables {
        private final Map<Key, List<Entry>> entries = new LinkedHashMap<>();
        private final Set<String> failures = new TreeSet<>();
        private final Map<String, Integer> seen = new TreeMap<>();

        private Optional<String> failure(int p, List<Object> got) {
            return after(p, got).act() instanceof C5Program.Fail f ? Optional.of(C5Program.task(p) + " "
                    + f.kind().thrown.getName() + " " + got.size()) : Optional.empty();
        }

        void add(int p, List<Object> got, List<String> events) {
            StringBuilder raw = new StringBuilder();
            StringBuilder shown = new StringBuilder();
            List<String> said = new ArrayList<>();
            Entry x = entry(p, got, events, raw, shown, said);
            long task = C5Program.task(p);
            entries.computeIfAbsent(new Key(1, task, shown.toString(), raw.toString(), said), k -> new ArrayList<>())
                    .add(x);
            if (!x.declared().equals(UNDECLARED)) {
                entries.computeIfAbsent(new Key(2, task, x.declared() + " 0", "", List.of()), k -> new ArrayList<>())
                        .add(x);
            }
            failure(p, got).ifPresent(failures::add);
        }

        Table compare(String counts, long executions) {
            List<Pair> pairs = new ArrayList<>();
            List<Pair> suffixes = new ArrayList<>();
            entries.forEach((k, l) -> {
                for (int i = 0; i < l.size(); i++) {
                    for (int j = i + 1; j < l.size(); j++) {
                        Entry a = l.get(i);
                        Entry b = l.get(j);
                        if (!a.exact().equals(b.exact()) || k.table() == 1 && !a.declared().equals(b.declared())) {
                            pairs.add(new Pair(k, a, b));
                        } else if (k.table() == 1 && !a.suffix().equals(b.suffix())) {
                            suffixes.add(new Pair(k, a, b));
                        }
                    }
                }
            });
            long first = entries.keySet().stream().filter(k -> k.table() == 1).count();
            List<String> times = seen.entrySet().stream().map(f -> f.getKey() + " x" + f.getValue()).toList();
            return new Table(pairs, suffixes, failures, times, counts, first + "/" + (entries.size() - first),
                    entries.values().stream().filter(l -> l.size() > 1).count(), executions);
        }
    }

    /**
     * The tables over <em>all</em> traces of a process up to a length: every answer that is possible for its action,
     * whether or not an execution gives it. A receive can get each of the messages that its guard accepts.
     */
    static Table closed(C5Program.Behaviour b, List<? extends MpMessage> messages, int length) {
        C8Oracle o = new C8Oracle(new C5Program("closed", CommunicationModel.ASYN, List.of(b)));
        Tables tables = o.new Tables();
        Deque<List<Object>> open = new ArrayDeque<>();
        open.add(List.of());
        while (!open.isEmpty()) {
            List<Object> got = open.poll();
            tables.add(0, got, got.stream().map(C8Oracle::answer).toList());
            if (got.size() < length) {
                answers(o.after(0, got).act(), messages).forEach(a -> open.add(Ex.plus(got, a)));
            }
        }
        return tables.compare("", 0);
    }

    static List<Object> answers(Act a, List<? extends MpMessage> messages) {
        List<Object> all = new ArrayList<>();
        if (a instanceof C5Program.Send) {
            all.add(C5Program.SENT);
        } else if (a instanceof C5Program.Choose c) {
            for (int i = 0; i < c.options(); i++) {
                all.add(i);
            }
        } else if (a instanceof C5Program.Recv r) {
            messages.stream().filter(r.guard()).forEach(all::add);
            if (!r.blocking()) {
                all.add(C5Program.BOTTOM);
            }
        }
        return all;
    }

    private List<Ex> steps(Ex e, int p, Act a) {
        List<Ex> out = new ArrayList<>();
        if (a instanceof C5Program.Send s) {
            String text = C5Program.sendText(s.dst(), s.value());
            Ex x = e.with(p, C5Program.SENT, text, text);
            x.sends.get(p).add(new C5Oracle.Msg(s.dst(), s.value(), e.got.get(p).size()));
            out.add(x);
        } else if (a instanceof C5Program.Choose c) {
            for (int i = 0; i < c.options(); i++) {
                String text = C5Program.choiceText(c.options(), i);
                out.add(e.with(p, i, text, text));
            }
        } else if (a instanceof C5Program.Recv r) {
            if (!r.blocking()) {
                out.add(e.with(p, C5Program.BOTTOM, C5Program.BOTTOM_TEXT, C5Program.BOTTOM_TEXT));
            }
            for (int[] s : C5Oracle.sources(e.sends, p, r.guard(), program.model())) {
                C5Oracle.Msg m = e.sends.get(s[0]).get(s[1]);
                Ex x = e.with(p, m.value, read(r.blocking(), C5Program.task(s[0]), m.event),
                        C5Program.readText(r.blocking(), s[0], s[1]));
                x.sends.get(s[0]).get(s[1]).read = true;
                out.add(x);
            }
        }
        return out;
    }

    /** The colliding pairs as texts, sorted. */
    static Set<String> texts(List<Pair> pairs) {
        Set<String> t = new TreeSet<>();
        pairs.forEach(p -> t.add(p.toString()));
        return t;
    }
}
