package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.symbolic.SymBool;

import java.util.ArrayList;
import java.util.List;

/**
 * What one process has done in one iteration. Main makes it before any process starts; the process writes it, and the
 * check at the end of the iteration reads it. A thread of an ended iteration can write only to the slot of its own.
 */
final class Slot {

    /** Where the process stands. */
    enum Phase {
        /** Before its first operation, or between a computation and the next operation. */
        READY,
        /** At an operation that has no answer yet. */
        WAITING,
        /** In the computation after an answer. */
        COMPUTING,
        /** Its budget is used up, or its state has no operation. */
        DONE
    }

    /** An operation with its answer. */
    record Performed(Operation operation, Value answer) {}

    /**
     * A call of the code of the process, the first of two.
     *
     * @param method {@code operation} or {@code next}
     * @param state its argument
     * @param answer the other argument of {@code next}; {@code null} for {@code operation}
     * @param conditions the conditions it raised, in order
     * @param result what it returned; {@link State#ERR} for a failed assertion of {@code next}
     */
    record Call(String method, State state, Value answer, List<SymBool> conditions, Object result) {}

    /** The slot of the process that runs on this thread. */
    static final ThreadLocal<Slot> CURRENT = new ThreadLocal<>();

    private State state;
    private Phase phase = Phase.READY;
    private Operation waiting;
    private final List<Performed> performed = new ArrayList<>();
    private final List<Call> calls = new ArrayList<>();
    private List<SymBool> conditions = new ArrayList<>();
    private int events;
    private String assertion;
    private String unsupported;
    private boolean linkageError;

    Slot(State start) {
        state = start;
    }

    synchronized void waitsAt(Operation operation) {
        waiting = operation;
        phase = Phase.WAITING;
    }

    synchronized void answered(Value answer) {
        performed.add(new Performed(waiting, answer));
        waiting = null;
        phase = Phase.COMPUTING;
    }

    synchronized void reached(State next) {
        state = next;
        phase = Phase.READY;
    }

    synchronized void done() {
        phase = Phase.DONE;
    }

    synchronized void assertionFailed(String message) {
        assertion = message;
    }

    /** Records why the process is outside the fragment; replaces what was recorded before. */
    synchronized void unsupported(String why) {
        unsupported = why;
    }

    synchronized String unsupported() {
        return unsupported;
    }

    /** The code of the process threw an error of the JVM about a class. */
    synchronized void linkageError() {
        linkageError = true;
    }

    synchronized boolean hadLinkageError() {
        return linkageError;
    }

    /** The process raised an event. */
    synchronized void event() {
        events++;
    }

    /** The number of events that the process has raised. */
    synchronized int events() {
        return events;
    }

    /** A condition was raised in the current call. */
    synchronized void condition(SymBool formula) {
        conditions.add(formula);
    }

    /** The current call has ended, and the next one begins without conditions. */
    synchronized void returned(String method, State argument, Value answer, Object result) {
        calls.add(new Call(method, argument, answer, List.copyOf(conditions), result));
        conditions = new ArrayList<>();
    }

    synchronized List<Call> calls() {
        return List.copyOf(calls);
    }

    synchronized State state() {
        return state;
    }

    synchronized Phase phase() {
        return phase;
    }

    /** The operation without an answer; {@code null} if there is none. */
    synchronized Operation waiting() {
        return waiting;
    }

    synchronized List<Performed> performed() {
        return List.copyOf(performed);
    }

    /** The text of the failed assertion, or {@code null}. */
    synchronized String assertion() {
        return assertion;
    }
}
