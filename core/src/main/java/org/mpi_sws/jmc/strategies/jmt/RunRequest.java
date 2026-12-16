package org.mpi_sws.jmc.strategies.jmt;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * What the runs of one search have to produce: the executions in which given reads (the
 * <em>pinned</em> reads) read given writes with given values and do not happen after them.
 *
 * <p>Without a base execution, the pinned reads are exactly the reads whose source does not
 * happen before them. With a base execution the search looks for its <em>extensions</em>: in
 * addition, at least one further read of the base outside the committed set is pinned, by
 * choice, to a write of the base with the value it has there, and every committed write keeps
 * its value of the base.
 */
final class RunRequest {

    /** A pin: the write read and the value read. */
    static final class Pin {
        final ActionKey source;
        final Object value;

        /** A name of the value that is the same in every run. */
        final String name;

        Pin(ActionKey source, Object value, String name) {
            this.source = source;
            this.value = value;
            this.name = name;
        }
    }

    /** For each pinned read, its pin. */
    final Map<ActionKey, Pin> pins;

    /** The execution to extend, or {@code null}. */
    final KeyedExecution base;

    /** With a base: the actions whose reads keep their sources and whose writes keep values. */
    final Set<ActionKey> committed;

    RunRequest(Map<ActionKey, Pin> pins, KeyedExecution base, Set<ActionKey> committed) {
        this.pins = pins;
        this.base = base;
        this.committed = committed;
    }

    /** The pins of an execution: its unjustified reads with their sources and values. */
    static Map<ActionKey, Pin> pinsOf(KeyedExecution e) {
        Map<ActionKey, Pin> pins = new TreeMap<>();
        for (ActionKey r : e.unjustified) {
            pins.put(r, new Pin(e.source.get(r), e.valueRead.get(r), e.valueName.get(r)));
        }
        return pins;
    }
}
