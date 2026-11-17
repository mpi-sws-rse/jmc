package org.mpi_sws.jmc.mp.state;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A depth-first search over states, for a system whose only way to reach a state is to execute from
 * the initial state.
 *
 * <p>The caller executes the system once per <em>iteration</em>, from its start, and reports every
 * <em>stable configuration</em> it passes (a point where the system waits for a decision) with
 * {@link #onStable}: the configuration's key, the decisions enabled there, and a transcript of what
 * the system did since the previous stable configuration. The search answers with what to do:
 * <ul>
 *   <li>{@link Step.Kind#FIRE}: take the given decision and go on;</li>
 *   <li>{@link Step.Kind#CUT}: the state was visited before; end the iteration;</li>
 *   <li>{@link Step.Kind#TERMINAL}: a new state with no decision; the iteration ends by itself, and
 *       the caller reports its status with {@link #terminal};</li>
 *   <li>{@link Step.Kind#BOUND}: a budget is exhausted; end the iteration;</li>
 *   <li>{@link Step.Kind#DRIFT}: the execution did not repeat the recorded path; the search has
 *       stopped.</li>
 * </ul>
 *
 * <p><b>The stack.</b> The search keeps the path to the state it is expanding as a stack of frames,
 * one per stable configuration that had decisions, each with its decisions in their natural order and
 * the index of the one currently taken. An iteration first <em>replays</em> the stack: at its i-th
 * stable configuration it must see the key, the decisions and the transcript recorded in frame i
 * (otherwise the system is not deterministic, and the search stops with a drift), and it takes frame
 * i's current decision. Past the stack it <em>expands</em>: a state already in the store is cut; a new
 * state is added to the store, terminal states included; a new state with decisions gets a frame and
 * its first decision is taken. After the iteration, {@link #endIteration} pops the frames that have
 * no decision left and advances the top frame to its next decision. The search is complete when the
 * stack is empty.
 *
 * <p><b>Without a store</b> nothing is ever cut: every path is executed to its end.
 *
 * <p><b>The protocol of an iteration</b> is enforced; a call out of order throws
 * {@link IllegalStateException} and changes nothing. After {@link #beginIteration}, and after every
 * {@link Step.Kind#FIRE}, the system is executing: the next call is {@link #onStable},
 * {@link #error} (the execution failed) or {@link #bound} (the caller stopped the execution on a
 * budget of its own). {@link Step.Kind#TERMINAL} is followed by exactly one {@link #terminal}.
 * {@link #endIteration} is accepted only when the iteration has ended: after
 * {@link Step.Kind#CUT}, {@link Step.Kind#BOUND}, {@link #terminal} or {@link #bound}. An execution
 * that ends by itself ends in a stable configuration without decisions, which the caller reports like
 * any other; it never calls {@code endIteration} while the system is executing.
 *
 * <p><b>Budgets.</b> A state that would get a frame deeper than the depth bound, or a new state past
 * the state bound, is not expanded, and the search ends {@link Status#BOUNDED} instead of
 * {@link Status#COMPLETE}. A bounded search has not visited every state within its bound: a state
 * first reached at the bound is in the store and is not expanded when reached again by a shorter
 * path. A budget the caller enforces during an execution (a bound on the steps between two stable
 * configurations, say) is reported with {@link #bound}; a budget on the whole search (wall time) with
 * {@link #stop}. Both end the search {@link Status#BOUNDED}.
 */
public final class Search {

    /** What the search has concluded so far. */
    public enum Status {
        /** There are decisions left to take. */
        RUNNING,
        /** Every reachable state was visited. */
        COMPLETE,
        /** The search ended on a budget: some state was not reached or not expanded. Nothing is claimed. */
        BOUNDED,
        /** The caller reported an error; {@link #counterexample()} is the path to it. */
        ERROR,
        /** An iteration did not repeat the recorded path. */
        DRIFT
    }

    /**
     * The answer of {@link #onStable}.
     *
     * @param kind what to do
     * @param decision for {@link Kind#FIRE} the decision to take; otherwise {@code null}
     * @param message for {@link Kind#DRIFT} what differed; otherwise {@code null}
     */
    public record Step(Kind kind, Decision decision, String message) {

        /** The kinds of answer. */
        public enum Kind {
            /** Take {@link Step#decision()}. */
            FIRE,
            /** The state was visited before: end the iteration. */
            CUT,
            /** A new state without decisions. */
            TERMINAL,
            /** A budget is exhausted: end the iteration. */
            BOUND,
            /** The execution did not repeat the recorded path. */
            DRIFT
        }
    }

    /** One stable configuration on the path to the state being expanded. */
    private static final class Frame {
        final StateKey key;
        final Object transcript;
        final List<Decision> decisions;
        int next;
        boolean untaken;

        Frame(StateKey key, Object transcript, List<Decision> decisions) {
            this.key = key;
            this.transcript = transcript;
            this.decisions = decisions;
        }
    }

    private final StateStore store;
    private final int maxDepth;
    private final long maxStates;
    private final List<Frame> stack = new ArrayList<>();
    private final Set<StateKey> terminalKeys = new HashSet<>();

    /** Where the current iteration stands. */
    private enum Phase {
        /** No iteration is open. */
        CLOSED,
        /** The system is executing: a stable configuration, an error or a budget stop comes next. */
        EXECUTING,
        /** A terminal state was returned and its status is awaited. */
        TERMINAL,
        /** The iteration has ended and can be closed. */
        ENDED
    }

    private Status status = Status.RUNNING;
    private boolean bounded;
    private Phase phase = Phase.CLOSED;
    private int position;
    private String drift;
    private List<Decision> counterexample;

    private long states;
    private long transitions;
    private long iterations;
    private long cuts;
    private long completeTerminals;
    private long blockedTerminals;

    /**
     * Creates a search.
     *
     * @param store the set of visited states, or {@code null} to cut nothing
     * @param maxDepth the greatest number of frames on the stack; at least 1
     * @param maxStates the greatest number of states to record; at least 1
     */
    public Search(StateStore store, int maxDepth, long maxStates) {
        if (maxDepth < 1 || maxStates < 1) {
            throw new IllegalArgumentException("budgets must be at least 1");
        }
        this.store = store;
        this.maxDepth = maxDepth;
        this.maxStates = maxStates;
    }

    /**
     * Starts an iteration: the caller is about to execute the system from its start.
     *
     * @throws IllegalStateException if the search is not {@link Status#RUNNING} or an iteration is open
     */
    public void beginIteration() {
        if (status != Status.RUNNING || phase != Phase.CLOSED) {
            throw new IllegalStateException("no iteration can start: status " + status + ", iteration " + phase);
        }
        phase = Phase.EXECUTING;
        position = 0;
        iterations++;
    }

    /**
     * Reports the next stable configuration of the current iteration.
     *
     * @param key the configuration's key
     * @param enabled the decisions enabled there, in any order, without duplicates
     * @param transcript what the system did since the previous stable configuration of this iteration
     *     (or since its start); a value with value equality that is equal whenever the system did the
     *     same. The search keeps it and compares it in later iterations, so it must be immutable (a
     *     buffer that the caller refills would compare equal to itself and hide every difference)
     * @return what to do
     * @throws IllegalStateException if the system is not executing (see the protocol in the class
     *     documentation)
     * @throws IllegalArgumentException if {@code enabled} holds a decision twice
     */
    public Step onStable(StateKey key, List<Decision> enabled, Object transcript) {
        require(Phase.EXECUTING);
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(transcript, "transcript");
        List<Decision> decisions = new ArrayList<>(enabled);
        Collections.sort(decisions);
        for (int i = 1; i < decisions.size(); i++) {
            if (decisions.get(i).equals(decisions.get(i - 1))) {
                throw new IllegalArgumentException("decision " + decisions.get(i) + " is enabled twice");
            }
        }
        if (position < stack.size()) {
            Frame f = stack.get(position);
            if (!f.transcript.equals(transcript)) {
                return drift("at step " + position + " the events differ: recorded " + f.transcript
                        + ", now " + transcript);
            }
            if (!f.decisions.equals(decisions)) {
                return drift("at step " + position + " the enabled decisions differ: recorded " + f.decisions
                        + ", now " + decisions);
            }
            if (!f.key.equals(key)) {
                return drift("at step " + position + " the state differs: recorded " + f.key + ", now " + key);
            }
            if (f.untaken) {
                f.untaken = false;
                transitions++;
            }
            position++;
            return new Step(Step.Kind.FIRE, f.decisions.get(f.next), null);
        }
        if (store != null && store.contains(key)) {
            cuts++;
            phase = Phase.ENDED;
            return new Step(Step.Kind.CUT, null, null);
        }
        if (states >= maxStates) {
            bounded = true;
            phase = Phase.ENDED;
            return new Step(Step.Kind.BOUND, null, null);
        }
        if (store != null) {
            store.add(key);
        }
        states++;
        if (decisions.isEmpty()) {
            terminalKeys.add(key);
            phase = Phase.TERMINAL;
            return new Step(Step.Kind.TERMINAL, null, null);
        }
        if (stack.size() >= maxDepth) {
            bounded = true;
            phase = Phase.ENDED;
            return new Step(Step.Kind.BOUND, null, null);
        }
        stack.add(new Frame(key, transcript, Collections.unmodifiableList(decisions)));
        position++;
        transitions++;
        return new Step(Step.Kind.FIRE, decisions.get(0), null);
    }

    private Step drift(String message) {
        status = Status.DRIFT;
        drift = message;
        phase = Phase.CLOSED;
        return new Step(Step.Kind.DRIFT, null, message);
    }

    /**
     * Reports the status of the terminal state just returned as {@link Step.Kind#TERMINAL}; exactly
     * once per terminal state.
     *
     * @param blocked whether the caller classifies the state as blocked rather than complete (the
     *     search only counts the two classes)
     * @throws IllegalStateException if the last answer was not {@link Step.Kind#TERMINAL}, or its
     *     status was already reported
     */
    public void terminal(boolean blocked) {
        require(Phase.TERMINAL);
        phase = Phase.ENDED;
        if (blocked) {
            blockedTerminals++;
        } else {
            completeTerminals++;
        }
    }

    /**
     * Reports that the current iteration ended in an error. The search stops; the decisions taken in
     * this iteration are the counterexample. An error while the iteration is still repeating the
     * recorded path is a drift instead: the earlier iteration that recorded the path passed this
     * point without the error.
     *
     * @throws IllegalStateException if the system is not executing
     */
    public void error() {
        require(Phase.EXECUTING);
        phase = Phase.CLOSED;
        if (position < stack.size()) {
            status = Status.DRIFT;
            drift = "an error after " + position + " of " + stack.size() + " recorded steps, where the"
                    + " recorded execution had none";
            return;
        }
        List<Decision> path = new ArrayList<>();
        for (int i = 0; i < position; i++) {
            Frame f = stack.get(i);
            path.add(f.decisions.get(f.next));
        }
        counterexample = Collections.unmodifiableList(path);
        status = Status.ERROR;
    }

    /**
     * Reports that the caller stopped the current execution on a budget of its own, before the next
     * stable configuration. The iteration has ended; the search goes on with the next decision and
     * will end {@link Status#BOUNDED}. While the iteration is still repeating the recorded path this
     * is a drift instead: the earlier iteration that recorded the path passed this point within the
     * budget.
     *
     * @throws IllegalStateException if the system is not executing
     */
    public void bound() {
        require(Phase.EXECUTING);
        if (position < stack.size()) {
            status = Status.DRIFT;
            drift = "a budget stop after " + position + " of " + stack.size() + " recorded steps, where the"
                    + " recorded execution had none";
            phase = Phase.CLOSED;
            return;
        }
        bounded = true;
        phase = Phase.ENDED;
    }

    /**
     * Ends the whole search on a budget of the caller's (wall time): the status becomes
     * {@link Status#BOUNDED} at once, whatever the current iteration is doing. Without effect if the
     * search is no longer {@link Status#RUNNING}. After it no report is accepted: a terminal state
     * returned just before and not yet reported with {@link #terminal} stays counted as a state and
     * in {@link #terminalKeys()}, and in neither class of terminals.
     */
    public void stop() {
        if (status == Status.RUNNING) {
            status = Status.BOUNDED;
            bounded = true;
            phase = Phase.CLOSED;
        }
    }

    /**
     * Ends the current iteration and moves to the next decision not yet taken.
     *
     * @return {@code true} if another iteration is needed; {@code false} once the search is no longer
     *     {@link Status#RUNNING}
     * @throws IllegalStateException if the search is running and the iteration has not ended (see the
     *     protocol in the class documentation)
     */
    public boolean endIteration() {
        if (status != Status.RUNNING) {
            return false;
        }
        require(Phase.ENDED);
        phase = Phase.CLOSED;
        while (!stack.isEmpty()) {
            Frame top = stack.get(stack.size() - 1);
            if (top.next + 1 < top.decisions.size()) {
                top.next++;
                top.untaken = true;
                return true;
            }
            stack.remove(stack.size() - 1);
        }
        status = bounded ? Status.BOUNDED : Status.COMPLETE;
        return false;
    }

    private void require(Phase expected) {
        if (status != Status.RUNNING || phase != expected) {
            throw new IllegalStateException(
                    "out of order: the iteration is " + phase + " (status " + status + "), expected " + expected);
        }
    }

    /**
     * The status of the search.
     *
     * @return the status
     */
    public Status status() {
        return status;
    }

    /**
     * What differed, after a drift.
     *
     * @return the message, or {@code null} if the status is not {@link Status#DRIFT}
     */
    public String driftMessage() {
        return drift;
    }

    /**
     * The decisions that lead to the reported error, in order.
     *
     * @return the path, or {@code null} if the status is not {@link Status#ERROR}
     */
    public List<Decision> counterexample() {
        return counterexample;
    }

    /**
     * Whether the current iteration is still repeating the recorded path.
     *
     * @return {@code true} iff the next stable configuration has a frame
     */
    public boolean replaying() {
        return phase == Phase.EXECUTING && position < stack.size();
    }

    /**
     * The number of states recorded: with a store, the distinct states visited (a state that a depth
     * bound keeps from being expanded is recorded and counted; a state met after the state bound is
     * reached is neither recorded nor counted); without a store, the stable configurations met past
     * the recorded path, over all iterations, under the same two rules for the bounds.
     *
     * @return the count
     */
    public long states() {
        return states;
    }

    /**
     * The number of decisions taken for the first time.
     *
     * @return the count
     */
    public long transitions() {
        return transitions;
    }

    /**
     * The number of iterations started.
     *
     * @return the count
     */
    public long iterations() {
        return iterations;
    }

    /**
     * The number of iterations cut at a visited state.
     *
     * @return the count
     */
    public long cuts() {
        return cuts;
    }

    /**
     * The number of terminal states reported complete.
     *
     * @return the count
     */
    public long completeTerminals() {
        return completeTerminals;
    }

    /**
     * The number of terminal states reported blocked.
     *
     * @return the count
     */
    public long blockedTerminals() {
        return blockedTerminals;
    }

    /**
     * The keys of the terminal states met.
     *
     * @return an unmodifiable view
     */
    public Set<StateKey> terminalKeys() {
        return Collections.unmodifiableSet(terminalKeys);
    }
}
