package org.mpi_sws.jmc.test.threads;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectAssertionFailure;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** The names of threads: given at creation or later, and those of main and unnamed threads. */
public class NamedThreadTest {

    private static class Check {
        static void that(boolean condition) {
            assert condition;
        }
    }

    private static class Named extends Thread {
        private final AtomicInteger count;

        Named(String name, AtomicInteger count) {
            super(name);
            this.count = count;
        }

        @Override
        public void run() {
            if (Thread.currentThread().getName().equals("own")) {
                count.incrementAndGet();
            }
        }
    }

    /** A wrong name shows in main, as a count that is too small. */
    private static void names() throws InterruptedException {
        AtomicInteger count = new AtomicInteger();
        Thread worker =
                new Thread(
                        () -> {
                            if (Thread.currentThread().getName().equals("worker")) {
                                count.incrementAndGet();
                            }
                        },
                        "worker");
        Thread own = new Named("own", count);
        Check.that(worker.getName().equals("worker") && own.getName().equals("own"));
        worker.start();
        own.start();
        worker.join();
        own.join();
        Check.that(count.get() == 2);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "random")
    public void namesRandom() throws InterruptedException {
        names();
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100, strategy = "pct")
    public void namesPct() throws InterruptedException {
        names();
    }

    /** Two increments of one counter: two orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void namesTrust() throws InterruptedException {
        names();
    }

    /** The second thread can come first. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectAssertionFailure
    public void orderTrust() throws InterruptedException {
        AtomicInteger count = new AtomicInteger();
        AtomicInteger secondBefore = new AtomicInteger(-1);
        Runnable body =
                () -> {
                    int before = count.getAndIncrement();
                    if (Thread.currentThread().getName().equals("second")) {
                        secondBefore.set(before);
                    }
                };
        Thread first = new Thread(body, "first");
        Thread second = new Thread(body, "second");
        first.start();
        second.start();
        first.join();
        second.join();
        Check.that(secondBefore.get() != 0);
    }

    /** Whatever the name of the thread that runs the check. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void nameOfMain() {
        Check.that(Thread.currentThread().getName().equals("main"));
    }

    /** The name is the same in every execution: main is task 1, the thread is task 2. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void nameWithoutAName() throws InterruptedException {
        AtomicInteger count = new AtomicInteger();
        Thread worker =
                new Thread(
                        () -> {
                            if (Thread.currentThread().getName().equals("Thread-2")) {
                                count.incrementAndGet();
                            }
                        });
        worker.start();
        worker.join();
        Check.that(count.get() == 1 && worker.getName().equals("Thread-2"));
    }

    /** A thread that is not created, because its name is null, takes no part in the check. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void nullName() throws InterruptedException {
        boolean refused = false;
        try {
            new Thread(() -> {}, (String) null);
        } catch (NullPointerException e) {
            refused = true;
        }
        Check.that(refused);
        names();
    }

    /** An unnamed thread that notes its name. */
    private static Thread noting(String[] names, int i) {
        return new Thread(() -> names[i] = Thread.currentThread().getName());
    }

    private static void inParallel(Runnable first, Runnable second) throws InterruptedException {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        a.join();
        b.join();
    }

    private static void startAndJoin(Thread thread) {
        thread.start();
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void createdConcurrently() throws InterruptedException {
        String[] names = new String[3];
        inParallel(
                () -> startAndJoin(noting(names, 0)),
                () -> {
                    startAndJoin(noting(names, 1));
                    startAndJoin(noting(names, 2));
                });
        Check.that(
                List.of(names).equals(List.of("Thread-2001", "Thread-3001", "Thread-3002")));
    }

    /** Whichever of the two tasks creates its thread first. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random")
    public void createdConcurrentlyRandom() throws InterruptedException {
        createdConcurrently();
    }

    /** No two events conflict: 1 execution. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 100)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void createdConcurrentlyTrust() throws InterruptedException {
        createdConcurrently();
    }

    /** Main has its new name for the rest of the execution, and is main again in the next one. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void setNameOfMain() throws InterruptedException {
        Thread main = Thread.currentThread();
        Check.that(main.getName().equals("main"));
        Thread.currentThread().setName("renamed");
        String[] seen = new String[1];
        startAndJoin(new Thread(() -> seen[0] = main.getName()));
        Check.that(Thread.currentThread().getName().equals("renamed") && seen[0].equals("renamed"));
    }

    private static class Renaming extends Thread {
        @Override
        public void run() {
            setName(getName() + "+");
            super.setName(super.getName() + "+");
        }
    }

    /** Calls in a subclass and references to the methods. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 10, strategy = "random")
    public void setNameOfAStartedThread() {
        Thread worker = new Renaming();
        startAndJoin(worker);
        Function<Thread, String> name = Thread::getName;
        Check.that(name.apply(worker).equals("Thread-2++"));
        Consumer<String> rename = Thread.currentThread()::setName;
        rename.accept("renamed");
        Supplier<String> own = Thread.currentThread()::getName;
        Check.that(own.get().equals("renamed"));
    }
}
