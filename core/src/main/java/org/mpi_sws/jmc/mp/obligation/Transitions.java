package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.symbolic.SymBool;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the code of the processes did in all executions of one run of the layer, to find code that is no function.
 *
 * <p>By TS.md, Definition 1, the operation is a function of the state, and the next state is one of the state and the
 * answer, for the program alone: templates, budgets and executions do not occur in them. With symbolic data the code
 * learns something more only from its conditions. So what a call does next, a condition or its result, is determined by
 * the process, the method, the state, the answer, and the conditions of this call so far with their outcomes. That is
 * the key. Equality is that of the terms, which is by structure.
 */
final class Transitions {

    /** The default bound on the entries. */
    static final int LIMIT = 1 << 18;

    private record Key(String process, String method, State state, Value answer,
                       List<MpLabel.Constraint> conditions) {}

    /** To the next condition ({@link SymBool}) or to the result ({@link State} or {@link Operation}). */
    private final Map<Key, Object> seen = new HashMap<>();
    private final int limit;

    Transitions(int limit) {
        this.limit = limit;
    }

    /**
     * Compares the calls of a process in an execution with all earlier ones, and keeps them.
     *
     * @param process its name
     * @param calls its calls in order
     * @param conditions its conditions in the graph, in order
     * @throws Stopped if two calls differ, or if the table is full: then nothing more would be found
     */
    void add(String process, List<Slot.Call> calls, List<MpLabel.Constraint> conditions) throws Stopped {
        int used = 0;
        for (Slot.Call c : calls) {
            int from = used;
            for (SymBool raised : c.conditions()) {
                if (used == conditions.size() || !conditions.get(used).formula().equals(raised)) {
                    throw new Stopped(Answer.INTERNAL_ERROR, "the condition " + raised + " of process " + process
                            + " is not in the graph");
                }
                add(new Key(process, c.method(), c.state(), c.answer(), List.copyOf(conditions.subList(from, used))),
                        raised);
                used++;
            }
            add(new Key(process, c.method(), c.state(), c.answer(), List.copyOf(conditions.subList(from, used))),
                    c.result());
        }
        if (used != conditions.size()) {
            throw new Stopped(Answer.INTERNAL_ERROR, "process " + process + " has a condition that no call has raised");
        }
    }

    private void add(Key key, Object does) throws Stopped {
        Object before = seen.get(key);
        if (before == null) {
            if (seen.size() >= limit) {
                throw new Stopped(Answer.UNKNOWN, "the table of the results of operation and next is full (" + limit
                        + " entries); whether the code of the processes is deterministic could not be checked further");
            }
            seen.put(key, does);
        } else if (!before.equals(does)) {
            throw new Stopped(Answer.UNSUPPORTED, "process " + key.process() + ": the transition function is not a"
                    + " function: " + key.method() + " in the state " + key.state()
                    + (key.answer() == null ? "" : " with the answer " + key.answer())
                    + (key.conditions().isEmpty() ? "" : " after the conditions " + key.conditions()) + " gave "
                    + text(before) + " in one call and " + text(does) + " in another");
        }
    }

    private static String text(Object does) {
        return does instanceof SymBool ? "the condition " + does : does.toString();
    }
}
