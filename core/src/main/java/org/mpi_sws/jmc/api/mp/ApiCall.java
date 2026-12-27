package org.mpi_sws.jmc.api.mp;

import org.mpi_sws.jmc.runtime.HaltExecutionException;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;
import org.mpi_sws.jmc.strategies.mp.ApiCallers;
import org.mpi_sws.jmc.strategies.mp.CallMarks;
import org.mpi_sws.jmc.strategies.mp.CheckpointAware;
import org.mpi_sws.jmc.strategies.mp.TrustedFailures;

/**
 * How the operations of this package begin and build their events, depending on the installed strategy.
 *
 * <p><b>Under a strategy that judges failures itself</b> ({@link TrustedFailures}): each operation is marked on the
 * calling process, or on main while it runs the initialiser, as its first action, before its argument checks ({@link
 * CallMarks}), and the events it raises are {@linkplain #event not formatted}.
 *
 * <p><b>Contract for every other strategy</b> (item R12 of DESIGN-A 10.4). Events, their order and parameters, the
 * exceptions of the operations, also for invalid arguments, and the life of the threads are as before these strategies
 * existed. No mark is set. What differs:
 * <ul>
 *   <li>{@link JmcRuntime} is initialised before the arguments of an operation are checked, not after.
 *       {@link MpThread} is not: a failure of its initialisation does not replace that of an argument check.
 *   <li>The installed strategy is looked up (two field reads and a type test) at the begin of each operation ({@code
 *       send}, {@code recv}, {@code tryRecv}, a choice of at least two, {@code Symbolic.eval} of a condition that is
 *       no constant, {@code assume(false)}, {@code self}, {@code spawn}, {@code spawnDaemon}, {@code create},
 *       {@code createDaemon}, {@code Pending.tid}, {@code Pending.start}, {@code Handle.await}; {@code
 *       checkpoint} did so before), in {@code runMain}, at each event, at the creation of a process, in
 *       the public constructors and methods of {@code MpThread} that only JMC may use, before the
 *       harness, and in the symbolic {@code JmcAssert.check}.
 *   <li>{@link ApiCallers#note} reads one more field at the begin of each operation, and of {@code
 *       JmcAssert.check(boolean)}.
 *   <li>A process object has a few more fields. No additional object is allocated for an operation or a process. Once
 *       in a JVM, this class and those it refers to are initialised, and {@code MpThread} makes one static field
 *       updater.
 *   <li>Stack traces show the helper methods ({@code start0}, {@code join0}, {@code make}, those of this class).
 * </ul>
 */
final class ApiCall {

    private ApiCall() {}

    /**
     * Begins an operation: its first statement. Only the lookup of the strategy comes before the mark; the classes it
     * needs are initialised before a cutoff run starts.
     *
     * @param operation the name of the operation, for a refusal
     * @return the marks of the calling process, or of main while it runs the initialiser, to be passed to {@link
     *     MpThread#confirm} and {@link MpThread#exitCall}; {@code null} on another thread, and under a strategy that
     *     does not judge failures
     */
    static CallMarks enter(String operation) {
        if (JmcRuntime.strategy() instanceof TrustedFailures) {
            return MpThread.enterCall(operation);
        }
        // A cutoff run may have begun and not yet have installed its strategy.
        ApiCallers.note();
        return null;
    }

    /** As {@link #enter}, for {@code checkpoint}, which asks every strategy that uses checkpoints for a refusal. */
    static CallMarks enterCheckpoint(CheckpointAware strategy) {
        CallMarks marks = strategy instanceof TrustedFailures s ? MpThread.mark(s) : null;
        refuseInEvaluation(strategy, "checkpoint");
        return marks;
    }

    /** Throws if the strategy finds that the calling thread is evaluating program code for it. */
    static void refuseInEvaluation(CheckpointAware strategy, String operation) {
        if (strategy.refuseCallInEvaluation()) {
            throw HaltExecutionException.error(operation + " inside a guard");
        }
    }

    /**
     * The event to raise in place of {@code event}. Under a strategy that judges failures itself, the same parameters
     * in an event whose text leaves them out: the runtime formats events for its log, and the {@code toString} of a
     * guard or a message is code of the program, which the program does not call itself (R5).
     */
    static JmcRuntimeEvent event(JmcRuntimeEvent event) {
        return JmcRuntime.strategy() instanceof TrustedFailures ? new Unformatted(event) : event;
    }

    /** An event whose text does not contain its parameters. */
    private static final class Unformatted extends JmcRuntimeEvent {

        Unformatted(JmcRuntimeEvent e) {
            super(e.getType(), e.getTaskId(), e.getParams());
        }

        @Override
        public String toString() {
            return "RuntimeEvent{type=" + getType() + ", taskId=" + getTaskId() + "}";
        }
    }
}
