package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * Whether a configuration with symbolic data is an instance of a template (TS.md, Definition 6). For each bijection of
 * the messages that keeps destination and shape there is one condition over the parameters of the configuration; the
 * configuration is an instance for exactly the values that satisfy one of them (Lemma 3). The parameters of the
 * template are eliminated: each is a whole component, so the equations fix it.
 */
final class Matcher {

    private Matcher() {}

    /**
     * The number of shape matches; 0 if there is none.
     *
     * @return the number, or {@link Long#MAX_VALUE} if it is larger
     */
    static long count(Map<String, State> states, Collection<InFlight> messages, Template t) {
        List<List<List<InFlight>>> groups = groups(states, List.copyOf(messages), t);
        if (groups == null) {
            return 0;
        }
        long n = 1;
        for (List<List<InFlight>> g : groups) {
            for (int i = 2; i <= g.get(0).size(); i++) {
                if (n > Long.MAX_VALUE / i) {
                    return Long.MAX_VALUE;
                }
                n *= i;
            }
        }
        return n;
    }

    /** One condition for each shape match, in terms of the parameters of the configuration; empty if there is none. */
    static List<SymBool> conditions(Map<String, State> states, Collection<InFlight> messages, Template t) {
        List<List<List<InFlight>>> groups = groups(states, List.copyOf(messages), t);
        if (groups == null) {
            return List.of();
        }
        List<SymInt[]> pairs = new ArrayList<>();
        t.states().forEach((process, s) -> pair(s.data(), states.get(process).data(), pairs));
        List<SymBool> out = new ArrayList<>();
        extend(t, groups, 0, new ArrayList<>(), pairs, out);
        return out;
    }

    /**
     * The messages by shape: for each shape those of the template and those of the configuration. {@code null} if the
     * shapes of the states differ or a shape does not occur equally often.
     */
    private static List<List<List<InFlight>>> groups(Map<String, State> states, List<InFlight> messages, Template t) {
        if (!states.keySet().equals(t.states().keySet()) || messages.size() != t.pending().size()) {
            return null;
        }
        for (Map.Entry<String, State> e : states.entrySet()) {
            if (!e.getValue().sameShape(t.states().get(e.getKey()))) {
                return null;
            }
        }
        List<InFlight> left = new ArrayList<>(t.pending());
        List<List<List<InFlight>>> groups = new ArrayList<>();
        while (!left.isEmpty()) {
            InFlight first = left.get(0);
            List<InFlight> ofTemplate = left.stream().filter(first::sameShape).toList();
            List<InFlight> ofEnd = messages.stream().filter(first::sameShape).toList();
            if (ofTemplate.size() != ofEnd.size()) {
                return null;
            }
            groups.add(List.of(ofTemplate, ofEnd));
            left.removeIf(first::sameShape);
        }
        return groups;
    }

    /** Goes through the bijections of group {@code g} and the following ones. */
    private static void extend(Template t, List<List<List<InFlight>>> groups, int g, List<Integer> used,
                               List<SymInt[]> pairs, List<SymBool> out) {
        if (g == groups.size()) {
            out.add(condition(t, pairs));
            return;
        }
        List<InFlight> ofTemplate = groups.get(g).get(0);
        List<InFlight> ofEnd = groups.get(g).get(1);
        if (used.size() == ofTemplate.size()) {
            extend(t, groups, g + 1, new ArrayList<>(), pairs, out);
            return;
        }
        for (int i = 0; i < ofEnd.size(); i++) {
            if (!used.contains(i)) {
                int before = pairs.size();
                pair(ofTemplate.get(used.size()).value().data(), ofEnd.get(i).value().data(), pairs);
                used.add(i);
                extend(t, groups, g, used, pairs, out);
                used.remove(used.size() - 1);
                pairs.subList(before, pairs.size()).clear();
            }
        }
    }

    private static void pair(List<SymInt> ofTemplate, List<SymInt> ofEnd, List<SymInt[]> pairs) {
        for (int i = 0; i < ofTemplate.size(); i++) {
            pairs.add(new SymInt[] {ofTemplate.get(i), ofEnd.get(i)});
        }
    }

    /** Some values of the parameters of the template satisfy its constraint and the equations of the pairs. */
    private static SymBool condition(Template t, List<SymInt[]> pairs) {
        Map<String, SymInt> values = new HashMap<>();
        for (SymInt[] p : pairs) {
            if (p[0].kind() == SymInt.Kind.VARIABLE) {
                values.putIfAbsent(p[0].name(), p[1]);
            }
        }
        if (!values.keySet().containsAll(t.parameters())) {
            throw new IllegalStateException("template " + t.name() + " has a parameter that is no whole component");
        }
        Terms.Substitution to = new Terms.Substitution(values);
        SymBool all = to.in(t.constraint());
        for (SymInt[] p : pairs) {
            SymInt a = to.in(p[0]);
            if (!a.equals(p[1])) {
                all = all.and(a.eq(p[1]));
            }
        }
        return all;
    }

    /** The disjunction, balanced; false for none. */
    static SymBool anyOf(List<SymBool> conditions) {
        if (conditions.isEmpty()) {
            return SymBool.of(false);
        }
        List<SymBool> level = new ArrayList<>(new LinkedHashSet<>(conditions));
        while (level.size() > 1) {
            List<SymBool> next = new ArrayList<>();
            for (int i = 0; i < level.size(); i += 2) {
                next.add(i + 1 < level.size() ? level.get(i).or(level.get(i + 1)) : level.get(i));
            }
            level = next;
        }
        return level.get(0);
    }
}
