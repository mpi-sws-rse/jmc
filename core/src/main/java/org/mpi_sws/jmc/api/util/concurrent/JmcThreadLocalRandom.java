package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;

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
 * numbers is not found; the report of the check says so.
 */
public final class JmcThreadLocalRandom extends Random {

    private static final long serialVersionUID = 1L;

    /** What a check with this class does not cover. */
    static final String LIMIT =
            "ThreadLocalRandom gives each task the same numbers in every execution; behaviour that"
                    + " needs other numbers is not covered.";

    private static final ThreadLocal<JmcThreadLocalRandom> OF_THREAD = new ThreadLocal<>();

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
            CheckLimits.note(LIMIT);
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

    /** Spreads the small task numbers over all seeds (the finalizer of MurmurHash3). */
    private static long mix(long z) {
        z = (z ^ (z >>> 33)) * 0xff51afd7ed558ccdL;
        z = (z ^ (z >>> 33)) * 0xc4ceb9fe1a85ec53L;
        return z ^ (z >>> 33);
    }
}
