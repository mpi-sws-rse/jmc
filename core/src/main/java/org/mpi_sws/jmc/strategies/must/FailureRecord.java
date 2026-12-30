package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * What was executed up to a failure that is reported as UNSAFE (DESIGN-A 4.5, <em>Failure record</em>; 4.8 (8) (e)):
 * the failing process and its causal prefix, the last event {@code e} of that process with all events porf-before it.
 * If the process failed before its first event the prefix is empty.
 *
 * <p>It is made before the verdict, on the thread of the failing process, from data of the graph that were established
 * in the iteration of the failure; what a guide still held then is not in it. No code of the program runs for it.
 *
 * <p>The labels of the sends hold the program's own message objects, and a declared state is kept as its {@link
 * ValueKey}. The texts of these records contain neither. Their {@code equals} and {@code hashCode} do reach code of the
 * program; the tool does not call them.
 *
 * @param version the version of this format, {@link #VERSION}
 * @param process the task id of the failing process
 * @param failureClass the class name of what it threw
 * @param events the number of its events before the failure
 * @param mainPhase what main was doing
 * @param created the number of processes created
 * @param started the number of processes started
 * @param processes every process, in the order of creation
 * @param keyMode the name of the key mode of the cutoff test
 * @param options the limits and the declared kinds of failure of the run
 * @param statistics the counts of the run at the failure
 */
public record FailureRecord(int version, long process, String failureClass, int events, MainPhase mainPhase,
                            int created, int started, List<ProcessTrace> processes, String keyMode,
                            CutoffRun.Options options, Statistics statistics) {

    /** The version of the format. */
    public static final int VERSION = 1;

    /** Copies the list. */
    public FailureRecord {
        processes = List.copyOf(processes);
    }

    /**
     * The text for the user, without messages and declared states.
     *
     * @return the lines
     */
    public List<String> lines() {
        List<String> out = new ArrayList<>();
        out.add("failure-record version=" + version + " process=" + process + " class=" + failureClass + " events="
                + events + " main=" + mainPhase + " created=" + created + " started=" + started);
        out.add("  keys=" + keyMode + " setupMillis=" + options.setupMillis() + " iterationMillis="
                + options.iterationMillis() + " drainMillis=" + options.drainMillis() + " totalMillis="
                + options.totalMillis() + " maxEvents=" + options.maxEvents() + " failures="
                + options.failures().stream().map(Class::getName).toList());
        out.add("  iteration=" + statistics.iteration() + " before: complete=" + statistics.complete() + " blocked="
                + statistics.blocked() + " cut=" + statistics.cut());
        for (ProcessTrace p : processes) {
            out.add("  process " + p.id() + " index=" + p.index() + " role="
                    + p.role().replace('\n', ' ').replace('\r', ' ') + " " + p.trace().status() + " initial="
                    + p.trace().initial());
            p.trace().events().forEach(e -> out.add("    " + e));
        }
        return out;
    }

    /** What main was doing. In a cutoff run no process runs before the initialiser has returned: always WAITING. */
    public enum MainPhase { INIT, WAITING }

    /** How a process stands relative to the events of the record, not to the iteration. */
    public enum Status {
        /** The process that failed after its last event. */
        FAILING,
        /** The process ended, and the record has all its events. */
        ENDED,
        /** Anything else, also a process that ended after events that are not in the record. */
        OPEN
    }

    /** What is known of the declaration of a local segment, as {@link Declaration}. */
    public enum Known { UNKNOWN, NONE, DECLARED }

    /**
     * The result of a local segment. It is unknown if the segment was not completed in the iteration of the failure.
     *
     * @param known what is known
     * @param state the key of the declared state; {@code null} unless declared
     */
    public record Segment(Known known, ValueKey state) {

        static final Segment UNKNOWN = new Segment(Known.UNKNOWN, null);

        static Segment of(Declaration d) {
            if (d == Declaration.UNKNOWN) {
                return UNKNOWN;
            }
            return d.isDeclared() ? new Segment(Known.DECLARED, d.state()) : new Segment(Known.NONE, null);
        }

        @Override
        public String toString() {
            return known.name();
        }
    }

    /**
     * An event of the prefix.
     *
     * @param key its process and position
     * @param label what it does; for a send with the message, for a choice with the index chosen
     * @param source for a receive, the send it read; {@code null} for none
     * @param bottom whether it is a receive that read nothing
     * @param after the segment after it
     */
    public record Event(EventKey key, MpLabel label, EventKey source, boolean bottom, Segment after) {

        /** Without the message. */
        @Override
        public String toString() {
            return key.tid() + "." + key.idx() + " " + action() + " after " + after;
        }

        /** What the event does, without the message. */
        String action() {
            String what;
            if (label instanceof MpLabel.Send s) {
                what = "send " + s.model() + " to " + s.dst().raw();
            } else if (label instanceof MpLabel.Recv r) {
                what = (r.blocking() ? "recv " : "tryRecv ") + r.model() + " from "
                        + (bottom || source == null ? "none" : source.tid() + "." + source.idx());
            } else if (label instanceof MpLabel.Nondet n) {
                what = "choice " + n.chosen() + " of " + n.optionCount();
            } else {
                what = label.getClass().getSimpleName();
            }
            return what;
        }
    }

    /**
     * The part of a process in the prefix.
     *
     * @param status how it stands relative to the prefix
     * @param initial the segment before its first event
     * @param events its events of the prefix, in order
     */
    public record Trace(Status status, Segment initial, List<Event> events) {

        /** Copies the list. */
        public Trace {
            events = List.copyOf(events);
        }
    }

    /**
     * A process of the inventory.
     *
     * @param id its task id
     * @param role its role
     * @param index its position in the order of creation, from 0
     * @param trace its part of the prefix
     */
    public record ProcessTrace(long id, String role, int index, Trace trace) {}

    /**
     * The counts at the failure.
     *
     * @param iteration the iteration of the failure, from 1; it is in none of the other counts
     * @param complete iterations before it in which all processes ended
     * @param blocked iterations before it that ended with a process that cannot go on, and none cut
     * @param cut iterations before it that ended with a process cut
     */
    public record Statistics(long iteration, long complete, long blocked, long cut) {}

    /**
     * The engine's part of a record, from {@link CutoffEngine#confirmFailure}.
     *
     * @param mode the key mode of the engine
     * @param events the number of events of the failing process
     * @param traces for every process of the iteration its part of the prefix
     */
    record Prefix(KeyMode mode, int events, Map<Long, Trace> traces) {}
}
