package org.mpi_sws.jmc.test.collections;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

/** The numbers of {@link ThreadLocalRandom} are the same in every execution of a check. */
public class ThreadLocalRandomTest {

    /** A system property, because static fields of the program are reset between executions. */
    private static void sameAsBefore(String key, String numbers) {
        String before = System.setProperty(key, numbers);
        if (before != null && !before.equals(numbers)) {
            throw new AssertionError(key + ": " + numbers + ", before " + before);
        }
    }

    private static class Holder {
        private ThreadLocalRandom[] randoms = {ThreadLocalRandom.current()};
        private Random asRandom = randoms[0];
    }

    private static int bounded(ThreadLocalRandom random) {
        return random.nextInt(5, 1000);
    }

    /** Names the type in as many ways as a program can. */
    private static String draw() {
        Supplier<ThreadLocalRandom> current = ThreadLocalRandom::current;
        Function<ThreadLocalRandom, Double> next = ThreadLocalRandom::nextDouble;
        Holder holder = new Holder();
        ThreadLocalRandom cast = (ThreadLocalRandom) holder.asRandom;
        if (!ThreadLocalRandom.class.isInstance(holder.asRandom)) {
            throw new AssertionError(holder.asRandom.getClass());
        }
        return holder.randoms[0].nextInt()
                + " "
                + next.apply(current.get())
                + " "
                + bounded(cast)
                + " "
                + cast.ints(2, 0, 100).sum()
                + " "
                + cast.longs(2, 0, 1000).sum()
                + " "
                + cast.doubles(2).sum();
    }

    private static void twoThreads(String key) throws InterruptedException {
        ReentrantLock lock = new ReentrantLock();
        String[] drawn = new String[3];
        Thread[] threads = new Thread[2];
        for (int i = 0; i < 2; i++) {
            int n = i;
            threads[i] =
                    new Thread(
                            () -> {
                                lock.lock();
                                drawn[n] = draw();
                                lock.unlock();
                            });
            threads[i].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        drawn[2] = draw();
        for (int i = 0; i < 3; i++) {
            sameAsBefore(key + i, drawn[i]);
            if (drawn[i].equals(drawn[(i + 1) % 3])) {
                throw new AssertionError("two tasks draw the same numbers: " + drawn[i]);
            }
        }
    }

    /** 2 orders of the critical sections; the numbers do not depend on the order. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void repeatedUnderTrust() throws InterruptedException {
        twoThreads("jmc.test.random.trust.");
    }

    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 100, seed = 1)
    public void repeatedUnderRandom() throws InterruptedException {
        twoThreads("jmc.test.random.random.");
    }

    /** Which worker runs which task differs between executions; the numbers of a task do not. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 200, seed = 1)
    public void sameNumbersOnEveryWorker() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        List<Future<String>> drawn = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            drawn.add(pool.submit(ThreadLocalRandomTest::draw));
        }
        for (int i = 0; i < 3; i++) {
            sameAsBefore("jmc.test.random.pool." + i, drawn.get(i).get());
        }
        pool.shutdown();
    }

    /** The object is handed to two threads; each draws its own numbers. */
    @JmcCheck
    @JmcCheckConfiguration(strategy = "random", numIterations = 200, seed = 1)
    public void sharedObject() throws InterruptedException {
        Random shared = ThreadLocalRandom.current();
        Thread[] threads = new Thread[2];
        String[] drawn = new String[2];
        for (int i = 0; i < 2; i++) {
            int n = i;
            threads[i] =
                    new Thread(
                            () -> {
                                String numbers = "";
                                for (int k = 0; k < 3; k++) {
                                    numbers += shared.nextInt() + " " + shared.nextGaussian() + " ";
                                    Thread.yield();
                                }
                                drawn[n] = numbers;
                            });
            threads[i].start();
        }
        for (Thread thread : threads) {
            thread.join();
        }
        for (int i = 0; i < 2; i++) {
            sameAsBefore("jmc.test.random.shared." + i, drawn[i]);
        }
    }
}
