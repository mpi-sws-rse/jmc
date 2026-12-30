package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymInt;

import java.math.BigInteger;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.SortedMap;

/**
 * An execution for which an obligation does not hold: a counterexample to induction. It starts in the instance of the
 * template that {@link #values} gives, which may be unreachable, so it is no bug of the program.
 *
 * @param kind what does not hold
 * @param length the number of events of the processes
 * @param values a value of each parameter of the template
 * @param start the states of the template
 * @param startMessages the messages in flight of the template
 * @param fragment the events in the order of the exploration, first those of the environment
 * @param path the conditions with their outcomes, as text
 * @param endStates the states at the end
 * @param endMessages the messages in flight at the end
 * @param message the text of the failed assertion, or {@code null}
 */
public record Counterexample(Kind kind, int length, SortedMap<String, BigInteger> values, Map<String, State> start,
                             List<InFlight> startMessages, List<Step> fragment, List<String> path,
                             Map<String, State> endStates, List<InFlight> endMessages, String message) {

    /** What does not hold. */
    public enum Kind {
        /** A process is in the state {@code err}. */
        ERROR_STATE,
        /** No template has the shape of the end: other control points or other messages. */
        NO_SHAPE_MATCH,
        /** Templates have the shape of the end, but for these values their constraints or relations do not hold. */
        NOT_ENTAILED
    }

    @Override
    public String toString() {
        Map<String, SymInt> terms = new HashMap<>();
        values.forEach((x, v) -> terms.put(x, SymInt.of(v)));
        Terms.Substitution at = new Terms.Substitution(terms);
        StringBuilder out = new StringBuilder("counterexample to induction (")
                .append(switch (kind) {
                    case ERROR_STATE -> "a failed assertion" + (message == null ? "" : ": " + message);
                    case NO_SHAPE_MATCH -> "no template has the shape of the end";
                    case NOT_ENTAILED -> "the end is in no template";
                })
                .append(", length ").append(length)
                .append("). The start may be unreachable: this is no bug of the program")
                .append("\n    values: ").append(values)
                .append("\n    start:  ").append(configuration(start, startMessages, at));
        fragment.forEach(s -> out.append("\n    event:  ").append(s.with(at)));
        path.forEach(c -> out.append("\n    path:   ").append(c));
        return out.append("\n    end:    ").append(configuration(endStates, endMessages, at)).toString();
    }

    private static String configuration(Map<String, State> states, List<InFlight> messages, Terms.Substitution at) {
        StringBuilder out = new StringBuilder();
        states.forEach((t, s) -> out.append(t).append(" in ").append(at.in(s)).append("; "));
        return out.append("in flight ").append(messages.stream().map(at::in).toList()).toString();
    }
}
