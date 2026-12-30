package org.mpi_sws.jmc.mp.obligation;

import org.mpi_sws.jmc.api.mp.Channel;
import org.mpi_sws.jmc.api.mp.Nondet;
import org.mpi_sws.jmc.mp.events.CommunicationModel;
import org.mpi_sws.jmc.mp.events.Tid;
import org.mpi_sws.jmc.mp.symbolic.SymInt;
import org.mpi_sws.jmc.runtime.HaltCheckerException;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.ThreadExit;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * The body of a process: performs at most {@code budget} operations of its state machine, starting in the state of its
 * slot, and publishes each state it reaches (DESIGN-P1, 10.1). The computation after the last operation is done too.
 *
 * <p>An assertion that fails in it gives the state {@code err} and ends the process normally. Whatever else the code of
 * the program throws ends the run as unsupported; what JMC throws to end a thread or an execution is passed on.
 */
final class Driver implements Runnable {

    /** Ends the process, and with it the check, after the reason was recorded in the slot. */
    private static final class Unsupported extends RuntimeException {
        private static final long serialVersionUID = 1L;

        Unsupported(String why, Throwable cause) {
            super(why, cause);
        }
    }

    private final StateMachineProgram.Process process;
    private final int budget;
    private final Slot slot;
    private final Map<String, Tid> tids;
    private final Shapes shapes;
    private final Set<String> parameters;

    Driver(StateMachineProgram.Process process, int budget, Slot slot, Map<String, Tid> tids, Shapes shapes,
           Set<String> parameters) {
        this.process = process;
        this.budget = budget;
        this.slot = slot;
        this.tids = tids;
        this.shapes = shapes;
        this.parameters = parameters;
    }

    @Override
    public void run() {
        Slot.CURRENT.set(slot);
        try {
            steps();
        } finally {
            Slot.CURRENT.remove();
        }
    }

    private void steps() {
        State s = slot.state();
        for (int ops = 0; ops < budget && !s.isError(); ops++) {
            State now = s;
            Operation op = askTwice("operation", now, null, () -> process.machine().operation(now));
            check(now, op);
            if (op instanceof Operation.Stop) {
                break;
            }
            slot.waitsAt(op);
            Value answer = perform(op);
            slot.answered(answer);
            s = next(now, answer);
            slot.reached(s);
        }
        slot.done();
    }

    private Value perform(Operation op) {
        if (op instanceof Operation.Send send) {
            Channel.send(CommunicationModel.ASYN, tids.get(send.to()), send.value());
            return Value.BOTTOM;
        }
        if (op instanceof Operation.Receive r) {
            Set<String> kinds = r.kinds();
            return r.blocking()
                    ? Channel.recv(CommunicationModel.ASYN, Value.class, v -> kinds.contains(v.kind()))
                    : Channel.tryRecv(CommunicationModel.ASYN, Value.class, v -> kinds.contains(v.kind()))
                            .orElse(Value.BOTTOM);
        }
        List<Value> options = ((Operation.Choose) op).options();
        return options.get(Nondet.chooseIndex(options.size()));
    }

    private State next(State s, Value answer) {
        State next;
        try {
            next = askTwice("next", s, answer, () -> process.machine().next(s, answer));
        } catch (AssertionError failed) {
            slot.assertionFailed(String.valueOf(failed.getMessage()));
            slot.returned("next", s, answer, State.ERR);
            return State.ERR;
        }
        refuse(shapes.state(process.name(), next));
        refuseForeign(next.data(), "the state " + next);
        return next;
    }

    /**
     * Calls the code of the program, and again if the first call raised no event: the two answers must be equal. A call
     * with a condition is not repeated, since its events would be raised twice. This finds a random value or a clock
     * that changes the answer at once; {@link Transitions} compares the calls of all executions.
     */
    private <T> T askTwice(String method, State s, Value answer, Supplier<T> code) {
        int before = slot.events();
        T first = ask(method, s, code);
        slot.returned(method, s, answer, first);
        if (slot.events() != before) {
            return first;
        }
        Object second;
        try {
            second = code.get();
        } catch (Throwable e) {
            if (isOfJmc(e)) {
                throw e;
            }
            second = e;
        }
        if (slot.events() != before || !first.equals(second)) {
            throw unsupported("the transition function is not a function: " + method + " in the state " + s + " gave "
                    + first + " and, called again with the same arguments, " + second, null);
        }
        return first;
    }

    /** Whether JMC throws this to end a thread or an execution. */
    private static boolean isOfJmc(Throwable e) {
        return e instanceof ThreadExit || e instanceof HaltTaskException || e instanceof HaltExecutionException
                || e instanceof HaltCheckerException;
    }

    /** Calls the code of the program. An {@link AssertionError} of {@code next} is passed on. */
    private <T> T ask(String method, State s, Supplier<T> code) {
        T answer;
        try {
            answer = code.get();
        } catch (Throwable e) {
            if (isOfJmc(e)) {
                throw e;
            }
            if (e instanceof AssertionError && method.equals("next")) {
                throw e;
            }
            if (e instanceof LinkageError) {
                slot.linkageError();
            }
            // First without a text, which can fail for lack of memory or stack.
            slot.unsupported("the code of a process threw an exception");
            throw unsupported(method + " of process " + process.name() + " threw in the state " + s + ": " + e, e);
        }
        if (answer == null) {
            throw unsupported(method + " of process " + process.name() + " gave null in the state " + s, null);
        }
        return answer;
    }

    /** Refuses an operation outside the fragment before it raises an event. */
    private void check(State s, Operation op) {
        refuse(shapes.operation(process.name(), s, op));
        if (op instanceof Operation.Send send) {
            if (!tids.containsKey(send.to())) {
                throw unsupported("a message is sent to " + send.to() + ", which is no process", null);
            }
            if (send.value().isBottom()) {
                throw unsupported("⊥ is sent", null);
            }
            refuse(shapes.value(send.value()));
            refuseForeign(send.value().data(), "the message " + send.value());
        } else if (op instanceof Operation.Choose c) {
            Set<Value> different = new HashSet<>(c.options());
            if (different.size() == 1) {
                // The API raises no event for it, but in the theory it is one: the length would be wrong.
                throw unsupported("a choice from the one value " + c.options().get(0) + " in the state " + s
                        + "; it is no choice: merge it into the preceding next()", null);
            }
            if (different.isEmpty() || different.size() < c.options().size()) {
                throw unsupported("the choice set " + c.options() + " in the state " + s
                        + " is empty or has a value twice", null);
            }
            for (Value v : c.options()) {
                if (v.isBottom() || !v.data().stream().allMatch(a -> a.isConstant())) {
                    throw unsupported("the option " + v + " of a choice is not a value with constant data", null);
                }
                refuse(shapes.value(v));
            }
        }
    }

    private void refuseForeign(List<SymInt> data, String where) {
        Set<String> used = new TreeSet<>();
        data.forEach(a -> Terms.variables(a, used));
        used.removeAll(parameters);
        if (!used.isEmpty()) {
            throw unsupported(foreign(where, used), null);
        }
    }

    /** The refusal of variables that are not parameters of the template. */
    static String foreign(String where, Set<String> variables) {
        return where + " has the variables " + variables + ", which do not come from the template; the code of a"
                + " process must take its data from its state and the answers";
    }

    private void refuse(String why) {
        if (why != null) {
            throw unsupported(why, null);
        }
    }

    private Unsupported unsupported(String why, Throwable cause) {
        slot.unsupported("process " + process.name() + ": " + why);
        return new Unsupported(why, cause);
    }
}
