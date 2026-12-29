package org.mpi_sws.jmc.test.threads;

import org.mpi_sws.jmc.runtime.JmcRuntime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.mpi_sws.jmc.api.mp.Nondet;

/**
 * Programs that call {@link Thread#run()} themselves. With {@code direct} the body is run by that
 * call, and without it by an ordinary method call: both are the same program.
 */
final class DirectRunProgram {

    private final boolean direct;
    private int x;

    DirectRunProgram(boolean direct) {
        this.direct = direct;
    }

    private void body() {
        int read = x;
        x = read + 1;
    }

    private void runBody() {
        if (direct) {
            new Thread(this::body).run();
        } else {
            body();
        }
    }

    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Main runs the body between its own accesses. */
    int alone() {
        x = 1;
        runBody();
        runBody();
        return x;
    }

    /** Main runs the body at the same time as another thread. */
    int besideAWorker() {
        Thread worker = new Thread(this::body);
        worker.start();
        runBody();
        join(worker);
        return x;
    }

    /** Two workers run it. */
    int inWorkers() {
        Thread a = new Thread(this::runBody);
        Thread b = new Thread(this::runBody);
        a.start();
        b.start();
        join(a);
        join(b);
        return x;
    }

    /** Main runs the body itself, and then starts the same thread object beside a worker. */
    int startedLater() {
        Thread worker = new Thread(this::body);
        Thread t = new Thread(this::body);
        worker.start();
        if (direct) {
            t.run();
        } else {
            body();
        }
        t.start();
        join(t);
        join(worker);
        return x;
    }

    /** A thread whose body can run itself again. */
    private final class Again extends Thread {
        private boolean again = direct;

        @Override
        public void run() {
            body();
            if (again) {
                again = false;
                run();
            } else if (!direct) {
                body();
            }
        }
    }

    /** A thread whose body also runs the one of its superclass. */
    private final class WithSuper extends Thread {
        WithSuper(Runnable target) {
            super(target);
        }

        @Override
        public void run() {
            body();
            if (direct) {
                super.run();
            } else {
                body();
            }
        }
    }

    /** A started thread and main run a body that calls {@code super.run()}. */
    int runsItsSuperclass() {
        Thread t = new WithSuper(this::body);
        t.start();
        new WithSuper(this::body).run();
        join(t);
        return x;
    }

    /** The same without anything to run in the superclass. */
    static void superclassWithoutABody() {
        Thread t =
                new Thread() {
                    @Override
                    public void run() {
                        super.run();
                    }
                };
        t.start();
        join(t);
    }

    /** The body of a started thread calls the run method of its own thread object. */
    int runsItself() {
        Thread worker = new Thread(this::body);
        Thread t = new Again();
        worker.start();
        t.start();
        join(worker);
        join(t);
        return x;
    }

    /** A task of a pool runs a thread object that is not started. */
    int inAPool() {
        ExecutorService pool = Executors.newFixedThreadPool(1);
        pool.submit(this::runBody);
        runBody();
        pool.shutdown();
        try {
            pool.awaitTermination(1, TimeUnit.DAYS);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return x;
    }

    /** A worker of a scheduled pool runs the body of a thread object, and main the body itself. */
    int scheduled() {
        ScheduledExecutorService pool = Executors.newScheduledThreadPool(1);
        pool.schedule(direct ? new Thread(this::body) : (Runnable) this::body, 0, TimeUnit.SECONDS);
        body();
        pool.shutdown();
        try {
            pool.awaitTermination(1, TimeUnit.DAYS);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
        return x;
    }

    /** The caller gets the exception of the body. */
    static boolean exceptionReachesTheCaller() {
        try {
            new Thread(
                            () -> {
                                throw new IllegalStateException("of the body");
                            })
                    .run();
            return false;
        } catch (IllegalStateException e) {
            return "of the body".equals(e.getMessage());
        }
    }

    /** Main or a worker runs a body with an operation that the strategy refuses, and catches it. */
    static void catchesARefusal(boolean inAWorker, Runnable caught) {
        Runnable call =
                () -> {
                    try {
                        new Thread(() -> Nondet.chooseIndex(2)).run();
                    } catch (RuntimeException e) {
                        caught.run();
                    }
                };
        if (inAWorker) {
            Thread worker = new Thread(call);
            worker.start();
            join(worker);
        } else {
            call.run();
        }
    }

    /** The task of the worker in {@link #failsInAWorker}. */
    static long failingWorker;

    /** A worker runs a body that fails. */
    static void failsInAWorker() {
        Thread worker =
                new Thread(
                        () -> {
                            failingWorker = JmcRuntime.currentTask();
                            new Thread(
                                            () -> {
                                                throw new AssertionError("of the body");
                                            })
                                    .run();
                        });
        worker.start();
        join(worker);
    }
}
