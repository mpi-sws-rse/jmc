package org.mpi_sws.jmc.strategies.state;

import java.util.function.LongSupplier;

/**
 * Tells when the heap of the JVM is nearly full of objects that are still in use, so that a search can end
 * before the JVM spends its time collecting garbage without making room. The states a search remembers stay
 * in use until the search ends; a search that fills the heap with them does not fail with an error for a
 * long time, it only gets slower and slower.
 *
 * <p>{@link #full()} is cheap while less than the limit is in use. From the limit on, some of what is in
 * use may be garbage, so the watch asks for one collection and looks again: the heap counts as full if,
 * after the collection, the part in use is still at least the limit less {@link #MARGIN} points. With that
 * margin a collection that frees enough is not asked for again before a tenth of the heap has been filled
 * anew.
 *
 * <p>Limits of the watch:
 *
 * <ul>
 *   <li>It sees the whole heap, not what one search keeps: objects that something else in the JVM holds,
 *       an earlier search for instance, count as well.
 *   <li>It is asked when its owner asks it, between two executions of a search. An execution that fills
 *       the heap by itself is not stopped.
 *   <li>A heap of which much, but less than the limit less the margin, stays in use can make the watch ask
 *       for a collection of the whole heap each time a tenth of it has been filled: the search goes on,
 *       more slowly.
 *   <li>A JVM that ignores requests for a collection ({@code -XX:+DisableExplicitGC}), or answers them
 *       with a partial one, makes the watch report a full heap as soon as the limit is reached, garbage
 *       included; {@link #found()} then names what was in use without a collection.
 * </ul>
 */
public final class HeapWatch {

    /**
     * The system property that sets the limit, a percentage of the greatest heap size of the JVM, from 1
     * to 100; 0 turns the watch off. Read when a strategy is created. At the ends of the range the watch
     * is of little use: with 100 it answers only when the heap is full to the last byte, later than the
     * JVM begins to collect without end; with a limit up to {@link #MARGIN} it answers as soon as the
     * limit is reached, whatever a collection frees.
     */
    static final String PROPERTY = "jmc.mpstate.maxHeapPercent";

    /** The limit without the property. */
    static final int DEFAULT_PERCENT = 90;

    /** By how many points of the heap a collection must bring the part in use below the limit. */
    static final int MARGIN = 10;

    private final LongSupplier used;
    private final long max;
    private final Runnable collect;
    private final int percent;

    /** What was in use after the collection that made {@link #full()} answer true, in bytes; else 0. */
    private long usedWhenFull;

    /**
     * Creates a watch.
     *
     * @param used the bytes of the heap in use now
     * @param max the greatest heap size in bytes
     * @param collect asks for a collection
     * @param percent the limit, from 0 (off) to 100
     * @throws IllegalArgumentException if the limit is not from 0 to 100
     */
    HeapWatch(LongSupplier used, long max, Runnable collect, int percent) {
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException(PROPERTY + " must be from 0 to 100, not " + percent);
        }
        this.used = used;
        this.max = max;
        this.collect = collect;
        this.percent = percent;
    }

    /**
     * Creates the watch of this JVM, with the limit of {@link #PROPERTY} or {@link #DEFAULT_PERCENT}.
     *
     * @return the watch
     * @throws IllegalArgumentException if the property is not a whole number from 0 to 100
     */
    static HeapWatch ofJvm() {
        return ofJvm(PROPERTY);
    }

    /**
     * Creates a watch of this JVM whose limit is set by another system property than {@link #PROPERTY}, with the
     * same values and the same default.
     *
     * @param property the name of the system property
     * @return the watch
     * @throws IllegalArgumentException if the property is not a whole number from 0 to 100
     */
    public static HeapWatch ofJvm(String property) {
        Runtime runtime = Runtime.getRuntime();
        int percent;
        try {
            percent = percent(System.getProperty(property));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(property + " must be from 0 to 100, not "
                    + System.getProperty(property), e);
        }
        return new HeapWatch(() -> runtime.totalMemory() - runtime.freeMemory(), runtime.maxMemory(),
                System::gc, percent);
    }

    /**
     * The limit that a value of {@link #PROPERTY} stands for.
     *
     * @param given the value of the property, or {@code null} if it is not set
     * @return the limit: {@link #DEFAULT_PERCENT} without a value
     * @throws IllegalArgumentException if the value is not a whole number from 0 to 100
     */
    static int percent(String given) {
        if (given == null) {
            return DEFAULT_PERCENT;
        }
        int percent;
        try {
            percent = Integer.parseInt(given.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(PROPERTY + " must be from 0 to 100, not " + given, e);
        }
        if (percent < 0 || percent > 100) {
            throw new IllegalArgumentException(PROPERTY + " must be from 0 to 100, not " + given);
        }
        return percent;
    }

    /**
     * A watch that never finds the heap full.
     *
     * @return the watch
     */
    static HeapWatch off() {
        return new HeapWatch(() -> 0, 0, () -> {}, 0);
    }

    /**
     * Whether the heap is nearly full of objects in use. Asks for a collection only if the part in use is
     * at least the limit.
     *
     * @return whether the part in use after a collection is at least the limit less the margin
     */
    public boolean full() {
        if (percent == 0 || max <= 0 || max == Long.MAX_VALUE || !above(used.getAsLong(), percent)) {
            return false;
        }
        collect.run();
        long after = used.getAsLong();
        if (!above(after, Math.max(0, percent - MARGIN))) {
            return false;
        }
        usedWhenFull = after;
        return true;
    }

    /** Whether {@code bytes} is at least {@code points} hundredths of the greatest heap size. */
    private boolean above(long bytes, int points) {
        // Divides first, so that no product can overflow.
        return bytes >= max / 100 * points;
    }

    /**
     * What the last {@link #full()} that answered true found, for a message.
     *
     * @return for instance {@code "460 MB of 512 MB in use after a collection was asked for"}
     */
    public String found() {
        return (usedWhenFull >> 20) + " MB of " + (max >> 20) + " MB in use after a collection was asked for";
    }
}
