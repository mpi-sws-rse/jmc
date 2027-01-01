package org.apache.commons.pool2.impl;

import org.apache.commons.pool2.BasePooledObjectFactory;
import org.apache.commons.pool2.PooledObject;
import org.mpi_sws.jmctests.libraries.Program;
import org.mpi_sws.jmctests.libraries.Outcomes;

import java.time.Duration;
import java.util.NoSuchElementException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * GenericObjectPool with two threads, and its deque. The cases that use the pool check that an object has one user at a
 * time, that the pool creates no more objects than allowed and, where they call {@code end()}, that no object is
 * counted as borrowed at the end. The package is that of the pool, whose deque is not public.
 */
public final class PoolHarness {
    private PoolHarness() {}

    static final class Item {
        final AtomicInteger users = new AtomicInteger();
    }

    static final class Factory extends BasePooledObjectFactory<Item> {
        final AtomicInteger made = new AtomicInteger();
        final AtomicInteger destroyed = new AtomicInteger();

        @Override
        public Item create() {
            made.incrementAndGet();
            return new Item();
        }

        @Override
        public PooledObject<Item> wrap(Item item) {
            return new DefaultPooledObject<>(item);
        }

        @Override
        public void destroyObject(PooledObject<Item> p) {
            destroyed.incrementAndGet();
        }
    }

    interface Step {
        void run() throws Exception;
    }

    /** Runs the steps in one thread each; the first failure of a thread is thrown again in main. */
    static void parallel(Step... steps) throws Throwable {
        Throwable[] failed = new Throwable[steps.length];
        Thread[] threads = new Thread[steps.length];
        for (int i = 0; i < steps.length; i++) {
            int n = i;
            threads[i] =
                    new Thread(
                            () -> {
                                try {
                                    steps[n].run();
                                } catch (AssertionError | Exception e) {
                                    failed[n] = e;
                                }
                            });
        }
        for (Thread t : threads) {
            t.start();
        }
        for (Thread t : threads) {
            t.join();
        }
        for (Throwable f : failed) {
            if (f != null) {
                throw f;
            }
        }
    }

    static void that(boolean condition, String what) {
        if (!condition) {
            throw new AssertionError(what);
        }
    }

    abstract static class Case implements Program {
        final Factory factory = new Factory();
        GenericObjectPool<Item> pool;

        void open(int maxTotal, int idle, boolean block, long maxWaitMillis) throws Exception {
            GenericObjectPoolConfig<Item> config = new GenericObjectPoolConfig<>();
            config.setJmxEnabled(false);
            // The statistics compare times of the real clock, which JMC does not control.
            config.setCollectDetailedStatistics(false);
            config.setMaxTotal(maxTotal);
            config.setBlockWhenExhausted(block);
            config.setMaxWait(Duration.ofMillis(maxWaitMillis));
            pool = new GenericObjectPool<>(factory, config);
            for (int i = 0; i < idle; i++) {
                pool.addObject();
            }
        }

        Item borrow() throws Exception {
            Item item = pool.borrowObject();
            that(item.users.incrementAndGet() == 1, "one object has two users");
            return item;
        }

        void giveBack(Item item) {
            item.users.decrementAndGet();
            pool.returnObject(item);
        }

        void use() throws Exception {
            giveBack(borrow());
        }

        void end(int maxTotal) {
            int active = pool.getNumActive();
            int idle = pool.getNumIdle();
            Outcomes.add("made=" + factory.made.get() + " active=" + active + " idle=" + idle);
            that(active == 0, active + " objects still borrowed");
            that(factory.made.get() <= maxTotal, "too many objects");
        }
    }

    /** One idle object for two threads: the second one waits, without a time limit (the default). */
    public static final class Exhausted extends Case {
        public void run() throws Throwable {
            open(1, 1, true, -1);
            parallel(this::use, this::use);
            end(1);
        }
    }

    /** As above, but a thread gets an exception instead of waiting. */
    public static final class NoBlock extends Case {
        public void run() throws Throwable {
            open(1, 1, false, -1);
            Step tryToUse =
                    () -> {
                        try {
                            use();
                        } catch (NoSuchElementException e) {
                            Outcomes.add("exhausted");
                        }
                    };
            parallel(tryToUse, tryToUse);
            end(1);
        }
    }

    /** One thread returns an object while the other one closes the pool: the object must be destroyed. */
    public static final class ReturnAndClose extends Case {
        public void run() throws Throwable {
            open(1, 1, true, -1);
            Item item = borrow();
            parallel(() -> giveBack(item), pool::close);
            Outcomes.add("destroyed=" + factory.destroyed.get());
            that(factory.destroyed.get() == 1, "destroyed " + factory.destroyed.get() + " times");
        }
    }

    /** The pool's own deque alone: one thread waits for an element at a condition, the other one adds it. */
    public static final class DequeWait implements Program {
        public void run() throws Throwable {
            LinkedBlockingDeque<Integer> deque = new LinkedBlockingDeque<>(1);
            Integer[] taken = new Integer[1];
            parallel(() -> taken[0] = deque.takeFirst(), () -> deque.offerFirst(1));
            Outcomes.add("taken=" + taken[0]);
            that(taken[0] == 1 && deque.isEmpty(), "taken " + taken[0]);
        }
    }

    /** The pool's own deque alone, with the calls that do not wait. */
    public static final class Deque implements Program {
        public void run() throws Throwable {
            LinkedBlockingDeque<Integer> deque = new LinkedBlockingDeque<>(1);
            boolean[] added = new boolean[2];
            Integer[] taken = new Integer[1];
            parallel(
                    () -> added[0] = deque.offerFirst(1),
                    () -> added[1] = deque.offerLast(2),
                    () -> taken[0] = deque.pollFirst());
            int in = (added[0] ? 1 : 0) + (added[1] ? 1 : 0);
            int out = taken[0] == null ? 0 : 1;
            Outcomes.add("in=" + in + " out=" + out);
            that(deque.size() == in - out && in <= 1 + out, "in " + in + ", out " + out + ", size " + deque.size());
        }
    }
}
