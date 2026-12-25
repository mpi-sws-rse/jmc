package org.mpi_sws.jmc.mp.cutoff;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.util.function.BooleanSupplier;

/**
 * Holds threads of the runtime at its log statements, to get one order of the threads. A filter of log4j is asked on
 * the logging thread also if the level is off, so the debug log stays off, and nothing of the runtime is changed. It
 * depends on three texts of {@code JmcRuntime} and {@code Scheduler}; if one changes, {@link #reached} stays false.
 *
 * <p>The order is that of finding G1 of the second review: process 2 has raised START, and is held before it yields;
 * main leaves the initialiser and yields; the scheduler takes that wake-up, and process 2 is let go until its future
 * exists; from there on the scheduler takes a wake-up only when the process chosen last has ended. Every hold ends
 * when a verdict is latched, so a tool that sees the failure is not hindered.
 */
final class LifecycleOrder extends AbstractFilter {

    private volatile Thread first;
    private volatile boolean initReturns;
    private volatile boolean released;
    private volatile boolean paused;

    /** Installs the filter; to be called before the run. */
    static LifecycleOrder install() {
        LifecycleOrder order = new LifecycleOrder();
        ((LoggerContext) LogManager.getContext(false)).getConfiguration().addFilter(order);
        return order;
    }

    /** Whether process 2 is held, or was, before its first yield. */
    boolean reached() {
        return first != null;
    }

    /** To be called by the initialiser as its last action. */
    void initReturns() {
        initReturns = true;
    }

    private static void await(String what, BooleanSupplier until) {
        LifecycleObs.hold(what, () -> until.getAsBoolean() || LifecycleBridge.latched());
    }

    @Override
    public Filter.Result filter(Logger logger, Level level, Marker marker, String msg, Object... params) {
        if (msg == null) {
            return Filter.Result.NEUTRAL;
        }
        if (first == null && msg.startsWith("Yielding task explicitly") && params != null && params.length > 0
                && Long.valueOf(2L).equals(params[0])) {
            first = Thread.currentThread();
            await("main-to-leave-init", () -> released);
        } else if (msg.equals("Enabling scheduler thread.") && Thread.currentThread() == first) {
            // the future of process 2 exists, and the runtime has no current task
            paused = true;
        } else if (msg.equals("Scheduler thread enabled.") && initReturns) {
            if (!released) {
                released = true;
                await("process-2-to-pause", () -> paused);
            } else {
                await("the-chosen-process-to-end", LifecycleBridge::chosenEnded);
            }
        }
        return Filter.Result.NEUTRAL;
    }
}
