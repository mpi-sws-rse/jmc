package org.mpi_sws.jmc.strategies.trust;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

/**
 * The order of thread starts in the execution graph. A start comes after the event of its starter
 * that precedes it ({@link Relation#ThreadStart}) and before the next event of its starter
 * ({@link Relation#StarterResumes}), unless the starter did not wait for the start. Starts made by
 * different tasks are not ordered with each other.
 *
 * <p>The graphs are built by hand, in an order in which a run can report the events. Tasks are
 * numbered from 0 (main). An event is written {@code task.index}, its index in its task; index 0
 * is the start of the task.
 */
public class StartOrderTest {

    /** A field's location; any number other than the thread location. */
    private static final int X = 1;

    /** A graph with the initial event and the start of main. */
    private static ExecutionGraph newGraph() {
        ExecutionGraph g = new ExecutionGraph();
        g.addEvent(Event.init());
        g.addEvent(startEvent(0, 0));
        return g;
    }

    /** The start event of a task, started by {@code by}; it is in no graph yet. */
    private static Event startEvent(long task, long by) {
        Event e = new Event(task, LocationStore.ThreadLocation, Event.Type.NOOP);
        e.setAttribute("thread_start", true);
        e.setAttribute("started_by", by);
        return e;
    }

    /** Adds the start of a task, started by the last event of {@code by}. */
    private static ExecutionGraphNode start(ExecutionGraph g, long task, long by) {
        ExecutionGraphNode n = g.addEvent(startEvent(task, by));
        g.trackThreadStarts(n);
        return n;
    }

    /** As {@link #start}, for a start that its starter did not wait for. */
    private static ExecutionGraphNode startWithoutWaiting(ExecutionGraph g, long task, long by) {
        Event e = startEvent(task, by);
        e.setAttribute("starter_waits", false);
        ExecutionGraphNode n = g.addEvent(e);
        g.trackThreadStarts(n);
        return n;
    }

    /** Adds a write of the field, last in the order of its writes. */
    private static ExecutionGraphNode write(ExecutionGraph g, long task) {
        ExecutionGraphNode n = g.addEvent(new Event(task, X, Event.Type.WRITE));
        g.trackCoherency(n);
        return n;
    }

    /** Adds a read of the field that reads from the given write. */
    private static ExecutionGraphNode read(ExecutionGraph g, long task, ExecutionGraphNode from) {
        ExecutionGraphNode n = g.addEvent(new Event(task, X, Event.Type.READ));
        g.setReadsFrom(n, from);
        return n;
    }

    /** The name of a node: {@code init} or {@code task.index}. */
    private static String name(Event.Key key) {
        return key.getTaskId() == null ? "init" : key.getTaskId() + "." + key.getTimestamp();
    }

    /** The names of the nodes, in the given order. */
    private static List<String> names(List<ExecutionGraphNode> order) {
        List<String> names = new ArrayList<>();
        for (ExecutionGraphNode n : order) {
            names.add(name(n.key()));
        }
        return names;
    }

    /** The node of the graph with the given name. */
    private static ExecutionGraphNode find(ExecutionGraph g, String name) {
        for (ExecutionGraphNode n : g.getAllEvents()) {
            if (name(n.key()).equals(name)) {
                return n;
            }
        }
        throw new AssertionError("no event " + name + " in " + names(g.getAllEvents()));
    }

    /** The events that the start is ordered before because its starter goes on with them. */
    private static List<String> resumes(ExecutionGraphNode start) {
        List<String> names = new ArrayList<>();
        for (Event.Key key : start.getSuccessors(Relation.StarterResumes)) {
            names.add(name(key));
        }
        return names;
    }

    /** The start is before the next event of its starter, and before no later one directly. */
    @Test
    public void startIsBeforeTheNextEventOfItsStarter() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = start(g, 1, 0);
        assertEquals(List.of(), resumes(started), "nothing follows the start yet");

        ExecutionGraphNode next = write(g, 0);
        write(g, 0);

        assertEquals(List.of("0.1"), resumes(started));
        assertTrue(next.hasPredecessor(started.key(), Relation.StarterResumes));
    }

    /** An event of the started task, or of a third one, is not the next event of the starter. */
    @Test
    public void eventsOfOtherTasksAddNoEdge() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode first = start(g, 1, 0);
        write(g, 0);
        ExecutionGraphNode second = start(g, 2, 0);
        write(g, 1);
        write(g, 2);

        assertEquals(List.of("0.1"), resumes(first));
        assertEquals(List.of(), resumes(second));
    }

    /**
     * Main starts task 1 and then task 2 with no event of its own in between: the first start is
     * before the second, and the second before main's next event.
     */
    @Test
    public void startIsBeforeTheNextStartOfItsStarter() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode first = start(g, 1, 0);
        ExecutionGraphNode second = start(g, 2, 0);
        assertEquals(List.of("2.0"), resumes(first));
        assertEquals(List.of(), resumes(second));

        ExecutionGraphNode next = write(g, 0);

        assertEquals(List.of("2.0"), resumes(first));
        assertEquals(List.of("0.1"), resumes(second));
        assertTrue(first.happensBefore(next));
        assertTrue(second.happensBefore(next));
    }

    /** A starter other than main: task 1 starts task 2 and goes on, and main is not affected. */
    @Test
    public void nestedStartIsBeforeTheNextEventOfItsOwnStarter() {
        ExecutionGraph g = newGraph();
        start(g, 1, 0);
        ExecutionGraphNode nested = start(g, 2, 1);
        ExecutionGraphNode ofMain = write(g, 0);
        assertEquals(List.of(), resumes(nested));

        ExecutionGraphNode ofStarter = write(g, 1);

        assertEquals(List.of("1.1"), resumes(nested));
        assertTrue(nested.happensBefore(ofStarter));
        assertFalse(nested.happensBefore(ofMain));
    }

    /** A start that its starter did not wait for is ordered with no later event of the starter. */
    @Test
    public void startWithoutWaitingIsNotBeforeTheNextEvent() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = startWithoutWaiting(g, 1, 0);
        ExecutionGraphNode next = write(g, 0);

        assertEquals(List.of(), resumes(started));
        assertFalse(started.happensBefore(next));
    }

    /** Of two starts made from the same event, only the one that was waited for gets the edge. */
    @Test
    public void onlyTheStartThatWasWaitedForIsBeforeTheNextEvent() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode notWaitedFor = startWithoutWaiting(g, 1, 0);
        ExecutionGraphNode waitedFor = start(g, 2, 0);
        ExecutionGraphNode next = write(g, 0);

        assertEquals(List.of(), resumes(notWaitedFor));
        assertEquals(List.of("0.1"), resumes(waitedFor));
        assertFalse(notWaitedFor.happensBefore(next));
        assertTrue(waitedFor.happensBefore(next));
    }

    /**
     * Main starts task 1 and waits, starts task 2 without waiting, and goes on. The first start is
     * reported before main does anything else, so it is before the second start and before main's
     * next event. The second start may be reported at any later time, so it is not before that
     * event, and the order of the first start and the event needs an edge of its own.
     */
    @Test
    public void startIsBeforeTheNextEventAcrossAStartWithoutWaiting() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode waitedFor = start(g, 1, 0);
        ExecutionGraphNode notWaitedFor = startWithoutWaiting(g, 2, 0);
        ExecutionGraphNode next = write(g, 0);

        assertEquals(List.of("2.0", "0.1"), resumes(waitedFor));
        assertEquals(List.of(), resumes(notWaitedFor));
        assertTrue(waitedFor.happensBefore(notWaitedFor));
        assertTrue(waitedFor.happensBefore(next));
        assertFalse(notWaitedFor.happensBefore(next));
        assertFalse(next.happensBefore(notWaitedFor));
    }

    /**
     * Main starts task 1 and waits, starts task 2 without waiting, starts task 3 and waits, and
     * goes on. The first start is before both later ones, and the third is before main's next
     * event, so the first is before that event without an edge of its own. The second start is
     * ordered with neither the third nor the event.
     */
    @Test
    public void startWithoutWaitingBetweenTwoOthersIsNotBeforeWhatFollows() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode first = start(g, 1, 0);
        ExecutionGraphNode notWaitedFor = startWithoutWaiting(g, 2, 0);
        ExecutionGraphNode third = start(g, 3, 0);
        ExecutionGraphNode next = write(g, 0);

        assertEquals(List.of("2.0", "3.0"), resumes(first));
        assertEquals(List.of(), resumes(notWaitedFor));
        assertEquals(List.of("0.1"), resumes(third));
        assertTrue(first.happensBefore(next));
        assertFalse(notWaitedFor.happensBefore(third));
        assertFalse(third.happensBefore(notWaitedFor));
        assertFalse(notWaitedFor.happensBefore(next));
        assertFalse(next.happensBefore(notWaitedFor));
    }

    /**
     * The clock of the starter's next event covers the start, and not the later events of the
     * started task.
     */
    @Test
    public void clockOfTheNextEventCoversTheStartOnly() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = start(g, 1, 0);
        ExecutionGraphNode ofStarted = write(g, 1);
        ExecutionGraphNode next = write(g, 0);

        assertTrue(started.happensBefore(next));
        assertFalse(ofStarted.happensBefore(next));
        assertFalse(next.happensBefore(ofStarted));

        g.recomputeVectorClocks();

        assertTrue(started.happensBefore(next), "after the clocks are computed again");
        assertFalse(ofStarted.happensBefore(next), "after the clocks are computed again");
    }

    /**
     * When the starter's next event is deleted, the event that takes its place is ordered after
     * the start in the same way.
     */
    @Test
    public void edgeIsAddedAgainAfterTheNextEventIsDeleted() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = start(g, 1, 0);
        write(g, 0);
        assertEquals(List.of("0.1"), resumes(started));

        g.restrict(started);
        assertEquals(List.of(), resumes(started));
        ExecutionGraphNode next = read(g, 0, g.getAllEvents().get(0));

        assertEquals(List.of("0.1"), resumes(started));
        assertTrue(started.happensBefore(next));
    }

    /**
     * A copy of the graph has the edge at both ends, between its own nodes. Deleting the next event
     * from the copy leaves the original as it is, and the copy orders the event that takes its
     * place.
     */
    @Test
    public void copyKeepsTheEdgeAndIsIndependent() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = start(g, 1, 0);
        write(g, 0);

        ExecutionGraph copy = g.clone();
        ExecutionGraphNode startedInCopy = find(copy, "1.0");
        ExecutionGraphNode nextInCopy = find(copy, "0.1");
        assertNotSame(started, startedInCopy);
        assertEquals(List.of("0.1"), resumes(startedInCopy));
        assertTrue(nextInCopy.hasPredecessor(startedInCopy.key(), Relation.StarterResumes));
        assertTrue(startedInCopy.happensBefore(nextInCopy));

        copy.restrict(startedInCopy);
        assertEquals(List.of(), resumes(startedInCopy));
        assertEquals(List.of("0.1"), resumes(started), "the original keeps its edge");

        ExecutionGraphNode replacement = read(copy, 0, copy.getAllEvents().get(0));
        assertEquals(List.of("0.1"), resumes(startedInCopy));
        assertTrue(startedInCopy.happensBefore(replacement));
    }

    /**
     * The graph is copied before the starter goes on: its next event, added to the copy, is
     * ordered after the start there, and the original gets no edge.
     */
    @Test
    public void copyOrdersTheNextEventAddedToIt() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = start(g, 1, 0);

        ExecutionGraph copy = g.clone();
        ExecutionGraphNode next = write(copy, 0);

        ExecutionGraphNode startedInCopy = find(copy, "1.0");
        assertEquals(List.of("0.1"), resumes(startedInCopy));
        assertTrue(startedInCopy.happensBefore(next));
        assertEquals(List.of(), resumes(started), "the original has no next event");
    }

    /**
     * The starter is blocked right after the start. A copy of the graph drops the blocking label,
     * and the event that the starter then adds to the copy is ordered after the start.
     */
    @Test
    public void edgeIsAddedAfterACopyDropsTheBlockingLabel() {
        ExecutionGraph g = newGraph();
        start(g, 1, 0);
        g.addBlockingLabel(0L);

        ExecutionGraph copy = g.clone();
        ExecutionGraphNode next = write(copy, 0);

        ExecutionGraphNode startedInCopy = find(copy, "1.0");
        assertEquals(List.of("0.1"), resumes(startedInCopy));
        assertTrue(startedInCopy.happensBefore(next));
    }

    /** Deleting a set of events with neither end of the edge in it keeps the edge. */
    @Test
    public void edgeIsKeptWhenASetOfOtherEventsIsDeleted() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = start(g, 1, 0);
        ExecutionGraphNode next = write(g, 0);
        ExecutionGraphNode ofStarted = write(g, 1);

        g.restrictBySet(Set.of(ofStarted.key()));
        g.recomputeVectorClocks();

        assertEquals(List.of("init", "0.0", "1.0", "0.1"), names(g.getAllEvents()));
        assertEquals(List.of("0.1"), resumes(started));
        assertTrue(next.hasPredecessor(started.key(), Relation.StarterResumes));
        assertTrue(started.happensBefore(next));
    }

    /**
     * When a set of events with the starter's next event in it is deleted, the edge goes with it,
     * and the event that takes its place is ordered after the start.
     */
    @Test
    public void edgeIsAddedAgainAfterASetWithTheNextEventIsDeleted() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode started = start(g, 1, 0);
        ExecutionGraphNode deleted = write(g, 0);
        write(g, 1);

        g.restrictBySet(Set.of(deleted.key()));
        g.recomputeVectorClocks();
        assertEquals(List.of(), resumes(started));
        ExecutionGraphNode next = read(g, 0, g.getAllEvents().get(0));

        assertEquals(List.of("0.1"), resumes(started));
        assertTrue(next.hasPredecessor(started.key(), Relation.StarterResumes));
        assertTrue(started.happensBefore(next));
    }

    /**
     * Main starts tasks 1 and 2 and writes. The second start and the write are deleted as a set
     * and made again: the first start is again before the second, and the second before the write.
     */
    @Test
    public void edgesAreAddedAgainAfterASetWithAStartIsDeleted() {
        ExecutionGraph g = newGraph();
        ExecutionGraphNode first = start(g, 1, 0);
        ExecutionGraphNode second = start(g, 2, 0);
        ExecutionGraphNode next = write(g, 0);

        g.restrictBySet(Set.of(second.key(), next.key()));
        g.recomputeVectorClocks();
        assertEquals(List.of("init", "0.0", "1.0"), names(g.getAllEvents()));
        assertEquals(List.of(), resumes(first));

        ExecutionGraphNode secondAgain = start(g, 2, 0);
        ExecutionGraphNode nextAgain = write(g, 0);
        assertEquals(List.of("2.0"), resumes(first));
        assertEquals(List.of("0.1"), resumes(secondAgain));
        assertTrue(first.happensBefore(nextAgain));
        assertTrue(secondAgain.happensBefore(nextAgain));
    }

    /**
     * Task 1 reads the initial value (1.1); then main starts task 2, task 2 writes {@code x} (2.1),
     * and main writes {@code x} (0.1). When the read is made to read from 0.1, the events added
     * after it that 0.1 does not depend on are deleted. That is 2.1 only: main's write comes after
     * the start 2.0, so the start stays, with its edge.
     */
    @Test
    public void backwardRevisitKeepsTheStartBeforeTheRevisitingWrite() {
        ExecutionGraph g = newGraph();
        start(g, 1, 0);
        ExecutionGraphNode read = read(g, 1, g.getAllEvents().get(0));
        start(g, 2, 0);
        write(g, 2);
        // A revisit is computed before the write gets its place in the order of the writes.
        ExecutionGraphNode write = g.addEvent(new Event(0L, X, Event.Type.WRITE));

        ExecutionGraph revisited = g.revisitView(write, read).getRestrictedGraph();

        assertEquals(
                List.of("init", "0.0", "1.0", "1.1", "2.0", "0.1"),
                names(revisited.getAllEvents()));
        assertEquals(List.of("2.0"), resumes(find(revisited, "1.0")));
        assertEquals(List.of("0.1"), resumes(find(revisited, "2.0")));
        assertTrue(find(revisited, "2.0").happensBefore(find(revisited, "0.1")));
        assertTrue(
                find(revisited, "1.1")
                        .hasPredecessor(find(revisited, "0.1").key(), Relation.ReadsFrom));
    }

    /**
     * Main starts tasks 1 and 2; task 1 starts task 3 and task 2 starts task 4. With the events
     * handled by {@link Algo}, no start has a {@link Relation#ThreadCreation} edge, and the starts
     * made by different tasks are not ordered in either direction.
     */
    @Test
    public void startsOfDifferentTasksAreNotOrdered() {
        Algo algo = new Algo();
        algo.updateEvent(startEvent(0, 0));
        algo.updateEvent(startEvent(1, 0));
        algo.updateEvent(startEvent(2, 0));
        algo.updateEvent(startEvent(3, 1));
        algo.updateEvent(startEvent(4, 2));

        ExecutionGraph g = algo.getExecutionGraph();
        Map<String, ExecutionGraphNode> nodes = new HashMap<>();
        for (ExecutionGraphNode n : g.getAllEvents()) {
            nodes.put(name(n.key()), n);
            assertEquals(
                    List.of(), n.getSuccessors(Relation.ThreadCreation), "from " + name(n.key()));
        }
        assertEquals(6, nodes.size());
        assertFalse(nodes.get("3.0").happensBefore(nodes.get("4.0")));
        assertFalse(nodes.get("4.0").happensBefore(nodes.get("3.0")));
        assertTrue(nodes.get("1.0").happensBefore(nodes.get("2.0")), "both started by main");
    }

    /**
     * Main starts task 1, writes {@code x} (0.1) and writes it again (0.2). Task 1 reads the first
     * write (1.1) and writes (1.2) between the two.
     */
    private static ExecutionGraph writeBetweenTheStartersWrites() {
        ExecutionGraph g = newGraph();
        start(g, 1, 0);
        ExecutionGraphNode first = write(g, 0);
        read(g, 1, first);
        write(g, 1);
        write(g, 0);
        return g;
    }

    /** The order taken from the graph has the start 1.0 before main's next event 0.1. */
    @Test
    public void sortedGraphHasTheStartBeforeTheNextEvent() {
        assertEquals(
                List.of("init", "0.0", "1.0", "0.1", "1.1", "1.2", "0.2"),
                names(writeBetweenTheStartersWrites().checkConsistency()));
    }

    /**
     * The replay schedule of the same graph. Each entry carries the task to run (numbered from 1;
     * a start is run by its starter) and the location of the event before it. The start is the
     * first entry, and the thread location is that of the entry after it only: the location of
     * {@code x} is never expected at the start.
     */
    @Test
    public void replayScheduleExpectsTheThreadLocationAtTheStart() {
        List<SchedulingChoiceWrapper> schedule =
                ExecutionGraph.getTaskSchedule(writeBetweenTheStartersWrites().checkConsistency());
        List<String> entries = new ArrayList<>();
        for (SchedulingChoiceWrapper entry : schedule) {
            String location = "none";
            if (entry.hasLocation()) {
                location =
                        entry.location().equals(LocationStore.ThreadLocation)
                                ? "thread"
                                : entry.location().toString();
            }
            String task = entry.choice().isEnd() ? "end" : entry.choice().getTaskId().toString();
            entries.add(task + "@" + location);
        }
        assertEquals(
                List.of(
                        "1@none", // main starts task 1: 1.0
                        "1@thread", // 0.1
                        "2@" + X, // 1.1
                        "2@" + X, // 1.2
                        "1@" + X, // 0.2
                        "end@" + X),
                entries);
    }

    /**
     * Task 1 writes {@code x} and starts task 3; then task 2 starts task 4, which reads the initial
     * value. The read is before the write, so task 4 has to be started before task 3, although
     * task 3 was started first when the graph was built. Such an order exists.
     */
    @Test
    public void startsAreReorderedWhenAReadRequiresIt() {
        ExecutionGraph g = newGraph();
        start(g, 1, 0);
        start(g, 2, 0);
        write(g, 1);
        start(g, 3, 1);
        start(g, 4, 2);
        read(g, 4, g.getAllEvents().get(0));

        List<String> order = names(g.checkConsistency());

        assertEquals(8, order.size(), "a consistent graph gives all its events: " + order);
        assertTrue(order.indexOf("4.0") < order.indexOf("4.1"), order.toString());
        assertTrue(order.indexOf("4.1") < order.indexOf("1.1"), order.toString());
        assertTrue(order.indexOf("1.1") < order.indexOf("3.0"), order.toString());
    }

    /** The runtime's start event with the given {@code starterWaits}, or without it if null. */
    private static Event fromRuntime(Boolean starterWaits) {
        Map<String, Object> params = new HashMap<>();
        params.put("startedBy", 1L);
        if (starterWaits != null) {
            params.put("starterWaits", starterWaits);
        }
        List<Event> events =
                EventFactory.fromRuntimeEvent(
                        new JmcRuntimeEvent(JmcRuntimeEvent.Type.START_EVENT, 2L, params));
        assertEquals(1, events.size());
        return events.get(0);
    }

    /** A starter waits for its start unless the runtime's event says that it does not. */
    @Test
    public void starterWaitsUnlessTheRuntimeEventSaysOtherwise() {
        assertTrue(EventUtils.starterWaits(fromRuntime(null)));
        assertTrue(EventUtils.starterWaits(fromRuntime(true)));
        assertFalse(EventUtils.starterWaits(fromRuntime(false)));
    }
}
