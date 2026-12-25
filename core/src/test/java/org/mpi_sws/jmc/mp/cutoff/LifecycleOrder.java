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
 * depends on three texts of {@code JmcRuntime} and {@code Scheduler}.
 *
 * <p>The order is that of finding G1 of the second review: process 2 has raised START, and is held before it yields;
 * main leaves the initialiser and yields; the scheduler takes that wake-up, and process 2 is let go until its future
 * exists; from there on the scheduler takes a wake-up only when the process chosen last has ended. Every hold ends
 * when a verdict is latched, so a tool that sees the failure is not hindered.
 *
 * <p>For that reason the verdict of a correct tool does not show that the order was forced: with a verdict latched
 * before main leaves the initialiser, only the first hold is needed ({@link #reached}). So the texts are checked apart
 * from the verdict. {@link #observeTexts}: each of the three was seen here, in the same run; every run logs the two of
 * the scheduler already before the initialiser. {@link #recording} and {@link #observeHooks}: in a run without a
 * failure, with the same filter but without holds, each of the four places was reached, by the thread and at the time
 * that the order needs.
 */
final class LifecycleOrder extends AbstractFilter {

    private static final String YIELDING = "Yielding task explicitly {}";
    private static final String ENABLING = "Enabling scheduler thread.";
    private static final String ENABLED = "Scheduler thread enabled.";

    private final boolean holding;
    private volatile boolean enablingSeen;
    private volatile boolean enabledSeen;
    private volatile boolean later;
    private volatile Thread first;
    private volatile boolean initReturns;
    private volatile boolean released;
    private volatile boolean paused;

    private LifecycleOrder(boolean holding) {
        this.holding = holding;
    }

    /** Installs the filter; to be called before the run. */
    static LifecycleOrder install() {
        return install(true);
    }

    /** Installs the filter without its holds, to see whether its places are reached; to be called before the run. */
    static LifecycleOrder recording() {
        return install(false);
    }

    private static LifecycleOrder install(boolean holding) {
        LifecycleOrder order = new LifecycleOrder(holding);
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

    /** Notes which of the three texts were seen, from any thread; to be called after the run. */
    void observeTexts() {
        observe(first != null, "text-yielding");
        observe(enablingSeen, "text-enabling");
        observe(enabledSeen, "text-enabled");
    }

    /** Notes which of the four places were reached; to be called after the run. */
    void observeHooks() {
        observe(first != null, "hook-process-2-yields");
        observe(paused, "hook-process-2-paused");
        observe(released, "hook-scheduler-after-init");
        observe(later, "hook-scheduler-later");
    }

    private static void observe(boolean seen, String what) {
        if (seen) {
            LifecycleObs.obs(what);
        }
    }

    private void await(String what, BooleanSupplier until) {
        if (!holding) {
            return;
        }
        LifecycleObs.hold(what, () -> until.getAsBoolean() || LifecycleBridge.latched());
    }

    /** log4j asks here for a text with parameters. */
    @Override
    public Filter.Result filter(Logger logger, Level level, Marker marker, String msg, Object... params) {
        return at(msg, params);
    }

    /** log4j asks here for a text without parameters; the throwable is then null. */
    @Override
    public Filter.Result filter(Logger logger, Level level, Marker marker, Object msg, Throwable t) {
        return at(msg instanceof String text ? text : null, null);
    }

    private Filter.Result at(String msg, Object[] params) {
        if (msg == null) {
            return Filter.Result.NEUTRAL;
        }
        if (msg.equals(ENABLING)) {
            enablingSeen = true;
        } else if (msg.equals(ENABLED)) {
            enabledSeen = true;
        }
        if (first == null && msg.equals(YIELDING) && params != null && params.length > 0
                && Long.valueOf(2L).equals(params[0])) {
            first = Thread.currentThread();
            await("main-to-leave-init", () -> released);
        } else if (msg.equals(ENABLING) && Thread.currentThread() == first) {
            // the future of process 2 exists, and the runtime has no current task
            paused = true;
        } else if (msg.equals(ENABLED) && initReturns) {
            if (!released) {
                released = true;
                await("process-2-to-pause", () -> paused);
            } else {
                later = true;
                await("the-chosen-process-to-end", LifecycleBridge::chosenEnded);
            }
        }
        return Filter.Result.NEUTRAL;
    }
}
