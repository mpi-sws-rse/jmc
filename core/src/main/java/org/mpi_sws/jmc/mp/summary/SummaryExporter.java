package org.mpi_sws.jmc.mp.summary;

import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Turns a complete execution graph into its {@link Summary}, and writes the file header — the
 * JMC side of the summary format shared with TraceForge.
 *
 * <ul>
 *   <li><b>words</b>: per visible role, the observed events of that role's thread in program
 *       order ({@link #observed}): a send observes its value only (no destination), a receive the
 *       value of the send it reads. A send or receive marked invisible ({@link MpLabel#hidden()}), a
 *       non-blocking receive that read ⊥, and Nondet and Block labels are not observations and do
 *       not count as positions.</li>
 *   <li><b>statuses</b>: from the thread's last graph event — a {@link MpLabel.Block} gives
 *       {@code blocked}, an {@link MpLabel.Error} {@code err}, anything else (or no event)
 *       {@code done}. Never from the runtime's task state.</li>
 *   <li><b>counts</b>: roles in the format's order; for each visible event {@code e} of a role and
 *       each <em>other</em> visible role in that order, the number of that role's observed events
 *       {@code a} with {@code a porf e} ({@link ExecutionGraph#porfBefore}, transitive, through
 *       invisible events). This is TraceForge's {@code OrdCounts::of} computation, without
 *       distinguishing the byte width of the counts.</li>
 * </ul>
 *
 * <p>Pure: no I/O, no runtime. The caller supplies which task carries which role.
 */
public final class SummaryExporter {

    private SummaryExporter() {}

    /**
     * Summarises a complete graph.
     *
     * @param g the graph
     * @param roleOfTask task id → role name, for every task that has events in {@code g} and may
     *     be visible or appear inside a payload (main may map to {@code "main"})
     * @param visibleRoles the declared visible roles; each must be carried by exactly one task
     * @param encoder the value encoder
     * @return the summary
     * @throws IllegalArgumentException if a visible role is carried by no task or by two, a receive
     *     reads neither a send nor ⊥, or a value is refused by the encoder
     */
    public static Summary summarize(
            ExecutionGraph g,
            Map<Long, String> roleOfTask,
            Collection<String> visibleRoles,
            MpValueEncoder encoder) {
        return summarize(g, roleOfTask, visibleRoles, encoder, Set.of());
    }

    /**
     * As {@link #summarize(ExecutionGraph, Map, Collection, MpValueEncoder)}, where the tasks in
     * {@code failedAssertion} stopped at a failed assertion: their status is {@code err}, and their words are their
     * events before it.
     *
     * @param g the complete graph of one execution
     * @param roleOfTask task id → role
     * @param visibleRoles the visible roles
     * @param encoder encodes payloads
     * @param failedAssertion the tasks whose assertion failed
     * @return the summary
     * @throws IllegalArgumentException also if the graph has a symbolic condition ({@link MpLabel.Constraint})
     */
    public static Summary summarize(
            ExecutionGraph g,
            Map<Long, String> roleOfTask,
            Collection<String> visibleRoles,
            MpValueEncoder encoder,
            Set<Long> failedAssertion) {
        // In every thread, also of an invisible role: the path constraint is that of the whole graph.
        g.threads().values().forEach(events -> events.forEach(SummaryExporter::refuseConstraint));
        List<String> roles = MpValueEncoder.sortedRoles(visibleRoles);
        Map<String, Long> taskOfRole = new HashMap<>();
        roleOfTask.forEach((task, role) -> {
            if (visibleRoles.contains(role) && taskOfRole.put(role, task) != null) {
                throw new IllegalArgumentException("visible role " + role + " is carried by two tasks");
            }
        });
        for (String r : roles) {
            if (!taskOfRole.containsKey(r)) {
                throw new IllegalArgumentException("visible role " + r + " was never spawned");
            }
        }

        Map<String, String> statuses = new LinkedHashMap<>();
        Map<String, List<String>> words = new LinkedHashMap<>();
        Map<String, List<EventKey>> visibleEvents = new LinkedHashMap<>();
        for (String r : roles) {
            long tid = taskOfRole.get(r);
            List<GraphEvent> events = g.thread(tid);
            statuses.put(r, failedAssertion.contains(tid) ? "err" : statusOf(events));
            List<String> word = new ArrayList<>();
            List<EventKey> keys = new ArrayList<>();
            for (GraphEvent e : events) {
                if (e.isRecv() && g.rf(e.key()).isEmpty() && !g.readsBottom(e.key())) {
                    throw new IllegalArgumentException(
                            "receive " + e.key() + " reads neither a send nor ⊥; not a complete graph");
                }
                if (!observed(g, e)) {
                    continue;
                }
                if (e.label() instanceof MpLabel.Send s) {
                    word.add("{\"s\":" + encoder.encode(s.value()) + "}");
                } else {
                    MpLabel.Send s = (MpLabel.Send) g.event(g.rf(e.key()).get()).label();
                    word.add("{\"r\":" + encoder.encode(s.value()) + "}");
                }
                keys.add(e.key());
            }
            words.put(r, word);
            visibleEvents.put(r, keys);
        }

        List<Integer> counts = new ArrayList<>();
        for (String ri : roles) {
            for (EventKey e : visibleEvents.get(ri)) {
                for (String rj : roles) {
                    if (rj.equals(ri)) {
                        continue;
                    }
                    int c = 0;
                    for (EventKey a : visibleEvents.get(rj)) {
                        if (g.porfBefore(a, e)) {
                            c++;
                        }
                    }
                    counts.add(c);
                }
            }
        }
        return new Summary(roles, statuses, words, counts);
    }

    /**
     * Whether an event of a visible role's thread is an observation: a send, or a receive that read
     * a send, not marked invisible. A receive that read ⊥ is never observed (both tools leave it out
     * of the word); every event, observed or not, still orders the others through porf.
     *
     * @param g the graph
     * @param e an event of {@code g}
     * @return whether {@code e} is in its thread's word
     * @throws IllegalArgumentException if {@code e} is a symbolic condition ({@link MpLabel.Constraint})
     */
    public static boolean observed(ExecutionGraph g, GraphEvent e) {
        refuseConstraint(e);
        if (e.label().hidden()) {
            return false;
        }
        if (e.label() instanceof MpLabel.Send) {
            return true;
        }
        return e.isRecv() && g.rf(e.key()).isPresent();
    }

    /** A summary has no place for a constraint, and without it would stand for executions that do not exist. */
    private static void refuseConstraint(GraphEvent e) {
        if (e.label() instanceof MpLabel.Constraint) {
            throw new IllegalArgumentException("event " + e.key() + " is a symbolic condition; a summary would lose the"
                    + " path constraint, so it is refused");
        }
    }

    /**
     * The status of a thread, read from its last graph event.
     *
     * @param events the thread's events in program order
     * @return {@code "blocked"} if the last label is a block, {@code "err"} if it is an error,
     *     else {@code "done"} (also for a thread with no events)
     */
    private static String statusOf(List<GraphEvent> events) {
        if (events.isEmpty()) {
            return "done";
        }
        MpLabel last = events.get(events.size() - 1).label();
        if (last instanceof MpLabel.Block) {
            return "blocked";
        }
        if (last instanceof MpLabel.Error) {
            return "err";
        }
        return "done";
    }

    /**
     * The online check's results, written into the header of a file exported beside it.
     *
     * @param firstMissIteration the 1-based iteration of the first uncovered graph, 0 for none
     * @param firstMissWallMs wall time from the start of the exploration to that graph, 0 for none
     * @param uncoveredTotal the uncovered graphs
     */
    public record OnlineFields(int firstMissIteration, long firstMissWallMs, long uncoveredTotal) {}

    /**
     * The file's first line, format 1 minor 1: {@code "minor":1} after {@code "format":1}, and
     * {@code "roles"} after {@code "visible"}.
     *
     * @param program the program name, identical in the Java and Rust files
     * @param size the size parameters, as text
     * @param visibleRoles the visible roles (sorted here)
     * @param roles the header's roles: the visible roles and the invisible roles a visible payload may name
     *     (sorted here)
     * @param model the communication model of the program
     * @param enumeration {@code "complete"}, {@code "sampled"}, {@code "bounded"} or
     *     {@code "aborted"}
     * @param seed the seed; written only when {@code enumeration} is {@code "sampled"} (the format
     *     defines {@code seed} and {@code iterations} for sampled files only)
     * @param iterations the iterations run; written only for {@code "sampled"}
     * @return the header line, no trailing newline
     */
    public static String header(
            String program,
            String size,
            Collection<String> visibleRoles,
            Collection<String> roles,
            CommunicationModel model,
            String enumeration,
            Long seed,
            Integer iterations) {
        return header(program, size, visibleRoles, roles, model, enumeration, seed, iterations, null);
    }

    /**
     * {@link #header(String, String, Collection, Collection, CommunicationModel, String, Long, Integer)} with the
     * online check's three fields ({@code first_miss_iteration}, {@code first_miss_wall_ms},
     * {@code uncovered_total}) after the enumeration fields; a reader that does not know them ignores
     * them.
     *
     * @param program the program name, identical in the Java and Rust files
     * @param size the size parameters, as text
     * @param visibleRoles the visible roles (sorted here)
     * @param roles the header's roles: the visible roles and the invisible roles a visible payload may name
     * @param model the communication model of the program
     * @param enumeration {@code "complete"}, {@code "sampled"}, {@code "bounded"} or {@code "aborted"}
     * @param seed the seed; written only when {@code enumeration} is {@code "sampled"}
     * @param iterations the iterations run; written only for {@code "sampled"}
     * @param online the online check's results, or {@code null} for none
     * @return the header line, no trailing newline
     */
    public static String header(
            String program,
            String size,
            Collection<String> visibleRoles,
            Collection<String> roles,
            CommunicationModel model,
            String enumeration,
            Long seed,
            Integer iterations,
            OnlineFields online) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"format\":1,\"minor\":1,\"tool\":\"jmc\",\"program\":");
        MpValueEncoder.quote(sb, program);
        sb.append(",\"size\":");
        MpValueEncoder.quote(sb, size);
        sb.append(",\"visible\":[");
        boolean first = true;
        for (String r : MpValueEncoder.sortedRoles(visibleRoles)) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            MpValueEncoder.quote(sb, r);
        }
        sb.append("],\"roles\":[");
        first = true;
        for (String r : MpValueEncoder.sortedRoles(roles)) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            MpValueEncoder.quote(sb, r);
        }
        sb.append("],\"model\":");
        MpValueEncoder.quote(sb, modelName(model));
        sb.append(",\"enumeration\":");
        MpValueEncoder.quote(sb, enumeration);
        if ("sampled".equals(enumeration)) {
            if (seed != null) {
                sb.append(",\"seed\":").append(seed);
            }
            if (iterations != null) {
                sb.append(",\"iterations\":").append(iterations);
            }
        }
        if (online != null) {
            sb.append(",\"first_miss_iteration\":").append(online.firstMissIteration());
            sb.append(",\"first_miss_wall_ms\":").append(online.firstMissWallMs());
            sb.append(",\"uncovered_total\":").append(online.uncoveredTotal());
        }
        sb.append(",\"encoding\":1}");
        return sb.toString();
    }

    /**
     * The header's spelling of a communication model ({@code p2p}, {@code asyn}, {@code cd}).
     *
     * @param model the model
     * @return its name in lower case
     */
    public static String modelName(CommunicationModel model) {
        return model.name().toLowerCase(Locale.ROOT);
    }

    /**
     * Sorts summary lines into the export order: by the UTF-8 bytes of each line's normal form
     * ({@link MpValueEncoder#compareBytes}), the {@code n} member left out because it is not part of
     * the identity. TraceForge's {@code conf-join --merge} reads the lines in this order and refuses
     * a file that is not.
     *
     * @param lines summary lines as {@link Summary#toJson(int)} writes them (no header); sorted in place
     */
    public static void sortLines(List<String> lines) {
        lines.sort((a, b) -> MpValueEncoder.compareBytes(identity(a), identity(b)));
    }

    /** A summary line without its trailing {@code ,"n":<k>} member. */
    private static String identity(String line) {
        int at = line.lastIndexOf(",\"n\":");
        if (at < 0) {
            throw new IllegalArgumentException("a summary line without its n member: " + line);
        }
        return line.substring(0, at);
    }
}
