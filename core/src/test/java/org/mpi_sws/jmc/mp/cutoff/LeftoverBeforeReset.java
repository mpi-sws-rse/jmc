package org.mpi_sws.jmc.mp.cutoff;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Marker;
import org.apache.logging.log4j.core.Filter;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.filter.AbstractFilter;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcRuntimeEvent;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;

/**
 * Orders the threads so that process 2 finds itself left over after the end of its iteration was decided and before
 * the strategy's reset. It uses log statements of the runtime as {@link LifecycleOrder} does, and depends on two texts
 * of {@code JmcRuntime}; if one changes, an observation is missing or the verdict is another one.
 *
 * <ol>
 *   <li>Process 2 has raised its end event and is held at "Joining task", before it wakes the scheduler.
 *   <li>A helper begins the delivery of an event and is held at "Updating event", before the strategy sees it. The
 *       runtime's reset waits for it: after the generation has moved, and before it calls the strategy.
 *   <li>A spurious wake-up of the scheduler: every process has ended, so the engine ends the iteration.
 *   <li>The generation moves; process 2 goes on, is refused by the runtime as left over, and ends.
 *   <li>The helper gives its delivery up by an exception, so no event is raised, and the reset goes on.
 * </ol>
 *
 * <p>The reset waits for a delivery only for a limited time, {@link #WAIT_MS} here ({@link #JVM_ARGUMENT}). That is
 * longer than a hold can last, and the wait begins after the hold of the helper. So as long as the helper is held, the
 * strategy's reset has not begun, whatever the scheduling delay. If process 2 does not end within the hold, the hold
 * notes a failure: a slow machine can make this case fail, but not pass without the order.
 */
final class LeftoverBeforeReset extends AbstractFilter {

    private static final String WAIT = "jmc.reset.deliveryWaitMillis";
    private static final long WAIT_MS = 3 * LifecycleObs.HOLD_MS;
    /** Must be given to the JVM: the property is read when the runtime is loaded. */
    static final String JVM_ARGUMENT = "-D" + WAIT + "=" + WAIT_MS;

    private volatile Thread process;
    private volatile Thread helper;
    private volatile boolean delivering;

    private LeftoverBeforeReset() {}

    /** Installs the filter; to be called once, by the initialiser. */
    static void install() {
        if (Long.getLong(WAIT, 0) != WAIT_MS) {
            LifecycleObs.obs(LifecycleObs.BAD + "the-reset-does-not-wait-long-enough");
        }
        ((LoggerContext) LogManager.getContext(false)).getConfiguration().addFilter(new LeftoverBeforeReset());
    }

    private static final class GivenUp extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    /** The code for the two helper threads. */
    private static final Map<String, BlockingQueue<Runnable>> WORK =
            Map.of("delivery", new LinkedBlockingQueue<>(), "waker", new LinkedBlockingQueue<>());

    /**
     * Starts the helper threads; to be called before the run, if the JVM is that of this case. A thread that began
     * during the run would count as a plain thread of the program, and the run would be refused.
     */
    static void prepare() {
        if (Long.getLong(WAIT, 0) != WAIT_MS) {
            return;
        }
        WORK.forEach((name, work) -> {
            Thread t = new Thread(() -> {
                try {
                    while (true) {
                        work.take().run();
                    }
                } catch (InterruptedException e) {
                    // the end
                }
            }, name);
            t.setDaemon(true);
            t.start();
        });
    }

    private static void daemon(String name, Runnable code) {
        WORK.get(name).add(code);
    }

    private void deliver() {
        helper = Thread.currentThread();
        // As the thread of a process does: JMC takes no event of a thread that carries no generation.
        long carried = Generation.carry(Generation.current());
        try {
            JmcRuntime.updateEvent(new JmcRuntimeEvent.Builder().type(JmcRuntimeEvent.Type.ND_EVENT).taskId(99L)
                    .param("optionCount", 2).build());
        } catch (GivenUp e) {
            // expected; noted before the throw, since the run may end at once after it
        } finally {
            Generation.restore(carried);
        }
    }

    private void holdProcess() {
        process = Thread.currentThread();
        long before = Generation.current();
        daemon("delivery", this::deliver);
        LifecycleObs.hold("the-delivery", () -> delivering);
        // task 99 does not exist: the call only wakes the scheduler
        daemon("waker", () -> JmcRuntime.join(99L));
        LifecycleObs.hold("the-end-of-the-iteration", () -> Generation.current() != before);
        LifecycleObs.obs("left-over");
    }

    @Override
    public Filter.Result filter(Logger logger, Level level, Marker marker, String msg, Object... params) {
        if (msg == null) {
            return Filter.Result.NEUTRAL;
        }
        if (process == null && msg.startsWith("Joining task") && params != null && params.length > 0
                && Long.valueOf(2L).equals(params[0])) {
            holdProcess();
        } else if (msg.startsWith("Updating event") && Thread.currentThread() == helper) {
            delivering = true;
            LifecycleObs.hold("the-exit-of-the-process", () -> !process.isAlive());
            LifecycleObs.obs("delivery-given-up");
            throw new GivenUp();
        }
        return Filter.Result.NEUTRAL;
    }
}
