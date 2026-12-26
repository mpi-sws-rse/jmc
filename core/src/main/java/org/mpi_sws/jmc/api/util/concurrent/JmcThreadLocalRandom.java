package org.mpi_sws.jmc.api.util.concurrent;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.strategies.SchedulingStrategy;

import java.lang.ref.WeakReference;
import java.util.Random;

/**
 * Replacement of {@link java.util.concurrent.ThreadLocalRandom} whose numbers repeat: every
 * execution of a check gives a task the same sequence, so an execution can be repeated and
 * strategies that rely on that work. Different tasks get different sequences.
 *
 * <p>The state is kept apart from that of the JDK's generator, which library code on the same thread
 * uses too. The numbers are not those that the JDK would give for some seed.
 *
 * <p>A check therefore covers one sequence of numbers for each task. A failure that needs other
 * numbers is not found; a warning says so once for each check.
 */
public final class JmcThreadLocalRandom extends Random {

    private static final long serialVersionUID = 1L;

    private static final Logger LOGGER = LogManager.getLogger(JmcThreadLocalRandom.class);

    private static final ThreadLocal<JmcThreadLocalRandom> OF_THREAD = new ThreadLocal<>();

    private static WeakReference<SchedulingStrategy> warned = new WeakReference<>(null);

    /** The execution in which this object is used. */
    private final long execution;

    /** False while the superclass's constructor runs, which sets the seed. */
    private final boolean initialized;

    private JmcThreadLocalRandom(long seed, long execution) {
        super(seed);
        this.execution = execution;
        this.initialized = true;
    }

    /**
     * Replaces {@code ThreadLocalRandom.current()}.
     *
     * @return the generator of the calling task
     */
    public static JmcThreadLocalRandom current() {
        long execution = Generation.current();
        JmcThreadLocalRandom random = OF_THREAD.get();
        if (random == null || random.execution != execution) {
            random = new JmcThreadLocalRandom(mix(JmcRuntime.currentTask()), execution);
            OF_THREAD.set(random);
            warn();
        }
        return random;
    }

    /** As in the JDK, the seed cannot be set. */
    @Override
    public synchronized void setSeed(long seed) {
        if (initialized) {
            throw new UnsupportedOperationException();
        }
        super.setSeed(seed);
    }

    private static synchronized void warn() {
        SchedulingStrategy strategy = JmcRuntime.strategy();
        if (warned.get() != strategy) {
            warned = new WeakReference<>(strategy);
            LOGGER.warn(
                    "The program uses ThreadLocalRandom. Each task gets the same numbers in every"
                            + " execution; failures that need other numbers are not found.");
        }
    }

    /** Spreads the small task numbers over all seeds (the finalizer of MurmurHash3). */
    private static long mix(long z) {
        z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
        z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return z ^ (z >>> 33);
    }
}
