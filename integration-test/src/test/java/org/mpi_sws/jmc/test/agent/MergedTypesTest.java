package org.mpi_sws.jmc.test.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;

import java.lang.reflect.Method;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Programs in which a variable gets objects of two classes on two paths. The agent then needs the
 * common superclass of the two when it computes stack frames. It must not load them for that: a
 * class loaded during a transformation is not instrumented, and the class being transformed cannot
 * be loaded at all.
 *
 * <p>Each program has classes of its own. In the first two programs nothing uses {@code First},
 * {@code Second} or {@code Leaf} before the transformation of the class with the method {@code
 * pick}.
 */
class MergedTypesTest {

    /** Runs the program under a strategy and returns the values it recorded over all iterations. */
    private static Set<Integer> outcomes(String strategy, Program program) throws Exception {
        Set<Integer> seen = new TreeSet<>();
        JmcCheckerConfiguration config =
                new JmcCheckerConfiguration.Builder()
                        .numIterations(200)
                        .strategyType(strategy)
                        .seed(1L)
                        .reportPath("build/test-results/jmc-report")
                        .build();
        new JmcModelChecker(config)
                .check(new JmcFunctionalTestTarget("merged", () -> seen.add(program.run())));
        return seen;
    }

    interface Program {
        int run();
    }

    private static void inParallel(Runnable first, Runnable second) {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        join(a);
        join(b);
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---- both classes are first needed by the frame computation

    static class Counter {
        int x;

        void inc() {}
    }

    static class First extends Counter {
        @Override
        void inc() {
            x++;
        }
    }

    static class Second extends Counter {
        @Override
        void inc() {
            x += 1;
        }
    }

    static class PickCounter {
        static Counter pick(boolean b) {
            Counter r;
            if (b) {
                r = new First();
            } else {
                r = new Second();
            }
            r.x = 0;
            return r;
        }
    }

    private static int race(boolean first) {
        Counter c = PickCounter.pick(first);
        inParallel(c::inc, c::inc);
        return c.x;
    }

    /** Two unsynchronised increments: 1 if one is lost, else 2. */
    @Test
    void classesNeededByTheFrameComputationAreInstrumented() throws Exception {
        for (boolean first : new boolean[] {true, false}) {
            assertEquals(Set.of(1, 2), outcomes("random", () -> race(first)), "random " + first);
            assertEquals(Set.of(1, 2), outcomes("trust", () -> race(first)), "trust " + first);
        }
    }

    // ---- one of the two is the class being transformed

    static class Node {
        int x;

        void inc() {}
    }

    static class Leaf extends Node {}

    static class Self extends Node {
        static Node pick(boolean b) {
            Node r;
            if (b) {
                r = new Self();
            } else {
                r = new Leaf();
            }
            r.x = 0;
            return r;
        }

        @Override
        void inc() {
            x++;
        }
    }

    /** The accesses in the class itself are seen, so it was instrumented and not left as it was. */
    @Test
    void aClassThatMergesItsOwnTypeIsInstrumented() throws Exception {
        Program race =
                () -> {
                    Node n = Self.pick(true);
                    inParallel(n::inc, n::inc);
                    return n.x;
                };
        assertEquals(Set.of(1, 2), outcomes("random", race), "random");
        assertEquals(Set.of(1, 2), outcomes("trust", race), "trust");
    }

    // ---- the agent replaces the superclass of one of the two

    static class MyLock extends ReentrantLock {
        int x;
    }

    static class PickLock {
        static int run(MyLock mine, boolean b) {
            ReentrantLock r;
            if (b) {
                r = mine;
            } else {
                r = new ReentrantLock();
            }
            r.lock();
            try {
                return ++mine.x;
            } finally {
                r.unlock();
            }
        }
    }

    private static int locked() {
        MyLock mine = new MyLock();
        inParallel(() -> PickLock.run(mine, true), () -> PickLock.run(mine, true));
        return mine.x;
    }

    @Test
    void aSubclassOfALockMergesWithALock() throws Exception {
        assertEquals(Set.of(2), outcomes("random", MergedTypesTest::locked), "random");
        assertEquals(Set.of(2), outcomes("trust", MergedTypesTest::locked), "trust");
    }

    static class MyThread extends Thread {
        final int[] ran;

        MyThread(int[] ran) {
            this.ran = ran;
        }

        @Override
        public void run() {
            ran[0]++;
        }
    }

    static class PickThread {
        static int run(boolean b) {
            int[] ran = new int[1];
            Thread t;
            if (b) {
                t = new MyThread(ran);
            } else {
                t = new Thread(() -> ran[0] += 2);
            }
            t.start();
            join(t);
            return ran[0];
        }
    }

    /** The merged type is one that the rewritten calls accept. */
    @Test
    void aSubclassOfThreadMergesWithAThread() throws Exception {
        assertEquals(Set.of(1), outcomes("random", () -> PickThread.run(true)));
        assertEquals(Set.of(2), outcomes("random", () -> PickThread.run(false)));
    }

    /** Test engines read the annotations of every method of every class that they look at. */
    @Test
    void theAnnotationsOfAnInstrumentedThreadCanBeRead() {
        for (Method m : MyThread.class.getDeclaredMethods()) {
            assertEquals(0, m.getAnnotations().length, m.getName());
        }
    }
}
