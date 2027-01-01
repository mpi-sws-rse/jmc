package org.mpi_sws.jmc.mp.cutoff;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.mpi_sws.jmc.strategies.must.LifecycleBridge;

import java.util.concurrent.Future;

/**
 * Forces how the wait of an interrupted main in a spawn ends, by holding a thread at a log statement as {@link
 * LifecycleOrder} does. The JDK looks at the interrupt flag only while the future is not complete, so:
 *
 * <pre>
 * fails     process 2 is held before its first yield until main has seen the failure: nobody can complete main's future
 * returns   main is held right before it waits, in every spawn of the initialiser, until its future is complete
 * </pre>
 *
 * <p>It depends on three texts of the runtime. A case requires the observations made here, so it fails if a text is no
 * longer logged.
 */
final class LifecycleWaitOrder extends AbstractFilter {

    private static final String YIELDING = "Yielding task explicitly {}";
    private static final String WAITING = "Task {} is waiting on future {}";
    private static final String FAILED = "Scheduler threw an exception: {}: {}";

    private final boolean returns;
    private volatile Thread main;
    private volatile boolean reached;
    private volatile boolean released;
    private volatile boolean stepFailed;

    private LifecycleWaitOrder(boolean returns) {
        this.returns = returns;
    }

    /** The wait of main fails. To be called before the run. */
    static LifecycleWaitOrder fails() {
        return install(new LifecycleWaitOrder(false));
    }

    /** Every wait of main in the initialiser returns. To be called before the run. */
    static LifecycleWaitOrder returns() {
        return install(new LifecycleWaitOrder(true));
    }

    private static LifecycleWaitOrder install(LifecycleWaitOrder order) {
        ((LoggerContext) LogManager.getContext(false)).getConfiguration().addFilter(order);
        return order;
    }

    /** To be called by the initialiser as its first action. */
    void initBegins() {
        main = Thread.currentThread();
    }

    /** To be called by the initialiser as its last action. */
    void initReturns() {
        main = null;
    }

    /** Main has seen the failure: waits until process 2 is held, and lets it go. */
    void release() {
        LifecycleObs.hold("process-2-before-its-yield", () -> reached);
        released = true;
    }

    /**
     * Waits until the first step of process 2 has failed, because it found main without a future: the runtime then
     * makes no further step.
     */
    void awaitFailedStep() {
        LifecycleObs.hold("step-to-fail", () -> stepFailed);
        if (stepFailed) {
            LifecycleObs.obs("step-failed");
        }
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
        if (FAILED.equals(msg)) {
            stepFailed = true;
        } else if (!returns && !reached && YIELDING.equals(msg) && params != null && params.length > 0
                && Long.valueOf(2L).equals(params[0])) {
            LifecycleObs.obs("process-2-held");
            reached = true;
            LifecycleObs.hold("main-to-fail", () -> released || LifecycleBridge.latched());
        } else if (returns && WAITING.equals(msg) && Thread.currentThread() == main && params != null
                && params.length > 1 && params[1] instanceof Future<?> future) {
            spin(future);
        }
        return Filter.Result.NEUTRAL;
    }

    /** Not by {@link LifecycleObs#hold}: main is interrupted, and a sleep would throw and clear the flag. */
    private static void spin(Future<?> future) {
        long deadline = System.nanoTime() + LifecycleObs.HOLD_MS * 1_000_000;
        while (!future.isDone()) {
            if (LifecycleBridge.latched() || System.nanoTime() > deadline) {
                LifecycleObs.obs(LifecycleObs.BAD + "main-not-resumed");
                return;
            }
            Thread.onSpinWait();
        }
        LifecycleObs.obs("main-held-until-resumed");
    }
}
