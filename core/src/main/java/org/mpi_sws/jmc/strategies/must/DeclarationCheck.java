package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.state.ValueKey;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The result of the bounded next-action consistency check (DESIGN-A 4.6), made by {@link
 * CutoffRun#checkDeclarations}. The check explores a program without cutoffs, holds each process after {@code bound}
 * events of its own, and compares what a process does next wherever two of its traces have one key ({@link Table}).
 *
 * <p><b>It is no {@link Verdict} and says nothing on safety.</b> {@link Outcome#INCONSISTENT} shows that the
 * declarations of the program cannot be relied on, or that its code is impure; it does not say that the program fails.
 * {@link Outcome#NONE_FOUND} speaks of the explored traces only and does not establish premise (O-D) of {@link
 * CutoffRun#ASSUMPTIONS}: a program can violate it so that no bound shows it. What the outcomes rest on is in {@link
 * #ASSUMPTIONS}.
 *
 * <p><b>Rules.</b> The first limit, refusal or difference ends the check and decides the outcome: a difference seen
 * after a limit has passed is not reported, and at most one difference is. With a Java agent there is no conclusive
 * outcome: a finished search and a difference become {@code INCOMPLETE} with the reason {@code ISOLATION_RUN}, while a
 * limit, a refusal or another reason that comes first stays the reason. Segments inside the guide of a re-execution are
 * not compared again; they were compared when they ran first.
 *
 * @param outcome the outcome
 * @param bound the number of events of its own after which a process is held
 * @param inconsistency the evidence for {@code INCONSISTENT}; {@code null} for the other outcomes
 * @param stop why the check is {@code INCOMPLETE}; {@code null} for the other outcomes
 * @param truncated the segments that had begun and were not complete when the check stopped, also inside a guide; their
 *     declaration is unknown, and they made no entry. Empty for {@code NONE_FOUND}. A segment that is complete, but
 *     whose comparison was not finished, is not among them
 * @param failures the different failures of the program that were seen; they do not end the check, and do not change
 *     the outcome or its exit code
 * @param certificate the conditions for {@code NONE_FOUND} as they were at the end (DESIGN-A 4.2)
 * @param complete executions in which all processes ended, also by a failure; this and the next two are 0 if the
 *     check was given up at a limit
 * @param blocked executions that ended with a process that cannot go on, and none held at the bound
 * @param held executions that ended with a process that has {@code bound} events and stands at a request, also if that
 *     is a receive without a message or a failed assume
 * @param segments the completed segments that were compared. The last segment of a process that a later execution
 *     repeats counts again
 * @param keys the entries of {@link Table#TRACE}
 * @param declarations the entries of {@link Table#DECLARATION}
 */
public record DeclarationCheck(Outcome outcome, int bound, Inconsistency inconsistency, Stop stop,
                               List<Truncated> truncated, List<Failure> failures, CutoffRun.Certificate certificate,
                               long complete, long blocked, long held, long segments, long keys, long declarations) {

    /**
     * What the outcomes rest on; printed with every result. Each premise has one line, which begins with its label.
     * This is not {@link CutoffRun#ASSUMPTIONS}: no process is cut here, and there is no verdict.
     */
    public static final String ASSUMPTIONS = ""
            + "Assumptions of this check, not established by the tool:\n"
            + "(A-det) A process is a function of the answers it gets: in every execution the same answers give the"
            + " same requests, declarations and end, with equal messages and declared states. A message or state of a"
            + " class without value equality can break this.\n"
            + "(O-iso) Processes share no Java state, and neither do executions.\n"
            + "(O-val) Messages and declared states are immutable, and the program cannot tell apart two that JMC"
            + " takes for equal.\n"
            + "(S) Every local segment of a process ends: the code before its first request, between two"
            + " requests, and after the last one.\n"
            + "(E) No checkpoint comes after a failure, that is, a throwable that leaves the body of the process,"
            + " or after a failed assume. A checkpoint before it is allowed, also in a finally or catch block."
            + " Cleanup code that runs while JMC unwinds a process is not meant.\n"
            + "(Clean-up) JMC stops a process at a failed assume, at the bound B, or at a receive at which it still"
            + " waits when the execution ends. The code that the process runs while JMC then unwinds it is no part of"
            + " an execution: what it does or asks of JMC is not examined. If that code does not end, or leaves a"
            + " thread behind, the outcome is not NONE_FOUND.\n"
            + "(Effectiveness) On every possible message and answer local code and the computations of (P)"
            + " terminate.\n"
            + "(P) Every computation of the program that JMC invokes is pure, terminates, and is deterministic on"
            + " immutable inputs: guards, equals and hashCode of messages and declared states and of everything inside"
            + " them, the traversal of nested values, record accessors. The inputs that a guard captures do not"
            + " change, also after its receive and across reexecution.\n"
            + "(B) The program is in the supported fragment and uses JMC only through the public operations of"
            + " api.mp, without MpThread and MpHarnessAccess, and JmcAssert.check(boolean[, String]). It creates no"
            + " java.lang.Thread of its own, also not through a pool or a parallel stream.\n"
            + "(R) The program does not swallow or replace a VirtualMachineError, an asynchronous exception, or a"
            + " LinkageError that concerns a class of JMC.\n"
            + "(Q) The values of a choice are distinct modulo (O-val): the answer of a choice is its index.\n"
            + "(Lemma U) The engine's part: every compared trace, and every failure listed, is one of the program"
            + " (DESIGN-A 4.5).\n"
            + "(A-enum, part C) The search reaches every terminal graph of the program in which every process is"
            + " stopped after B events, for its communication model (DESIGN-A 7.1).\n"
            + "(Engine) The implementation meets the obligations of DESIGN-A 7 for a search without cutoffs. The"
            + " exhaustion certificate does not establish the enumeration obligations, nor these.\n"
            + "A difference needs no finished search. After two different traces of answers it is a violation of"
            + " (O-D) if (A-det) to (Lemma U) hold; after the same answers it shows that one of these does not"
            + " hold.\n"
            + "Coverage by a completed search needs all of these. Every process is bounded at once: a trace that needs"
            + " more than B events of another process is not covered.\n"
            + "That each execution is counted exactly once needs also A-enum (part N) and O6.6.\n"
            + "(O-D) is examined, not established, and it is not assumed: the last declared state of a segment, with"
            + " the identity of the process and its later answers, determines all the process does from the end of"
            + " that segment on.\n"
            + "Guards, successor sets and local continuations that no execution has are not compared; nor are"
            + " annotations, classes of failures, and the code of main.";

    /** The three outcomes. */
    public enum Outcome {
        /** The bounded search was finished and no two segments under one key differ. */
        NONE_FOUND,
        /** Two segments under one key differ. The check ends there. */
        INCONSISTENT,
        /** The check does not report a conclusive result; {@link Stop} says why. */
        INCOMPLETE
    }

    /** The two tables of DESIGN-A 4.6. */
    public enum Table {
        /**
         * Table 1: the key is the process and the raw key of its trace, the last state declared before its last event
         * with the answers since then; the last declaration and the end of the segment after the trace are compared.
         */
        TRACE,
        /**
         * Table 2: the key is the process and the last state the segment declares; its end is compared. A segment
         * without a declaration makes no entry.
         */
        DECLARATION
    }

    /** In what two segments under one key differ. */
    public enum Difference {
        /** The last declaration of the segment; in {@link Table#TRACE} only. */
        DECLARATION,
        /** How the segment ends. */
        END
    }

    /** Copies the lists. */
    public DeclarationCheck {
        truncated = List.copyOf(truncated);
        failures = List.copyOf(failures);
    }

    /** What ends a local segment. */
    public enum EndKind { SEND, RECEIVE, CHOICE, ASSUME_FALSE, FINISHED, FAILED }

    /**
     * The end of a completed segment (DESIGN-A 4.6). All declared failures are one end, whatever was
     * thrown. Its text does not contain the message; its {@code equals} and {@code hashCode} do reach code of the
     * program.
     *
     * @param kind the kind
     * @param model the model of a send or receive, else {@code null}
     * @param destination the task a send goes to, else 0
     * @param message the key of the message sent, else {@code null}
     * @param blocking whether it is a blocking receive
     * @param options the number of options of a choice, else 0
     */
    public record End(EndKind kind, CommunicationModel model, long destination, ValueKey message, boolean blocking,
                      int options) {

        static End send(CommunicationModel model, long destination, ValueKey message) {
            return new End(EndKind.SEND, model, destination, message, false, 0);
        }

        static End receive(CommunicationModel model, boolean blocking) {
            return new End(EndKind.RECEIVE, model, 0, null, blocking, 0);
        }

        static End choice(int options) {
            return new End(EndKind.CHOICE, null, 0, null, false, options);
        }

        static End assumeFalse() {
            return new End(EndKind.ASSUME_FALSE, null, 0, null, false, 0);
        }

        static End finished() {
            return new End(EndKind.FINISHED, null, 0, null, false, 0);
        }

        static End failed() {
            return new End(EndKind.FAILED, null, 0, null, false, 0);
        }

        /** Without the message. */
        @Override
        public String toString() {
            return switch (kind) {
                case SEND -> "send " + model + " to " + destination;
                case RECEIVE -> (blocking ? "recv " : "tryRecv ") + model;
                case CHOICE -> "choice of " + options;
                case ASSUME_FALSE -> "assume(false)";
                case FINISHED -> "finished";
                case FAILED -> "failed";
            };
        }
    }

    /**
     * One of the two traces of a report: all events of the process, also those before the key's declared state, and
     * the segment after them.
     *
     * @param execution the execution in which it was met first, from 1
     * @param initial the segment before the first event
     * @param events the events of the process, in order
     * @param messages for each event the key of the message sent or read; {@code null} if it has none
     * @param declaration the last declaration of the compared segment
     * @param end the end of the compared segment
     */
    public record Trace(long execution, FailureRecord.Segment initial, List<FailureRecord.Event> events,
                        List<ValueKey> messages, FailureRecord.Segment declaration, End end) {

        /** Copies the lists. */
        public Trace {
            events = List.copyOf(events);
            messages = Collections.unmodifiableList(new ArrayList<>(messages));
        }
    }

    /**
     * A key without its process. Its text has neither the state nor messages.
     *
     * @param state the declared state from which the trace is counted; {@code null} for the start of the process
     * @param answers the answers since then; empty in {@link Table#DECLARATION}
     */
    public record Key(ValueKey state, List<Object> answers) {

        /** Copies the list. */
        public Key {
            answers = List.copyOf(answers);
        }

        @Override
        public String toString() {
            return "(" + (state == null ? "start" : "declared state") + ", " + answers.size() + " answers)";
        }
    }

    /**
     * Two different segments of a process under one key.
     *
     * @param process the task id of the process
     * @param role its role
     * @param table the table in which they met; {@link Table#TRACE} if they differ in both
     * @param key the key without the process
     * @param differences in what the entries differ; not empty
     * @param sameTrace whether the process got the same answers in both traces, from its start. Then the difference is
     *     no violation of (O-D), which speaks of different traces; another assumption does not hold. Always so if the
     *     key has no declared state, since it then has all answers
     * @param first the trace met first
     * @param second the trace that differs from it
     * @param evidence the text of the key and of both traces. Each declared state and message is named by a number;
     *     two have the same number iff their keys are equal. Made during the check, so that printing calls no code of
     *     the program
     */
    public record Inconsistency(long process, String role, Table table, Key key, Set<Difference> differences,
                                boolean sameTrace, Trace first, Trace second, List<String> evidence) {

        /** Copies the set and the list. */
        public Inconsistency {
            differences = Set.copyOf(differences);
            evidence = List.copyOf(evidence);
        }
    }

    /**
     * Why a check is incomplete.
     *
     * @param reason the reason, as for a run without a definite verdict. {@code DECLARATION} comes only from an engine
     *     of one's own that calls {@link RunControl#inconsistentDeclaration}, the diagnostic of a cutoff test: it gives
     *     no two traces, so it is not {@link Outcome#INCONSISTENT}
     * @param process the task id of the process concerned, 0 for none
     * @param failureClass the class name of the throwable concerned, or {@code null}
     * @param detail a text for the user, possibly empty
     */
    public record Stop(Verdict.Reason reason, long process, String failureClass, String detail) {}

    /**
     * A segment that had begun and was not completed: ended by a refusal, by a limit of the time, by code of the
     * program that failed when JMC called it, or by an end of its process that is neither normal nor a confirmed
     * failure. A segment that ended normally or with a request that was not refused is not one, also if it did not fit
     * the guide. It may be inside a guide; an earlier execution completed it then.
     *
     * @param process the task id of the process
     * @param execution the execution, from 1
     * @param events the number of events of the process before the segment
     */
    public record Truncated(long process, long execution, int events) {}

    /**
     * A failure of the program that a verdict run without a Java agent would accept, by its process, its class and the
     * number of events. With an agent it may come from a call that the agent inserted, and a verdict run would end with
     * {@code ISOLATION_RUN}; the check then has no conclusive outcome either.
     *
     * @param process the task id of the process
     * @param failureClass the class name of what it threw
     * @param events the number of events of the process before it
     * @param executions the number of executions in which it was seen
     */
    public record Failure(long process, String failureClass, int events, long executions) {}

    /** The one result line. */
    String resultLine() {
        long process = inconsistency != null ? inconsistency.process() : stop != null ? stop.process() : 0;
        return oneLine("DECLARATION-CHECK outcome=" + outcome + " bound=" + bound
                + " reason=" + (stop == null ? "-" : stop.reason()) + " process=" + process
                + " table=" + (inconsistency == null ? "-" : inconsistency.table())
                + " differs=" + (inconsistency == null ? "-" : differences(inconsistency))
                + " class=" + (stop == null || stop.failureClass() == null ? "-" : stop.failureClass())
                + " complete=" + complete + " blocked=" + blocked + " held=" + held + " segments=" + segments
                + " keys=" + keys + " declarations=" + declarations + " truncated=" + truncated.size()
                + " failures=" + failures.size() + " missing=" + String.join(",", certificate.missing())
                + " detail=" + (stop == null ? "" : stop.detail()));
    }

    /**
     * The text for the user, without the contents of messages and declared states; calls no code of the program. The
     * last line is the {@link #resultLine}.
     *
     * @return the lines
     */
    public List<String> lines() {
        List<String> out = new ArrayList<>();
        switch (outcome) {
            case NONE_FOUND -> {
                out.add("No compared-entry inconsistency was found in the completed search with at most " + bound
                        + " events per process. Coverage assumes the stated enumeration and engine obligations. This"
                        + " does not establish O-D or safety.");
            }
            case INCONSISTENT -> {
                out.add("inconsistency found: process " + inconsistency.process() + " role="
                        + oneLine(inconsistency.role()) + " table=" + inconsistency.table() + " key="
                        + inconsistency.key() + " differs=" + differences(inconsistency));
                inconsistency.evidence().forEach(line -> out.add("  " + oneLine(line)));
                if (inconsistency.key().state() == null) {
                    // The key has every answer of the process, so the two traces are the same.
                    out.add("  two compared entries differ after the same answers from the start of the process, and no"
                            + " declared state is in their key. This cannot be a violation of (O-D): the code of the"
                            + " program is impure, or another one of " + PREMISES + " does not hold. An example is a"
                            + " message class without value equality");
                } else if (inconsistency.sameTrace()) {
                    out.add("  two compared entries differ after the same answers. This cannot be a violation of (O-D);"
                            + " one of " + PREMISES + " does not hold. An example is a message class without value"
                            + " equality");
                } else {
                    out.add("  two compared entries differ. If " + PREMISES + " hold, this is a violation of (O-D): a"
                            + " declared state does not determine what the process does next. Otherwise it may be a"
                            + " violation of one of those instead");
                }
            }
            case INCOMPLETE -> {
                out.add("check incomplete: " + stop.reason());
                out.add("  segments recorded: " + segments);
            }
        }
        for (Truncated t : truncated) {
            out.add("  truncated: process " + t.process() + " in execution " + t.execution() + " after " + t.events()
                    + " events");
        }
        if (!failures.isEmpty()) {
            out.add("failures were seen; this check gives no verdict on safety");
            out.add("  if a cutoff run of the same program finds it safe, one of the two runs shows a violated"
                    + " assumption, (O-D) or another one, or a defect of the tool: report it");
            out.add("  different failures: " + failures.size());
            for (Failure f : failures) {
                out.add("  failure: process " + f.process() + " class=" + oneLine(f.failureClass()) + " events="
                        + f.events() + " executions=" + f.executions());
            }
        }
        ASSUMPTIONS.lines().forEach(out::add);
        out.add(resultLine());
        return out;
    }

    /** What must hold for a difference to be a violation of (O-D). */
    private static final String PREMISES = "(A-det), (O-iso), (O-val), (S), (E), (Effectiveness), (P), (B), (R), (Q)"
            + " and (Lemma U)";

    /** The differences in the order of their declaration. */
    private static String differences(Inconsistency i) {
        return EnumSet.copyOf(i.differences()).stream().map(Enum::name).collect(Collectors.joining(","));
    }

    private static String oneLine(String s) {
        return s.replace('\n', ' ').replace('\r', ' ');
    }
}
