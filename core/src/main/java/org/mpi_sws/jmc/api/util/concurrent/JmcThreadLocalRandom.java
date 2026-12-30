package org.mpi_sws.jmc.api.util.concurrent;

import org.mpi_sws.jmc.runtime.CheckAssumptions;
import org.mpi_sws.jmc.runtime.CheckLimits;
import org.mpi_sws.jmc.runtime.Generation;
import org.mpi_sws.jmc.runtime.JmcRuntime;
import org.mpi_sws.jmc.runtime.JmcArrays;

import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Replacement of {@link java.util.concurrent.ThreadLocalRandom} whose numbers repeat: every
 * execution of a check gives a task the same sequence, so an execution can be repeated and
 * strategies that rely on that work. Different tasks get different sequences.
 *
 * <p>As in the JDK there is one object, and every draw uses the state of the caller, also if the
 * object was handed over by another thread. The state is that of the calling task, not of its
 * thread: which thread of a pool runs a task can differ between executions. It is kept apart from
 * that of the JDK's generator, which library code on the same thread uses too. The numbers are not
 * those that the JDK would give for some seed.
 *
 * <p>A check therefore covers one sequence of numbers for each task. A failure that needs other
 * numbers is not found; the report of the check says so, and so does the line with its result.
 */
public final class JmcThreadLocalRandom extends Random {

    private static final long serialVersionUID = 1L;

    /** What a check with this class does not cover. */
    static final String LIMIT =
            "ThreadLocalRandom gives each task the same numbers in every execution; behaviour that"
                    + " needs other numbers is not covered.";

    /** What "completed" assumes for a program that has drawn a number. */
    static final String ASSUMPTION =
            "each thread or pool task gets one fixed sequence of numbers from ThreadLocalRandom";

    /** The generator of one task. */
    private static final class State extends Random {
        private static final long serialVersionUID = 1L;

        private State(long seed) {
            super(seed);
        }

        private int draw(int bits) {
            return next(bits);
        }
    }

    /** The generators of the tasks of one execution. */
    private record Execution(long generation, Map<JmcTaskName, State> states) {}

    private static final JmcThreadLocalRandom INSTANCE = new JmcThreadLocalRandom();

    private static Execution execution = new Execution(-1, Map.of());

    /** False while the superclass's constructor runs, which sets the seed. */
    private final boolean initialized;

    private JmcThreadLocalRandom() {
        super(0);
        this.initialized = true;
    }

    /**
     * Replaces {@code ThreadLocalRandom.current()}.
     *
     * @return the generator, which gives every task its own numbers
     */
    public static JmcThreadLocalRandom current() {
        return INSTANCE;
    }

    /** The generator for a draw: outside a check and in refused code, that of Java. */
    private static Random generator() {
        return JmcRuntime.isOutside()
                ? java.util.concurrent.ThreadLocalRandom.current()
                : state();
    }

    /** The generator of the calling task. Ends a thread left over from an earlier execution. */
    private static State state() {
        JmcTaskName task = JmcTaskName.ofCaller();
        Map<JmcTaskName, State> states;
        synchronized (JmcThreadLocalRandom.class) {
            long generation = Generation.current();
            if (execution.generation() != generation) {
                execution = new Execution(generation, new ConcurrentHashMap<>());
            }
            states = execution.states();
        }
        CheckLimits.note(LIMIT);
        CheckAssumptions.note(ASSUMPTION);
        return states.computeIfAbsent(task, t -> new State(mix(number(t))));
    }

    /** Small for the tasks that main makes; for the tasks of others, spread over all numbers. */
    private static long number(JmcTaskName task) {
        if (task.initialized() != null) {
            return mix(task.initialized().hashCode());
        }
        int ofMain = task.numberIfOfMain();
        return ofMain > 0 ? ofMain : 31 * mix(number(task.maker())) + task.number();
    }

    /** All other draws are made of this one, except {@link #nextGaussian}, which keeps a number. */
    @Override
    protected int next(int bits) {
        Random generator = generator();
        return generator instanceof State state
                ? state.draw(bits)
                : generator.nextInt() >>> (32 - bits);
    }

    @Override
    public double nextGaussian() {
        return generator().nextGaussian();
    }

    /** Writes the elements of the array one by one, as events if the accesses to elements are. */
    @Override
    public void nextBytes(byte[] bytes) {
        byte[] drawn = new byte[bytes.length];
        generator().nextBytes(drawn);
        for (int i = 0; i < drawn.length; i++) {
            JmcArrays.storeByte(bytes, i, drawn[i]);
        }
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
