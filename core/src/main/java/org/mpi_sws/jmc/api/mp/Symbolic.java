package org.mpi_sws.jmc.api.mp;

import org.mpi_sws.jmc.api.util.statements.JmcAssert;
import org.mpi_sws.jmc.mp.symbolic.SymBool;
import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.runtime.JmcUnsupportedEventException;
import org.mpi_sws.jmc.runtime.scheduling.PrimitiveValue;
import org.mpi_sws.jmc.strategies.mp.ApiCallers;
import org.mpi_sws.jmc.strategies.mp.AssertionSummariser;
import org.mpi_sws.jmc.strategies.mp.CallMarks;

import java.util.Objects;

/**
 * Branching on symbolic conditions ({@link SymBool}, made from {@link org.mpi_sws.jmc.mp.symbolic.SymInt}s). The
 * outcome is chosen by the scheduling strategy through an {@code MP_CONSTRAINT_EVENT}, never in this class.
 *
 * <p><b>Only {@code must} answers the event, and only with a solver</b> (the check's setting {@code solver = "z3"}): it
 * explores each outcome that is possible with the conditions before it. Integers are mathematical, without overflow. A
 * condition must be asked for by a process, not by main. Without a solver, in a mode that has no symbolic conditions,
 * and under every other strategy, the condition is refused with a message that names the feature. The checking then
 * ends with an error, also if the program catches the exception.
 *
 * <p>Two more cases end the check with an error that is not one of the program. "Not supported": a send could be read
 * by an earlier receive of another process, but this would undo a condition that was asked for after that receive.
 * "Verdict unknown": the solver failed, or did not decide a condition within its time limit, which is 60 seconds for
 * each of the two outcomes. Then the check says nothing about the program.
 *
 * <p>A condition without variables is a constant, not a choice: it is answered here, without an event.
 *
 * <p>Must not be called inside a receive guard. What these methods throw besides a failed check is JMC control flow and
 * must propagate; see {@link Channel}.
 */
public final class Symbolic {

    private Symbolic() {}

    /**
     * The truth value of a condition in this execution.
     *
     * @param formula the condition
     * @return its outcome
     * @throws HaltExecutionException if the strategy refuses the condition
     * @throws JmcUnsupportedEventException if the strategy does not answer
     */
    public static boolean eval(SymBool formula) {
        ApiCallers.note();
        Objects.requireNonNull(formula, "formula");
        if (formula.isConstant()) {
            return formula.constantValue();
        }
        CallMarks caller = ApiCall.enter("eval");
        MpThread.exitIfStale();
        // A guard may run on the scheduler thread, where there is no current task to ask for.
        boolean inGuard = JmcRuntime.strategy() instanceof AssertionSummariser s && s.evaluatingGuard();
        JmcRuntimeEvent event =
                new JmcRuntimeEvent.Builder()
                        .type(JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT)
                        .taskId(inGuard ? Long.valueOf(0) : JmcRuntime.currentTask())
                        .param("formula", formula)
                        .build();
        MpThread.exitIfStale();
        if (inGuard) {
            // The strategy records the refusal and throws; to yield here would pause the thread inside the strategy.
            JmcRuntime.updateEvent(ApiCall.event(event));
            throw HaltExecutionException.error("a symbolic condition inside a receive guard is not supported");
        }
        Object answer = JmcRuntime.updateEventAndYield(ApiCall.event(event));
        MpThread.exitIfStale();
        MpThread.confirm(caller, answer);
        if (!(answer instanceof PrimitiveValue pv)) {
            throw new JmcUnsupportedEventException(
                    JmcRuntimeEvent.Type.MP_CONSTRAINT_EVENT,
                    "the configured strategy (no PrimitiveValue came back; got " + answer + ")");
        }
        boolean outcome = pv.asBoolean();
        MpThread.exitCall(caller);
        return outcome;
    }

    /**
     * Fails, as {@link JmcAssert#check(boolean)}, in the executions in which the condition is false.
     *
     * @param formula the condition
     */
    public static void check(SymBool formula) {
        if (!eval(formula)) {
            JmcAssert.check(false);
        }
    }

    /**
     * Fails, as {@link JmcAssert#check(boolean, String)}, in the executions in which the condition is false.
     *
     * @param formula the condition
     * @param message the failure message
     */
    public static void check(SymBool formula, String message) {
        if (!eval(formula)) {
            JmcAssert.check(false, message);
        }
    }

    /**
     * Blocks the calling process, as {@link MpProcess#assume}, in the executions in which the condition is false.
     *
     * @param formula the condition
     */
    public static void assume(SymBool formula) {
        if (!eval(formula)) {
            MpProcess.assume(false);
        }
    }
}
