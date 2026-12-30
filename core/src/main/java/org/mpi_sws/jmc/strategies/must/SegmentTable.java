package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.state.LocalKey;
import org.mpi_sws.jmc.mp.state.ValueKey;
import org.mpi_sws.jmc.strategies.must.DeclarationCheck.Difference;
import org.mpi_sws.jmc.strategies.must.DeclarationCheck.End;
import org.mpi_sws.jmc.strategies.must.DeclarationCheck.Inconsistency;
import org.mpi_sws.jmc.strategies.must.DeclarationCheck.Table;
import org.mpi_sws.jmc.strategies.must.DeclarationCheck.Trace;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * The two tables of the bounded next-action consistency check (DESIGN-A 4.6). Table 1 maps a process and the raw key of
 * its trace to the last declaration and the end of the segment after that trace; it is never keyed by {@code κ⁺}, which
 * contains the declaration that is compared. Table 2 maps a process and the last declaration of a segment to its end.
 * Only complete segments may be given.
 *
 * <p>Comparing and storing are separate (DESIGN-A 4.8 (9)): {@link #compare} runs {@code equals} of messages and
 * declared states and changes nothing; {@link #install} calls no code of the program. So entries are kept by hash code.
 */
final class SegmentTable {

    /**
     * A complete segment.
     *
     * @param process the task id
     * @param role the role of the process
     * @param key the raw key of the trace before the segment, by anchor and answers ({@link PrefixKey#rawKey})
     * @param answers all answers of that trace
     * @param declaration the last declaration of the segment, or {@link Declaration#NONE}
     * @param end its end
     * @param trace gives the trace for a report; calls no code of the program
     */
    record Segment(long process, String role, LocalKey key, List<Object> answers, Declaration declaration, End end,
                   Supplier<Trace> trace) {

        /** An unknown declaration is no result. */
        Segment {
            if (declaration == Declaration.UNKNOWN) {
                throw new IllegalArgumentException("a segment that is not complete makes no entry");
            }
        }
    }

    /**
     * What comparing a segment gave.
     *
     * @param newKey whether table 1 has no entry for it
     * @param keyHash the hash code of its key in table 1
     * @param newDeclaration whether it declares a state and table 2 has no entry for it
     * @param declarationHash the hash code of its key in table 2
     * @param inconsistency the difference from an entry, or {@code null}; then the segment must not be installed
     */
    record Comparison(boolean newKey, int keyHash, boolean newDeclaration, int declarationHash,
                      Inconsistency inconsistency) {}

    /** An entry of a table with its key. */
    private record Row(long process, LocalKey key, List<Object> answers, Declaration declaration, End end,
                       Trace trace) {}

    private final Map<Integer, List<Row>> byTrace = new HashMap<>();
    private final Map<Integer, List<Row>> byDeclaration = new HashMap<>();
    private long keys;
    private long declarations;

    /** Compares a segment with the entries of both tables; runs code of the program and changes nothing. */
    Comparison compare(Segment s) {
        int keyHash = hash(s.process(), s.key());
        Row same = find(byTrace, keyHash, s.process(), s.key());
        if (same != null) {
            Set<Difference> differences = EnumSet.noneOf(Difference.class);
            if (!same.declaration().equals(s.declaration())) {
                differences.add(Difference.DECLARATION);
            }
            if (!same.end().equals(s.end())) {
                differences.add(Difference.END);
            }
            if (!differences.isEmpty()) {
                return new Comparison(false, keyHash, false, 0,
                        inconsistency(Table.TRACE, s.key(), differences, same, s));
            }
        }
        if (!s.declaration().isDeclared()) {
            return new Comparison(same == null, keyHash, false, 0, null);
        }
        LocalKey declared = declarationKey(s);
        int declarationHash = hash(s.process(), declared);
        Row before = find(byDeclaration, declarationHash, s.process(), declared);
        Inconsistency i = before == null || before.end().equals(s.end()) ? null
                : inconsistency(Table.DECLARATION, declared, EnumSet.of(Difference.END), before, s);
        return new Comparison(same == null, keyHash, before == null, declarationHash, i);
    }

    /** Stores a segment under the keys that are new; calls no code of the program. */
    void install(Segment s, Comparison c) {
        if (c.inconsistency() != null) {
            throw new IllegalArgumentException("a segment that differs from an entry");
        }
        if (!c.newKey() && !c.newDeclaration()) {
            return;
        }
        Trace trace = s.trace().get();
        if (c.newKey()) {
            byTrace.computeIfAbsent(c.keyHash(), h -> new ArrayList<>())
                    .add(new Row(s.process(), s.key(), s.answers(), s.declaration(), s.end(), trace));
            keys++;
        }
        if (c.newDeclaration()) {
            byDeclaration.computeIfAbsent(c.declarationHash(), h -> new ArrayList<>())
                    .add(new Row(s.process(), declarationKey(s), s.answers(), s.declaration(), s.end(), trace));
            declarations++;
        }
    }

    /** The number of entries of table 1. */
    long keys() {
        return keys;
    }

    /** The number of entries of table 2. */
    long declarations() {
        return declarations;
    }

    private static LocalKey declarationKey(Segment s) {
        return new LocalKey(s.declaration().state(), List.of(), null);
    }

    private static int hash(long process, LocalKey key) {
        return Objects.hash(process, key);
    }

    private static Row find(Map<Integer, List<Row>> table, int hash, long process, LocalKey key) {
        for (Row r : table.getOrDefault(hash, List.of())) {
            if (r.process() == process && r.key().equals(key)) {
                return r;
            }
        }
        return null;
    }

    /** The report of a difference; numbers its values, so it runs code of the program. */
    private static Inconsistency inconsistency(Table table, LocalKey key, Set<Difference> differences, Row first,
                                               Segment second) {
        ValueKey state = key.anchor() == PrefixKey.START ? null : (ValueKey) key.anchor();
        DeclarationCheck.Key reported = new DeclarationCheck.Key(state, key.suffix());
        Trace trace = second.trace().get();
        Numbers numbers = new Numbers();
        List<String> evidence = new ArrayList<>();
        evidence.add("vN is a declared state or message; equal numbers are equal values, different ones are not");
        evidence.add("key: state=" + (state == null ? "start" : numbers.of(state)) + " answers="
                + reported.answers().stream().map(x -> x instanceof ValueKey v ? numbers.of(v)
                : x instanceof Integer ? "index " + x : "none").toList());
        describe(evidence, numbers, "first", first.trace());
        describe(evidence, numbers, "second", trace);
        return new Inconsistency(second.process(), second.role(), table, reported, differences,
                first.answers().equals(second.answers()), first.trace(), trace, evidence);
    }

    /** Names values by numbers in the order in which they are asked for; compares them by {@code equals}. */
    private static final class Numbers {
        private final List<ValueKey> values = new ArrayList<>();

        String of(ValueKey value) {
            int i = values.indexOf(value);
            if (i < 0) {
                i = values.size();
                values.add(value);
            }
            return "v" + (i + 1);
        }

        String of(FailureRecord.Segment segment) {
            return segment.state() == null ? segment.toString() : of(segment.state());
        }
    }

    private static void describe(List<String> out, Numbers numbers, String name, Trace t) {
        out.add(name + ": execution=" + t.execution() + " events=" + t.events().size() + " initial="
                + numbers.of(t.initial()));
        for (int i = 0; i < t.events().size(); i++) {
            FailureRecord.Event e = t.events().get(i);
            ValueKey message = t.messages().get(i);
            out.add("  " + e.key().tid() + "." + e.key().idx() + " " + e.action()
                    + (message == null ? "" : " message=" + numbers.of(message)) + " after " + numbers.of(e.after()));
        }
        out.add("  segment: declaration=" + numbers.of(t.declaration()) + " end=" + t.end()
                + (t.end().message() == null ? "" : " message=" + numbers.of(t.end().message())));
    }
}
