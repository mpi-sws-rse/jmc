package org.mpi_sws.jmc.test.collections;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * Threads made by threads. The order in which two threads make theirs differs between executions,
 * and with it the numbers of the new threads. A replacement that keeps something for each thread
 * must know a thread by a name that is the same in every execution.
 */
public class NestedThreadsTest {

    private static List<String> policies() {
        return List.of("FIFO", "LIFO", "RANDOM");
    }

    /** Runs a program and returns what its executions ended with. */
    private static Set<String> outcomes(
            String strategy, String policy, Supplier<Object> program)
            throws JmcCheckerException {
        Set<String> found = new TreeSet<>();
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .schedulingPolicy(TrustStrategy.SchedulingPolicy.valueOf(policy))
                                        .numIterations(2000)
                                        .seed(1L)
                                        .reportPath("build/test-results/nested")
                                        .build())
                        .check(
                                new JmcFunctionalTestTarget(
                                        "nested",
                                        () -> found.add(String.valueOf(program.get()))));
        assertEquals(0, report.getBlockedIterations(), "executions that end in a deadlock");
        return found;
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void startAndJoin(Runnable... bodies) {
        Thread[] threads = new Thread[bodies.length];
        for (int i = 0; i < bodies.length; i++) {
            threads[i] = new Thread(bodies[i]);
        }
        for (Thread thread : threads) {
            thread.start();
        }
        for (Thread thread : threads) {
            join(thread);
        }
    }

    private static class Shared {
        final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        int x;
        int seen;
    }

    /** One thread reads x and makes a reader; the other makes a reader that sets x. */
    private static Object readerOfAReader() {
        Shared s = new Shared();
        startAndJoin(
                () -> {
                    int r = s.x;
                    startAndJoin(
                            () -> {
                                s.lock.readLock().lock();
                                s.lock.readLock().unlock();
                                s.seen = r;
                            });
                },
                () ->
                        startAndJoin(
                                () -> {
                                    s.lock.readLock().lock();
                                    s.x = 1;
                                    s.lock.readLock().unlock();
                                }));
        return s.seen;
    }

    @ParameterizedTest
    @ValueSource(strings = {"FIFO", "LIFO", "RANDOM"})
    void readersTrust(String policy) throws Exception {
        assertEquals(
                Set.of("0", "1"), outcomes("trust", policy, NestedThreadsTest::readerOfAReader));
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void readersRandom(String strategy) throws Exception {
        assertEquals(
                Set.of("0", "1"),
                outcomes(
                        strategy,
                        "RANDOM",
                        NestedThreadsTest::readerOfAReader));
    }

    /** Four numbers, drawn by two threads and by a thread that each of them makes. */
    private static Object draws() {
        int[] drawn = new int[4];
        Runnable[] bodies = new Runnable[2];
        for (int i = 0; i < 2; i++) {
            int k = i;
            bodies[i] =
                    () -> {
                        startAndJoin(
                                () -> drawn[k + 2] = ThreadLocalRandom.current().nextInt(1000));
                        drawn[k] = ThreadLocalRandom.current().nextInt(1000);
                    };
        }
        startAndJoin(bodies);
        return List.of(drawn[0], drawn[1], drawn[2], drawn[3]);
    }

    /** The same numbers in every execution, under every strategy, and in a second check. */
    @Test
    void randomNumbers() throws Exception {
        Set<String> first =
                outcomes("random", "RANDOM", NestedThreadsTest::draws);
        assertEquals(1, first.size(), first.toString());
        for (String policy : policies()) {
            assertEquals(first, outcomes("trust", policy, NestedThreadsTest::draws));
        }
        String drawn = first.iterator().next().replaceAll("[\\[\\] ]", "");
        assertEquals(4, Set.copyOf(Arrays.asList(drawn.split(","))).size(), first.toString());
    }

    /** Threads are named where they are made, not where they are started. */
    private static Object madeHereStartedThere() {
        int[] drawn = new int[2];
        Thread neverStarted = new Thread(() -> drawn[0] = -1);
        Thread one = new Thread(() -> drawn[0] = ThreadLocalRandom.current().nextInt(1000));
        Thread two = new Thread(() -> drawn[1] = ThreadLocalRandom.current().nextInt(1000));
        startAndJoin(one::start, two::start);
        join(one);
        join(two);
        return List.of(drawn[0], drawn[1], neverStarted.isAlive());
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "trust"})
    void madeHereStartedThere(String strategy) throws Exception {
        Set<String> found =
                outcomes(
                        strategy,
                        "FIFO",
                        NestedThreadsTest::madeHereStartedThere);
        assertEquals(1, found.size(), found.toString());
    }

    /**
     * Two threads submit to one pool with one worker. The second task sees what the first has done:
     * both orders have to be found, and each task draws the same number in both.
     */
    private static Object poolOfTwo() {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
        StringBuilder order = new StringBuilder();
        int[] drawn = new int[2];
        Runnable[] bodies = new Runnable[2];
        for (int i = 0; i < 2; i++) {
            int k = i;
            bodies[i] =
                    () -> {
                        try {
                            pool.submit(
                                            () -> {
                                                lock.readLock().lock();
                                                order.append(k);
                                                lock.readLock().unlock();
                                                drawn[k] =
                                                        ThreadLocalRandom.current().nextInt(1000);
                                            })
                                    .get();
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                    };
        }
        startAndJoin(bodies);
        pool.shutdown();
        return order + " " + drawn[0] + " " + drawn[1];
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void poolWithTwoSubmitters(String strategy) throws Exception {
        Set<String> found = outcomes(strategy, "RANDOM", NestedThreadsTest::poolOfTwo);
        assertEquals(2, found.size(), found.toString());
        Set<String> numbers = new TreeSet<>();
        found.forEach(f -> numbers.add(f.substring(3)));
        assertEquals(1, numbers.size(), found.toString());
    }

    /**
     * Two threads submit to a pool with a thread factory, and then each makes a thread. Which of
     * them submits first must not change the names of the threads that they make.
     */
    private static Object threadsAfterSubmit() {
        ExecutorService pool = Executors.newFixedThreadPool(1, r -> new Thread(r));
        int[] drawn = new int[2];
        Runnable[] bodies = new Runnable[2];
        for (int i = 0; i < 2; i++) {
            int k = i;
            bodies[i] =
                    () -> {
                        pool.execute(NestedThreadsTest::nothing);
                        startAndJoin(() -> drawn[k] = ThreadLocalRandom.current().nextInt(1000));
                    };
        }
        startAndJoin(bodies);
        pool.shutdown();
        return List.of(drawn[0], drawn[1]);
    }

    private static void nothing() {}

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct"})
    void threadsAfterSubmit(String strategy) throws Exception {
        Set<String> found = outcomes(strategy, "RANDOM", NestedThreadsTest::threadsAfterSubmit);
        assertEquals(1, found.size(), found.toString());
    }

    /**
     * Set while a test of the static initializers below runs. If the agent does not manage static
     * initialization, JMC runs those of the classes again in every later check of the JVM; they then do
     * nothing that a test of another class could see.
     */
    private static final String OWN_TEST = "nested.threads.test.of.initializers";

    private static int drawInOwnTest() {
        return System.getProperty(OWN_TEST) == null
                ? 0
                : ThreadLocalRandom.current().nextInt(1000);
    }

    /** Without this the tests would pass as well if the initializers did nothing. */
    private static void initializerActed(boolean acted) {
        if (!acted) {
            throw new AssertionError("the static initializer did not see the property");
        }
    }

    /** Its initializer runs in a thread at first, and in main from the second execution on. */
    private static class Configuration {
        static int drawn = drawInOwnTest();
        static Thread made =
                System.getProperty(OWN_TEST) == null
                        ? null
                        : new Thread(NestedThreadsTest::nothing);
    }

    /**
     * If the agent manages static initialization, it refuses an interface like {@code Constants}. A
     * method, because a constant would give this class a static initializer, which is refused too.
     */
    private static boolean managed() {
        return "on".equals(System.getProperty("jmc.managedStatics"));
    }

    /** Their initializers run in the first execution only. */
    private interface Constants {
        int DRAWN = drawInOwnTest();
    }

    private enum Kind {
        ONLY;

        final int drawn = drawInOwnTest();
    }

    private static Object initializer() {
        int[] drawn = new int[4];
        startAndJoin(
                () -> {
                    initializerActed(Configuration.made != null);
                    drawn[0] = Configuration.drawn + (managed() ? 0 : Constants.DRAWN) + Kind.ONLY.drawn;
                    drawn[3] = ThreadLocalRandom.current().nextInt(1000);
                    startAndJoin(() -> drawn[1] = ThreadLocalRandom.current().nextInt(1000));
                });
        startAndJoin(() -> drawn[2] = ThreadLocalRandom.current().nextInt(1000));
        return List.of(drawn[0], drawn[1], drawn[2], drawn[3]);
    }

    @Test
    void staticInitializer() throws Exception {
        System.setProperty(OWN_TEST, "yes");
        try {
            Set<String> found = outcomes("random", "RANDOM", NestedThreadsTest::initializer);
            assertEquals(1, found.size(), found.toString());
        } finally {
            System.clearProperty(OWN_TEST);
        }
    }

    private static class Drawn {
        static int number = drawInOwnTest();
        static Object made = System.getProperty(OWN_TEST) == null ? null : new Object();
    }

    /**
     * Main draws a number before it uses the class. From the second execution on the initializer
     * runs before that, and still both draw the same numbers.
     */
    private static Object initializerAfterADraw() {
        int first = ThreadLocalRandom.current().nextInt(1000);
        int second = Drawn.number;
        initializerActed(Drawn.made != null);
        Shared s = new Shared();
        startAndJoin(
                () -> {
                    s.lock.readLock().lock();
                    s.seen = s.x;
                    s.lock.readLock().unlock();
                },
                () -> {
                    s.lock.writeLock().lock();
                    s.x = 1;
                    s.lock.writeLock().unlock();
                });
        return s.seen + " " + first + " " + second;
    }

    /** One check only: a later check in the same JVM would run the initializer again. */
    @Test
    void staticInitializerTrust() throws Exception {
        Set<String> found;
        System.setProperty(OWN_TEST, "yes");
        try {
            found = outcomes("trust", "FIFO", NestedThreadsTest::initializerAfterADraw);
        } finally {
            System.clearProperty(OWN_TEST);
        }
        assertEquals(2, found.size(), found.toString());
        Set<String> drawn = new TreeSet<>();
        found.forEach(f -> drawn.add(f.substring(2)));
        assertEquals(1, drawn.size(), found.toString());
    }
}
