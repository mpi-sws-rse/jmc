package org.mpi_sws.jmc.strategies.must.split;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The distinct summary lines of a split run, merged as each result is committed.
 *
 * <p>Lines are identified by their text without the trailing {@code ,"n":<k>} member; the multiplicities of one
 * identity are summed. {@link #lines()} lists the identities in the order of their first occurrence in the sequential
 * pre-order (the root, then items {@code N − 1} … {@code 0}, each followed by its children, highest index first), so
 * the result does not depend on the order in which results were committed. Each identity keeps the position of its
 * earliest occurrence seen so far: the address of the result and the line's index in it.
 */
final class SummaryMerge {
    private static final Pattern N_SUFFIX = Pattern.compile(",\"n\":(\\d+)}$");

    /** An identity's summed multiplicity and the position of its earliest occurrence; {@code at} null for the root. */
    private static final class Entry {
        List<Integer> at;
        int index;
        int n;

        Entry(List<Integer> at, int index, int n) {
            this.at = at;
            this.index = index;
            this.n = n;
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();

    /** The number of distinct identities so far. */
    int size() {
        return entries.size();
    }

    /** A result's summary lines, parsed: each line's identity and multiplicity, in the result's order. */
    record Parsed(String[] ids, int[] ns) {}

    /**
     * Parses a result's summary lines without merging them.
     *
     * @param lines the result's summary lines, in its order
     * @return the parsed lines
     * @throws IllegalArgumentException with the first malformed line's reason
     */
    static Parsed parse(List<String> lines) {
        String[] ids = new String[lines.size()];
        int[] ns = new int[lines.size()];
        for (int i = 0; i < ids.length; i++) {
            String line = lines.get(i);
            Matcher m = N_SUFFIX.matcher(line);
            if (!m.find()) {
                throw new IllegalArgumentException("summary line without a multiplicity: " + line);
            }
            try {
                ns[i] = Integer.parseInt(m.group(1));
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("summary line with a multiplicity out of range: " + line);
            }
            ids[i] = line.substring(0, m.start());
        }
        return new Parsed(ids, ns);
    }

    /**
     * Merges the root's lines, or a committed result's lines.
     *
     * @param at the result's address, {@code null} for the root
     * @param lines the result's summary lines, in its order
     * @return {@code null} if merged, else the first malformed line's reason; nothing is merged then
     */
    String add(List<Integer> at, List<String> lines) {
        Parsed p;
        try {
            p = parse(lines);
        } catch (IllegalArgumentException e) {
            return e.getMessage();
        }
        add(at, p);
        return null;
    }

    /**
     * Merges lines already parsed by {@link #parse}.
     *
     * @param at the result's address, {@code null} for the root
     * @param p the result's parsed lines
     */
    void add(List<Integer> at, Parsed p) {
        String[] ids = p.ids();
        int[] ns = p.ns();
        for (int i = 0; i < ids.length; i++) {
            Entry e = entries.get(ids[i]);
            if (e == null) {
                entries.put(ids[i], new Entry(at, i, ns[i]));
                continue;
            }
            e.n += ns[i];
            if (before(at, i, e.at, e.index)) {
                e.at = at;
                e.index = i;
            }
        }
    }

    /** The merged lines, {@code <identity>,"n":<sum>}, in the order of first occurrence in the pre-order. */
    List<String> lines() {
        List<Map.Entry<String, Entry>> list = new ArrayList<>(entries.entrySet());
        list.sort((x, y) -> before(x.getValue().at, x.getValue().index, y.getValue().at, y.getValue().index) ? -1
                : before(y.getValue().at, y.getValue().index, x.getValue().at, x.getValue().index) ? 1 : 0);
        List<String> out = new ArrayList<>(list.size());
        for (Map.Entry<String, Entry> e : list) {
            out.add(e.getKey() + ",\"n\":" + e.getValue().n + "}");
        }
        return out;
    }

    /** Whether position (a, i) comes strictly before (b, j) in the sequential pre-order; a null address is the root. */
    static boolean before(List<Integer> a, int i, List<Integer> b, int j) {
        int c = compareAddresses(a, b);
        return c < 0 || (c == 0 && i < j);
    }

    /**
     * The pre-order of two addresses: the root first; a parent before its children; siblings highest index first.
     */
    static int compareAddresses(List<Integer> a, List<Integer> b) {
        if (a == null || b == null) {
            return a == b ? 0 : a == null ? -1 : 1;
        }
        int k = Math.min(a.size(), b.size());
        for (int d = 0; d < k; d++) {
            int x = a.get(d);
            int y = b.get(d);
            if (x != y) {
                return x > y ? -1 : 1;
            }
        }
        return Integer.compare(a.size(), b.size());
    }
}
