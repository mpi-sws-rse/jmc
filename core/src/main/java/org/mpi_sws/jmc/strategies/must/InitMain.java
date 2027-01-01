package org.mpi_sws.jmc.strategies.must;

import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.checker.JmcTestTarget;
import org.mpi_sws.jmc.runtime.HaltTaskException;
import org.mpi_sws.jmc.runtime.JmcRuntime;

/**
 * The main task of a cutoff run (item R10 of DESIGN-A 10.4): runs the initialiser, which creates and starts the
 * processes, and then waits until the strategy ends the iteration by blocking task 1. If there is a verdict already, it
 * ends the iteration itself. No code of the program is on main's stack after the initialiser has returned, so the block
 * unwinds none.
 */
@JmcIgnoreInstrumentation
final class InitMain implements JmcTestTarget {

    private final Runnable init;
    private final RunControl control;

    InitMain(Runnable init, RunControl control) {
        this.init = init;
        this.control = control;
    }

    @Override
    public String name() {
        return "cutoff-run";
    }

    /** Never returns normally, so the checker raises no end event for main. */
    @Override
    public void invoke() {
        boolean returned = false;
        try {
            init.run();
            returned = true;
        } catch (Throwable t) {
            // Only its class name is used. If a verdict ended the iteration during init, the first one stays.
            control.latch(Verdict.unknown(Verdict.Reason.INIT_FAILED, 0, t.getClass().getName(),
                    "the initialiser threw"));
        }
        // A flag left set by the initialiser is not part of the program any more; it would break main's wait below.
        Thread.interrupted();
        if (returned) {
            control.initialised();
        }
        if (control.latched()) {
            // No wait. After a failed wait in the initialiser the runtime may have another current task or none, so
            // that the yield would wait for a task that nobody resumes, or its scheduler may have ended.
            throw HaltTaskException.blocked(1L);
        }
        String end;
        try {
            JmcRuntime.yield();
            end = "main was resumed after the initialiser";
        } catch (HaltTaskException e) {
            throw e;
        } catch (Throwable t) {
            // If a failed step has ended this wait, that is the reason.
            control.latchLostScheduler();
            end = "main's wait failed: " + t.getClass().getName();
        }
        control.latch(Verdict.unknown(Verdict.Reason.ENGINE, end));
        throw HaltTaskException.blocked(1L);
    }
}
