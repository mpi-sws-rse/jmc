package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.mp.events.EventKey;
import org.mpi_sws.jmc.mp.events.MpLabel;
import org.mpi_sws.jmc.mp.graph.ExecutionGraph;
import org.mpi_sws.jmc.mp.graph.GraphEvent;
import org.mpi_sws.jmc.strategies.must.IterationListener;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The execution of the theory behind the graph of an iteration (TS.md 1.6; DESIGN-P1 10.3): the events of the
 * environment and of the processes, renumbered, without main, conditions and blocks.
 *
 * <p>The graph and what the processes have recorded are two accounts of the same execution. They are compared event by
 * event, and every difference ends the obligation: the length of the execution, and so which obligation applies, must
 * not rest on the graph alone, in which an operation without an event is missing.
 *
 * @param steps the events in the order of the exploration
 * @param unread the messages in flight at the end, those of the environment included
 * @param length the number of events of the processes
 * @param conditions the conditions of each process with their outcomes, in its order
 */
record Fragment(List<Step> steps, List<InFlight> unread, int length,
                Map<String, List<MpLabel.Constraint>> conditions) {

    private static final long MAIN = 1L;

    /**
     * The fragment of a finished iteration.
     *
     * @param f the iteration
     * @param names the process names in order
     * @param roles the role of the environment, then those of the processes in order
     * @param slots the slots in the order of the processes
     * @param sent the messages of the environment in order
     * @throws Stopped if the graph and the slots do not agree, or a process stands where the theory has no state
     */
    static Fragment of(IterationListener.Finished f, List<String> names, List<String> roles, List<Slot> slots,
                       List<InFlight> sent) throws Stopped {
        ExecutionGraph g = f.graph();
        Map<Long, String> nameOf = names(f, names, roles);
        Map<EventKey, Step> steps = new HashMap<>();
        Map<String, List<GraphEvent>> events = new HashMap<>();
        List<GraphEvent> ordered = new ArrayList<>();
        events.put(StateMachineProgram.ENVIRONMENT, new ArrayList<>());
        names.forEach(n -> events.put(n, new ArrayList<>()));
        for (GraphEvent e : g.eventsInInsertionOrder()) {
            long id = e.key().tid();
            boolean block = e.label() instanceof MpLabel.Block;
            if (id == MAIN) {
                agree(block, "main has the event " + e);
                continue;
            }
            String name = nameOf.get(id);
            agree(name != null, "the event " + e + " is of no known process");
            if (block) {
                blockedAtItsState(name, names, slots, e.key().idx() == g.thread(id).size() - 1);
            } else if (!(e.label() instanceof MpLabel.Constraint)) {
                events.get(name).add(e);
                ordered.add(e);
            }
        }
        // Sends first: a receive names its send, which can be later in the order of the exploration.
        for (boolean sends : new boolean[] {true, false}) {
            for (Map.Entry<String, List<GraphEvent>> t : events.entrySet()) {
                for (int i = 0; i < t.getValue().size(); i++) {
                    GraphEvent e = t.getValue().get(i);
                    if (e.isSend() == sends) {
                        steps.put(e.key(), step(g, e, t.getKey(), i, nameOf, steps, names, slots));
                    }
                }
            }
        }
        compareEnvironment(events.get(StateMachineProgram.ENVIRONMENT), steps, sent);
        List<InFlight> unread = new ArrayList<>();
        for (GraphEvent e : g.sends()) {
            if (g.readerOf(e.key()).isEmpty()) {
                Step s = steps.get(e.key());
                unread.add(new InFlight(s.partner(), s.value()));
            }
        }
        int length = 0;
        Map<String, List<MpLabel.Constraint>> conditions = new HashMap<>();
        for (int t = 0; t < names.size(); t++) {
            compare(names.get(t), events.get(names.get(t)), steps, slots.get(t));
            atItsEnd(names.get(t), slots.get(t), g.thread(idOf(nameOf, names.get(t))), unread);
            length += events.get(names.get(t)).size();
            List<MpLabel.Constraint> own = new ArrayList<>();
            for (GraphEvent e : g.thread(idOf(nameOf, names.get(t)))) {
                if (e.label() instanceof MpLabel.Constraint c) {
                    own.add(c);
                }
            }
            conditions.put(names.get(t), own);
        }
        return new Fragment(ordered.stream().map(e -> steps.get(e.key())).toList(), List.copyOf(unread), length,
                conditions);
    }

    /** The name of each task but main, by the role it was created with. */
    private static Map<Long, String> names(IterationListener.Finished f, List<String> names, List<String> roles)
            throws Stopped {
        Map<Long, String> nameOf = new HashMap<>();
        for (Map.Entry<Long, String> e : f.roles().entrySet()) {
            int i = roles.indexOf(e.getValue());
            agree(i >= 0, "task " + e.getKey() + " was not created by the runner");
            nameOf.put(e.getKey(), i == 0 ? StateMachineProgram.ENVIRONMENT : names.get(i - 1));
        }
        agree(nameOf.size() == roles.size() && nameOf.values().stream().distinct().count() == roles.size(),
                "the tasks " + f.roles() + " are not the environment and the processes");
        return nameOf;
    }

    private static long idOf(Map<Long, String> nameOf, String name) {
        return nameOf.entrySet().stream().filter(e -> e.getValue().equals(name)).findFirst().orElseThrow().getKey();
    }

    private static Step step(ExecutionGraph g, GraphEvent e, String name, int index, Map<Long, String> nameOf,
                             Map<EventKey, Step> sends, List<String> names, List<Slot> slots) throws Stopped {
        if (e.label() instanceof MpLabel.Send s) {
            String to = nameOf.get(s.dst().raw());
            agree(to != null && s.value() instanceof Value, "the event " + e + " is no send of the program");
            return new Step(name, index, Step.Kind.SEND, (Value) s.value(), to, -1);
        }
        if (e.label() instanceof MpLabel.Recv) {
            EventKey source = g.rf(e.key()).orElse(null);
            agree(source != null != g.readsBottom(e.key()), "the receive " + e + " has no answer");
            if (source == null) {
                return new Step(name, index, Step.Kind.RECEIVE, Value.BOTTOM, null, -1);
            }
            Step s = sends.get(source);
            agree(s != null && s.partner().equals(name), "the receive " + e + " reads no message sent to it");
            return new Step(name, index, Step.Kind.RECEIVE, s.value(), s.process(), s.index());
        }
        agree(e.label() instanceof MpLabel.Nondet, "the event " + e + " is none of the theory");
        int t = names.indexOf(name);
        agree(t >= 0, "the environment has the event " + e);
        // The choice set comes from the state in which the choice was made.
        List<Slot.Performed> performed = slots.get(t).performed();
        MpLabel.Nondet c = (MpLabel.Nondet) e.label();
        agree(index < performed.size() && performed.get(index).operation() instanceof Operation.Choose o
                && o.options().size() == c.optionCount(), "the choice " + e + " of " + name + " is no operation of it");
        Operation.Choose o = (Operation.Choose) performed.get(index).operation();
        return new Step(name, index, Step.Kind.CHOOSE, o.options().get(c.chosen()), null, -1);
    }

    private static void compareEnvironment(List<GraphEvent> events, Map<EventKey, Step> steps, List<InFlight> sent)
            throws Stopped {
        agree(events.size() == sent.size(), "the environment has " + events.size() + " events for " + sent.size()
                + " messages in flight");
        for (int i = 0; i < sent.size(); i++) {
            Step s = steps.get(events.get(i).key());
            agree(s.kind() == Step.Kind.SEND && s.partner().equals(sent.get(i).to())
                    && s.value().equals(sent.get(i).value()), "the environment did not send " + sent.get(i));
        }
    }

    /** The events of a process are the operations that it has completed, with the same answers. */
    private static void compare(String name, List<GraphEvent> events, Map<EventKey, Step> steps, Slot slot)
            throws Stopped {
        List<Slot.Performed> performed = slot.performed();
        agree(events.size() == performed.size(), "process " + name + " has " + events.size() + " events and completed "
                + performed.size() + " operations");
        for (int i = 0; i < events.size(); i++) {
            Step s = steps.get(events.get(i).key());
            Operation op = performed.get(i).operation();
            Value answer = performed.get(i).answer();
            boolean same;
            if (op instanceof Operation.Send send) {
                same = s.kind() == Step.Kind.SEND && s.partner().equals(send.to()) && s.value().equals(send.value());
            } else if (op instanceof Operation.Receive r) {
                same = events.get(i).label() instanceof MpLabel.Recv label && label.blocking() == r.blocking()
                        && s.value().equals(answer)
                        && (answer.isBottom() ? !r.blocking() : r.kinds().contains(answer.kind()));
            } else {
                same = s.kind() == Step.Kind.CHOOSE && s.value().equals(answer);
            }
            agree(same, "the event " + s + " is not the operation " + op + " with the answer " + answer);
        }
    }

    private static void blockedAtItsState(String name, List<String> names, List<Slot> slots, boolean last)
            throws Stopped {
        int t = names.indexOf(name);
        agree(t >= 0 && last, "the environment is blocked, or " + name + " has events after its block");
        Slot.Phase phase = slots.get(t).phase();
        if (phase == Slot.Phase.COMPUTING || phase == Slot.Phase.READY) {
            throw new Stopped(Answer.UNSUPPORTED, "process " + name + " is blocked inside its code, at a failed assume;"
                    + " a failed assume must be a state with the operation stop");
        }
        agree(phase == Slot.Phase.WAITING, "process " + name + " is blocked and has ended");
    }

    /** The process cannot go on: it has ended, or it waits for a message and there is none for it. */
    private static void atItsEnd(String name, Slot slot, List<GraphEvent> events, List<InFlight> unread)
            throws Stopped {
        if (slot.phase() == Slot.Phase.DONE) {
            return;
        }
        agree(slot.phase() == Slot.Phase.WAITING && slot.waiting() instanceof Operation.Receive r && r.blocking()
                        && !events.isEmpty() && events.get(events.size() - 1).label() instanceof MpLabel.Block,
                "process " + name + " neither has ended nor waits for a message: " + slot.phase());
        Operation.Receive r = (Operation.Receive) slot.waiting();
        for (InFlight m : unread) {
            agree(!m.to().equals(name) || !r.kinds().contains(m.value().kind()),
                    "process " + name + " is blocked although it could receive " + m);
        }
    }

    private static void agree(boolean holds, String otherwise) throws Stopped {
        if (!holds) {
            throw new Stopped(Answer.INTERNAL_ERROR, otherwise + " (a defect of JMC, or the code of a process uses the"
                    + " message-passing API itself)");
        }
    }
}
