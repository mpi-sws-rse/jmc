package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * The only place of the commit-8 tests with a name that DESIGN-A.md 4.6 does not fix: {@code
 * CutoffRun.checkDeclarations} and all parts of {@link DeclarationCheck}. They are taken from the signatures and the
 * Javadoc; no expectation comes from there. A name that is gone does not compile, or fails here.
 *
 * <p>Assumed: {@code first} and {@code second} have all events of the process from the first one on; {@code
 * Truncated.events} and {@code Failure.events} count the events of the process; {@code Failure.executions} counts each
 * execution in which the failure is met again; the elements of {@code Key.answers} are the index of a choice, the
 * {@link ValueKey} of a message received, and another object for a send and for a receive that read nothing; the exit
 * codes are 40 for NONE_FOUND, 41 for INCONSISTENT, 42 for INCOMPLETE; and the table is searched by the class {@code
 * SegmentTable}. Of the printed text, assumed: a value is {@code vN}; the key is one line that begins with {@code
 * key:}; each entry begins with {@code first:} or {@code second:} and ends with a line {@code segment:}; in a line of
 * an event the message comes before the declaration.
 */
final class C8Adapter {

    private C8Adapter() {}

    /** The results of 4.6. */
    enum Kind { INCONSISTENT, NONE_FOUND, INCOMPLETE }

    /**
     * One of the two entries of a report, in the words of {@link C8Oracle}.
     *
     * @param trace the events of the process
     * @param declared the last declaration of the segment after them, or {@code none}
     * @param end what ended the segment
     * @param segments the last declaration of each earlier segment, the one before the first event first
     * @param models the communication model of each event and of the end; empty for a choice and an end of the process
     * @param last the declaration kept in the last event, or before the first one; the compared segment
     * @param values the message of each event, sent or read, as a text; {@code -} without one
     * @param execution the number of the execution
     */
    record Side(String trace, String declared, String end, List<String> segments, List<String> models, String last,
                List<String> values, long execution) {}

    /**
     * What the check says.
     *
     * @param reason of an INCOMPLETE, else empty
     * @param table 1 or 2, the table of the report; 0 without one
     * @param process the process of the report, or 0
     * @param key the declared state of the key, or {@code start}, and the number of answers; empty without a report
     * @param answers the answers of the key: an index, the text of a message, or {@code -}
     * @param role the role of the process of the report
     * @param differences the parts in which the report says that the entries differ: DECLARATION, END
     * @param same whether the report says that both traces have the same answers from the start
     * @param printed the values of the report in the order in which they are to be printed
     * @param sides the two entries of the report; empty without one
     * @param truncated {@code process events} for each segment reported as truncated: the number of events before it
     * @param failures {@code process class events} for each different failure listed
     * @param seen the same, with {@code x} and the number of executions with this failure
     * @param counts the terminal executions, as {@code complete/blocked/held}
     * @param keys the numbers of the entries of table 1 and 2, as {@code t1/t2}
     * @param missing what the certificate misses
     * @param text everything that is printed for the user
     */
    record Out(Kind kind, String reason, int bound, int table, long process, String key, List<String> answers,
               String role, Set<String> differences, boolean same, List<ValueKey> printed, List<Side> sides,
               List<String> truncated, List<String> failures, List<String> seen, String counts, String keys,
               List<String> missing, String text) {}

    /** Runs the check. Every process is held after {@code bound} events of its own. */
    static Out check(Runnable init, int bound, C6Oracle.Mode mode, CutoffRun.Options options) {
        return out(mode == C6Oracle.Mode.DECLARED ? CutoffRun.checkDeclarations(init, options, bound)
                : CutoffRun.checkDeclarations(init, options, bound, control -> new MustStrategy(control, KeyMode.RAW)));
    }

    /** What a test does around the calls of the engine. */
    interface Around {
        default void before(String method, CutoffEngine real, RunControl control) {}

        default void after(String method, CutoffEngine real, RunControl control) {}
    }

    /** Runs the check with the usual engine, and does something before and after each call of it. */
    static Out check(Runnable init, int bound, CutoffRun.Options options, Around around) {
        return out(CutoffRun.checkDeclarations(init, options, bound, control -> {
            CutoffEngine real = C5Adapter.engine(control);
            return (CutoffEngine) Proxy.newProxyInstance(CutoffEngine.class.getClassLoader(),
                    new Class<?>[] {CutoffEngine.class}, (proxy, method, args) -> {
                        around.before(method.getName(), real, control);
                        try {
                            return method.invoke(real, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        } finally {
                            around.after(method.getName(), real, control);
                        }
                    });
        }));
    }

    /** The check with the usual engine, for a program that needs its control. */
    static Out check(Runnable init, int bound, CutoffRun.Options options, Consumer<RunControl> made) {
        return out(CutoffRun.checkDeclarations(init, options, bound, control -> {
            made.accept(control);
            return C5Adapter.engine(control);
        }));
    }

    /** Runs the check, and lets the tool print the result and end the JVM. Does not return. */
    static void checkAndHalt(Runnable init, int bound, CutoffRun.Options options) {
        CutoffRun.reportAndHalt(CutoffRun.checkDeclarations(init, options, bound));
    }

    /** The same for a cutoff run. */
    static void runAndHalt(Runnable init, CutoffRun.Options options) {
        CutoffRun.reportAndHalt(CutoffRun.run(init, options));
    }

    /** What is printed with each result. */
    static List<String> assumptions() {
        return DeclarationCheck.ASSUMPTIONS.lines().toList();
    }

    /** Damages the control: a segment of the process has begun and does not end. */
    @SuppressWarnings("unchecked")
    static void leaveOpen(RunControl control, long process) {
        try {
            Field open = RunControl.class.getDeclaredField("open");
            open.setAccessible(true);
            ((Map<Long, Object>) open.get(control)).put(process, new DeclarationCheck.Truncated(process, 1, 0));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("C8Adapter: reconcile RunControl.open", e);
        }
    }

    /** The key, then for each entry the first declaration, message and declaration of each event, and the segment. */
    private static List<ValueKey> printed(DeclarationCheck.Inconsistency i) {
        List<ValueKey> all = new ArrayList<>();
        all.add(i.key().state());
        i.key().answers().forEach(a -> all.add(a instanceof ValueKey k ? k : null));
        for (DeclarationCheck.Trace t : List.of(i.first(), i.second())) {
            all.add(declared(t.initial()));
            for (int e = 0; e < t.events().size(); e++) {
                all.add(t.messages().get(e));
                all.add(declared(t.events().get(e).after()));
            }
            all.add(declared(t.declaration()));
            all.add(t.end().message());
        }
        all.removeIf(Objects::isNull);
        return all;
    }

    private static ValueKey declared(FailureRecord.Segment s) {
        return s.known() == FailureRecord.Known.DECLARED ? s.state() : null;
    }

    static int exitCode(Kind kind) {
        return switch (kind) {
            case NONE_FOUND -> 40;
            case INCONSISTENT -> 41;
            case INCOMPLETE -> 42;
        };
    }

    /** Whether the calling thread is inside a use of the tables. */
    static boolean onTable() {
        return StackWalker.getInstance().walk(s -> s.anyMatch(f -> f.getClassName().startsWith(
                SegmentTable.class.getName())));
    }

    private static Out out(DeclarationCheck c) {
        DeclarationCheck.Inconsistency i = c.inconsistency();
        List<Side> sides = i == null ? List.of() : List.of(side(i.first()), side(i.second()));
        Kind kind = switch (c.outcome()) {
            case INCONSISTENT -> Kind.INCONSISTENT;
            case NONE_FOUND -> Kind.NONE_FOUND;
            case INCOMPLETE -> Kind.INCOMPLETE;
        };
        return new Out(kind, c.stop() == null ? "" : c.stop().reason().name(), c.bound(),
                i == null ? 0 : i.table() == DeclarationCheck.Table.TRACE ? 1 : 2, i == null ? 0 : i.process(),
                i == null ? "" : (i.key().state() == null ? "start" : state(i.key().state())) + " "
                        + i.key().answers().size(),
                i == null ? List.of() : i.key().answers().stream().map(C8Adapter::answer).toList(),
                i == null ? "" : i.role(),
                i == null ? Set.of() : new TreeSet<>(i.differences().stream().map(Enum::name).toList()),
                i != null && i.sameTrace(), i == null ? List.of() : printed(i), sides,
                c.truncated().stream().map(t -> t.process() + " " + t.events()).sorted().toList(),
                c.failures().stream().map(f -> f.process() + " " + f.failureClass() + " " + f.events()).sorted()
                        .toList(),
                c.failures().stream().map(f -> f.process() + " " + f.failureClass() + " " + f.events() + " x"
                        + f.executions()).sorted().toList(), c.complete() + "/" + c.blocked() + "/" + c.held(),
                c.keys() + "/" + c.declarations(), c.certificate().missing(), String.join("\n", c.lines()));
    }

    static Set<Integer> exitCodes() {
        Set<Integer> codes = new TreeSet<>();
        for (DeclarationCheck.Outcome o : DeclarationCheck.Outcome.values()) {
            codes.add(CutoffRun.exitCode(o));
        }
        return codes;
    }

    private static Side side(DeclarationCheck.Trace t) {
        List<String> events = new ArrayList<>();
        for (FailureRecord.Event e : t.events()) {
            if (e.label() instanceof MpLabel.Send s) {
                events.add(C5Program.sendText((int) s.dst().raw() - 2, s.value()));
            } else if (e.label() instanceof MpLabel.Nondet n) {
                events.add(C5Program.choiceText(n.optionCount(), n.chosen()));
            } else if (e.label() instanceof MpLabel.Recv r) {
                events.add(e.source() == null ? e.bottom() ? C5Program.BOTTOM_TEXT : "unanswered"
                        : C8Oracle.read(r.blocking(), e.source().tid(), (int) e.source().idx()));
            } else {
                events.add("unexpected " + e.label().getClass().getSimpleName());
            }
        }
        List<String> segments = new ArrayList<>(List.of(segment(t.initial())));
        List<String> models = new ArrayList<>();
        for (FailureRecord.Event e : t.events()) {
            segments.add(segment(e.after()));
            models.add(e.label() instanceof MpLabel.Send s ? s.model().name()
                    : e.label() instanceof MpLabel.Recv r ? r.model().name() : "");
        }
        models.add(t.end().model() == null ? "" : t.end().model().name());
        String last = segments.remove(segments.size() - 1);
        return new Side(String.join(" ", events), segment(t.declaration()), end(t.end()), segments, models, last,
                t.messages().stream().map(k -> k == null ? C8Oracle.NO_VALUE : message(k)).toList(), t.execution());
    }

    private static String answer(Object o) {
        return o instanceof ValueKey k ? message(k) : o instanceof Integer i ? i.toString() : C8Oracle.NO_VALUE;
    }

    private static String segment(FailureRecord.Segment s) {
        return switch (s.known()) {
            case UNKNOWN -> "unknown";
            case NONE -> C8Oracle.UNDECLARED;
            case DECLARED -> state(s.state());
        };
    }

    private static String end(DeclarationCheck.End e) {
        return switch (e.kind()) {
            case SEND -> "S" + (e.destination() - 2) + ":" + message(e.message());
            case RECEIVE -> C8Oracle.receive(e.blocking());
            case CHOICE -> C8Oracle.choice(e.options());
            case ASSUME_FALSE -> C8Oracle.ASSUME;
            case FINISHED -> C8Oracle.FINISHED;
            case FAILED -> C8Oracle.FAILED;
        };
    }

    static final String NO_MESSAGE = "a message of no program";

    /** For random programs: all messages that a program can send, with their texts. */
    static final Map<ValueKey, String> KNOWN = new HashMap<>();

    /** Which of the messages of the programs has this key. */
    private static String message(ValueKey key) {
        String known = KNOWN.get(key);
        if (known != null) {
            return known;
        }
        for (int n = 0; n < 20; n++) {
            if (ValueKey.of(C5Program.msg(n)).equals(key)) {
                return C5Program.msg(n).text();
            }
        }
        for (C8Programs.Word w : C8Programs.WORDS) {
            if (ValueKey.of(w).equals(key)) {
                return w.text();
            }
        }
        return NO_MESSAGE;
    }

    /** Which of the states of the programs has this key. */
    private static String state(ValueKey key) {
        for (Object s : C8Programs.states()) {
            if (ValueKey.of(s).equals(key)) {
                return C8Oracle.declared(s);
            }
        }
        return "a state of no program";
    }
}
