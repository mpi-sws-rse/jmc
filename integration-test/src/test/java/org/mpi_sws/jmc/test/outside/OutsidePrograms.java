package org.mpi_sws.jmc.test.outside;

import java.util.List;
import java.util.Random;
import java.util.Vector;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.mpi_sws.jmc.api.util.JmcRandom;

/** Instrumented code that the test calls outside a check. */
public class OutsidePrograms {

    static class Early {
        static int size = 3;
        int used;
    }

    static class Late {
        static int size = 4;
        int used;
    }

    static class Between {
        static int size = 5;
        int used;
    }

    static int early() {
        Early early = new Early();
        early.used = Early.size;
        return early.used;
    }

    static int late() {
        Late late = new Late();
        late.used = Late.size;
        return late.used;
    }

    static int between() {
        Between between = new Between();
        between.used = Between.size;
        return between.used;
    }

    public static class Counter {
        final ReentrantLock lock = new ReentrantLock();
        final ReentrantReadWriteLock readWrite = new ReentrantReadWriteLock();
        final AtomicInteger atomic = new AtomicInteger();
        int count;

        void lock(int times) {
            for (int i = 0; i < times; i++) {
                lock.lock();
                lock.lock();
                try {
                    count++;
                } finally {
                    lock.unlock();
                    lock.unlock();
                }
            }
        }

        public int added() {
            return atomic.get();
        }

        public void add(int times) {
            for (int i = 0; i < times; i++) {
                switch (i % 3) {
                    case 0 -> atomic.incrementAndGet();
                    case 1 -> atomic.getAndAdd(1);
                    default -> {
                        int old = atomic.get();
                        while (!atomic.compareAndSet(old, old + 1)) {
                            old = atomic.get();
                        }
                    }
                }
            }
        }

        void block(int times) {
            for (int i = 0; i < times; i++) {
                synchronized (this) {
                    method();
                }
            }
        }

        synchronized void method() {
            count++;
        }

        void write(int times) {
            for (int i = 0; i < times; i++) {
                readWrite.writeLock().lock();
                try {
                    readWrite.readLock().lock();
                    count++;
                    readWrite.readLock().unlock();
                } finally {
                    readWrite.writeLock().unlock();
                }
            }
        }
    }

    /** A counter that the monitor of a vector guards, in blocks and in calls of the vector. */
    static class VectorCounter {
        final Vector<Integer> vector = new Vector<>(List.of(0));
        int count;

        void add(int times) {
            for (int i = 0; i < times; i++) {
                if (i % 2 == 0) {
                    synchronized (vector) {
                        vector.set(0, i);
                        count++;
                    }
                } else {
                    vector.forEach(x -> addInABlock());
                }
            }
        }

        private void addInABlock() {
            synchronized (vector) {
                count++;
            }
        }
    }

    /** What one thread can do with the replaced classes. */
    public static String oneThread() {
        Counter counter = new Counter();
        counter.atomic.incrementAndGet();
        counter.atomic.compareAndSet(1, 7);
        counter.lock(1);
        counter.block(1);
        String locked = "";
        if (counter.lock.tryLock()) {
            locked = counter.lock.isLocked() + " " + counter.lock.isHeldByCurrentThread();
            counter.lock.unlock();
        }
        synchronized (counter) {
            counter.notifyAll();
        }
        int random = new Random().nextInt(10);
        return counter.atomic.get()
                + " "
                + counter.count
                + " "
                + locked
                + " "
                + counter.lock.isLocked()
                + " "
                + (0 <= random && random < 10)
                + " "
                + Thread.currentThread().isInterrupted();
    }

    static void unlockWithoutLock() {
        new ReentrantLock().unlock();
    }

    static void notifyWithoutMonitor() {
        new Object().notify();
    }

    static void newThread() {
        new Thread(() -> {}).start();
    }

    static void pool() {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(() -> {});
    }

    /** A pool without a task. */
    static boolean poolWithoutATask() throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        pool.shutdown();
        return pool.isShutdown() && pool.awaitTermination(1, TimeUnit.SECONDS);
    }

    /** Waits for a pool that is not shut down: the time runs out. */
    static boolean poolThatIsNotShutDown(boolean scheduled) throws InterruptedException {
        ExecutorService pool = newPool(scheduled);
        return pool.awaitTermination(1, TimeUnit.MILLISECONDS);
    }

    /** Numbers and bytes of JMC's own generator are plain Java too. */
    static boolean jmcRandom() {
        byte[] bytes = new byte[64];
        new JmcRandom().nextBytes(bytes);
        int set = 0;
        for (byte b : bytes) {
            set |= b;
        }
        int number = new JmcRandom().nextInt(10);
        return set != 0 && number >= 0 && number < 10;
    }

    /** What JMC refuses in a check is plain Java too. */
    static int unmodelled() {
        LockSupport.parkNanos(1);
        Semaphore semaphore = new Semaphore(2);
        semaphore.acquireUninterruptibly();
        return semaphore.availablePermits();
    }

    /** A read-write lock and its counts. */
    static String readWriteLock() {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        lock.writeLock().lock();
        lock.readLock().lock();
        lock.readLock().lock();
        String held = lock.getWriteHoldCount() + " " + lock.getReadHoldCount();
        lock.writeLock().unlock();
        lock.readLock().unlock();
        held += " " + lock.getWriteHoldCount() + " " + lock.getReadHoldCount();
        lock.readLock().unlock();
        return held + " " + lock.getReadHoldCount();
    }

    static void unlockWriteWithoutLock() {
        new ReentrantReadWriteLock().writeLock().unlock();
    }

    static void unlockReadOfAWriter() {
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        lock.writeLock().lock();
        try {
            lock.readLock().unlock();
        } finally {
            lock.writeLock().unlock();
        }
    }

    /** Draws of every kind. */
    static boolean threadLocalRandom() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        byte[] bytes = new byte[64];
        random.nextBytes(bytes);
        int set = 0;
        for (byte b : bytes) {
            set |= b;
        }
        int number = random.nextInt(3, 5);
        return set != 0 && number >= 3 && number < 5 && !Double.isNaN(random.nextGaussian());
    }

    static ConcurrentMap<Integer, Integer> newMap(boolean sorted) {
        ConcurrentMap<Integer, Integer> map =
                sorted ? new ConcurrentSkipListMap<>() : new ConcurrentHashMap<>();
        map.put(1, 2);
        return map;
    }

    static int read(ConcurrentMap<Integer, Integer> map) {
        return map.get(1);
    }

    static void waitsWithATimeLimit() throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        Condition condition = lock.newCondition();
        lock.lock();
        try {
            condition.await(1, TimeUnit.MILLISECONDS);
        } finally {
            lock.unlock();
        }
    }

    static void waits() throws InterruptedException {
        Object object = new Object();
        synchronized (object) {
            object.wait();
        }
    }

    /** Holds a lock, or a monitor, while the action runs. */
    static void holding(boolean monitor, Runnable action) {
        Counter counter = new Counter();
        if (monitor) {
            synchronized (counter) {
                action.run();
            }
        } else {
            counter.lock.lock();
            try {
                action.run();
            } finally {
                counter.lock.unlock();
            }
        }
    }

    /** Runs the action in a call of a vector, which holds the monitor. */
    static void insideAVector(Runnable action) {
        new Vector<>(List.of(1)).forEach(x -> action.run());
    }

    static ExecutorService newPool(boolean scheduled) {
        return scheduled ? Executors.newScheduledThreadPool(1) : Executors.newFixedThreadPool(1);
    }

    static void shutdownNow() {
        Executors.newFixedThreadPool(1).shutdownNow();
    }

    /** Ends in a deadlock. */
    static void waitsForEver() throws InterruptedException {
        Object object = new Object();
        synchronized (object) {
            object.wait();
        }
    }

    static class Steps {
        int count;
    }

    /** Main ends before the task or in the middle of it, and tells what it has seen. */
    static int unfinishedTask(ExecutorService pool) {
        Steps steps = new Steps();
        pool.submit(
                () -> {
                    for (int i = 0; i < 5; i++) {
                        steps.count++;
                    }
                });
        return steps.count * 10 + steps.count;
    }

    /** The program of a check. */
    static void twoThreads() {
        Counter counter = new Counter();
        Thread other = new Thread(() -> counter.block(1));
        other.start();
        counter.block(1);
        try {
            other.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        if (counter.count != 2) {
            throw new AssertionError(counter.count);
        }
    }
}
