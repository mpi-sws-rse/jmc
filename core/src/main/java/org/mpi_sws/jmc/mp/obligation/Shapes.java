package org.mpi_sws.jmc.mp.obligation;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * What the shapes seen so far determine, for one run of the layer: the number of data of each control point and kind,
 * and the operation of each control point (TS.md, Definition 3). Each method returns what contradicts it, or
 * {@code null}.
 */
final class Shapes {

    private final Map<List<String>, Integer> sizes = new HashMap<>();
    private final Map<List<String>, Object> operations = new HashMap<>();

    synchronized String state(String process, State s) {
        Integer n = sizes.putIfAbsent(List.of("state", process, s.control()), s.data().size());
        return n == null || n == s.data().size() ? null : "the control point " + s.control() + " of process " + process
                + " has " + n + " data in one place and " + s.data().size() + " in another";
    }

    synchronized String value(Value v) {
        Integer n = sizes.putIfAbsent(List.of("value", v.kind()), v.data().size());
        return n == null || n == v.data().size() ? null : "the kind " + v.kind() + " has " + n
                + " data in one place and " + v.data().size() + " in another";
    }

    synchronized String operation(String process, State s, Operation op) {
        Object shape = op instanceof Operation.Send send ? List.of(send.to(), send.value().kind()) : op;
        Object before = operations.putIfAbsent(List.of(process, s.control()), shape);
        return before == null || before.equals(shape) ? null : "the control point " + s.control() + " of process "
                + process + " has two operations, " + before + " and " + shape
                + "; the operation may depend on the control point only";
    }
}
