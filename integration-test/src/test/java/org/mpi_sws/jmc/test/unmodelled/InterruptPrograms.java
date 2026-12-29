package org.mpi_sws.jmc.test.unmodelled;

import java.io.Serializable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.api.util.statements.JmcAssume;

/**
 * The programs of {@link InterruptRefusedTest} (instrumented). Unless the comment says otherwise,
 * main starts at most one thread, the worker, which only reads and writes fields. No method that a
 * test calls names {@code Thread} in its parameters or its result, also not as a type argument: the
 * agent replaces that type in this class, and not in the tests, so an object of {@code Thread}
 * itself cannot be passed to this class.
 */
public class InterruptPrograms {

    /** The number of steps of the worker. */
    private static final int STEPS = 5;

    /** Set by the worker when it runs. */
    boolean started;

    /** Written by the worker in each step. */
    int x;

    /** A thread class of the program that inherits {@code interrupt()}. */
    static class Worker extends Thread {
        /** Creates the thread with its body. */
        Worker(Runnable body) {
            super(body);
        }

        /** Interrupts this thread by a call on {@code super}, from a method of another name. */
        void stopNow() {
            super.interrupt();
        }
    }

    /** A thread class of the program with its own {@code interrupt()}. */
    static class OverridingWorker extends Thread {
        /** Run when the method of this class is entered. */
        private final Runnable entered;

        /** Creates the thread with its body. */
        OverridingWorker(Runnable body, Runnable entered) {
            super(body);
            this.entered = entered;
        }

        @Override
        public void interrupt() {
            entered.run();
            super.interrupt();
        }
    }

    /** An interface of the program with a method of the same name. */
    interface Stoppable {
        /** Stops the object. */
        void interrupt();
    }

    /** A thread class whose inherited {@code interrupt()} implements that of the interface. */
    static class StoppableWorker extends Thread implements Stoppable {
        /** Creates the thread with its body. */
        StoppableWorker(Runnable body) {
            super(body);
        }
    }

    /** A class that implements the interface and is no thread. */
    static class Bell implements Stoppable {
        /** The number of calls. */
        int rung;

        @Override
        public void interrupt() {
            rung = rung + 1;
        }
    }

    /**
     * A thread class that the agent leaves as it is, so that a thread can be started outside a
     * check and passed to this class. It declares {@code interrupt()} itself, for a method
     * reference to name this class and not {@code Thread}.
     */
    @JmcIgnoreInstrumentation
    static class PlainThread extends Thread {
        /** Creates the thread with its body. */
        PlainThread(Runnable body) {
            super(body);
        }

        @Override
        public void interrupt() {
            super.interrupt();
        }
    }

    /** Counts the calls of {@link SerializableBell}, also outside a check; not instrumented. */
    @JmcIgnoreInstrumentation
    static class Rings {
        /** The number of calls. */
        private static int rings;

        /** Counts a call. */
        static synchronized void ring() {
            rings++;
        }

        /** Returns the number of calls. */
        static synchronized int count() {
            return rings;
        }
    }

    /** A serializable class without fields that implements the interface and is no thread. */
    static class SerializableBell implements Stoppable, Serializable {
        @Override
        public void interrupt() {
            Rings.ring();
        }
    }

    /** A class that is no thread and has a method of the same name. */
    static class Alarm {
        /** The number of calls. */
        int rung;

        /** Counts the call. */
        public void interrupt() {
            rung = rung + 1;
        }
    }

    /** A subclass that calls the method of {@link Alarm} on {@code super}. */
    static class LoudAlarm extends Alarm {
        @Override
        public void interrupt() {
            super.interrupt();
        }
    }

    /** The body of the worker. */
    private void work() {
        started = true;
        for (int i = 0; i < STEPS; i++) {
            x = x + 1;
        }
    }

    /** Reads {@link #x} until it has a value that nobody writes here. */
    private void loop() {
        while (x < 2) {
            // waits for a write that nobody does
        }
    }

    /** Joins the thread; no exception is expected. */
    private static void join(Thread t) {
        try {
            t.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Main reads {@link #started} until it is set, at most {@code reads} times, interrupts the
     * worker if it was set, and joins it.
     */
    public void interruptsStartedWorker(int reads) {
        Thread t = new Thread(this::work);
        t.start();
        boolean seen = false;
        for (int i = 0; i < reads && !seen; i++) {
            seen = started;
        }
        if (seen) {
            t.interrupt();
        }
        join(t);
    }

    /** Main interrupts the worker as soon as {@code start()} has returned, and joins it. */
    public void interruptsRightAfterStart() {
        Thread t = new Thread(this::work);
        t.start();
        t.interrupt();
        join(t);
    }

    /** Main joins the worker and then interrupts it. */
    public void interruptsEndedWorker() {
        Thread t = new Thread(this::work);
        t.start();
        join(t);
        t.interrupt();
    }

    /** Main interrupts itself. */
    public void mainInterruptsItself() {
        x = 1;
        Thread.currentThread().interrupt();
        x = 2;
    }

    /** The worker interrupts itself and goes on; main joins it. */
    public void workerInterruptsItself() {
        Thread t =
                new Thread(
                        () -> {
                            x = 1;
                            Thread.currentThread().interrupt();
                            x = 2;
                        });
        t.start();
        join(t);
    }

    /** Main interrupts a thread of a class that inherits {@code interrupt()}. */
    public void interruptsSubclass() {
        Worker w = new Worker(this::work);
        w.start();
        w.interrupt();
        join(w);
    }

    /** Main calls a method of the thread class that calls {@code super.interrupt()}. */
    public void interruptsThroughSuper() {
        Worker w = new Worker(this::work);
        w.start();
        w.stopNow();
        join(w);
    }

    /**
     * Main interrupts a thread of a class that overrides {@code interrupt()}.
     *
     * @param entered run when the method of that class is entered
     */
    public void interruptsOverridingSubclass(Runnable entered) {
        OverridingWorker w = new OverridingWorker(this::work, entered);
        w.start();
        w.interrupt();
        join(w);
    }

    /**
     * As {@link #interruptsOverridingSubclass}, but the call is made by code that is not
     * instrumented.
     *
     * @param entered run when the method of the thread class is entered
     * @param caller calls {@code interrupt()} on the thread that it gets
     */
    public void overridingSubclassInterruptedBy(Runnable entered, Consumer<Object> caller) {
        OverridingWorker w = new OverridingWorker(this::work, entered);
        w.start();
        caller.accept(w);
        join(w);
    }

    /** Main interrupts the worker by a call through an interface of the program. */
    public void interruptsThroughInterface() {
        StoppableWorker w = new StoppableWorker(this::work);
        w.start();
        ((Stoppable) w).interrupt();
        join(w);
    }

    /** Main interrupts the worker by a method reference through an interface of the program. */
    public void interruptsByReferenceThroughInterface() {
        StoppableWorker w = new StoppableWorker(this::work);
        w.start();
        Stoppable s = w;
        Runnable r = s::interrupt;
        r.run();
        join(w);
    }

    /** Main interrupts the worker by a method reference on the thread object. */
    public void interruptsByReferenceOnObject() {
        Thread t = new Thread(this::work);
        t.start();
        Runnable r = t::interrupt;
        r.run();
        join(t);
    }

    /** Main interrupts the worker by a method reference that gets the thread as its argument. */
    public void interruptsByReferenceOnArgument() {
        Thread t = new Thread(this::work);
        t.start();
        Consumer<Thread> c = Thread::interrupt;
        c.accept(t);
        join(t);
    }

    /** Main creates both method references and uses none. */
    public void createsReferencesOnly() {
        Thread t = new Thread(this::work);
        Runnable r = t::interrupt;
        Consumer<Thread> c = Thread::interrupt;
        if (r == null || c == null) {
            throw new AssertionError("no method reference");
        }
        t.start();
        join(t);
    }

    /**
     * Calls {@code interrupt()} on objects that are no threads: directly, by both forms of a
     * method reference, and on {@code super}.
     *
     * @param allCalled run at the end if each of the four calls has reached its method
     */
    public void interruptsWhatIsNoThread(Runnable allCalled) {
        Alarm alarm = new Alarm();
        alarm.interrupt();
        Runnable r = alarm::interrupt;
        r.run();
        Consumer<Alarm> c = Alarm::interrupt;
        c.accept(alarm);
        Alarm loud = new LoudAlarm();
        loud.interrupt();
        if (alarm.rung == 3 && loud.rung == 1) {
            allCalled.run();
        }
    }

    /**
     * Calls {@code interrupt()} through the interface on an object that is no thread: directly
     * and by both forms of a method reference.
     *
     * @param allCalled run at the end if each of the three calls has reached the method
     */
    public void interruptsWhatIsNoThreadThroughInterface(Runnable allCalled) {
        Bell bell = new Bell();
        Stoppable s = bell;
        s.interrupt();
        Runnable r = s::interrupt;
        r.run();
        Consumer<Stoppable> c = Stoppable::interrupt;
        c.accept(s);
        if (bell.rung == 3) {
            allCalled.run();
        }
    }

    /**
     * Main reads a field for ever and interrupts itself in a {@code finally} block.
     *
     * @param left run at the end of the {@code finally} block
     */
    public void mainLoopsAndInterruptsItselfAtTheEnd(Runnable left) {
        try {
            loop();
        } finally {
            Thread.currentThread().interrupt();
            left.run();
        }
    }

    /**
     * Main waits for a notification that never comes, and would interrupt itself where it catches
     * an {@link InterruptedException}. If the runtime ends the wait, this does not arrive as an
     * {@code InterruptedException}, so the {@code catch} block is not entered. The worker needs
     * the monitor before it reads a field for ever, so it does that only when main waits.
     *
     * @param left run at the start of the {@code catch} block, before the interrupt
     */
    public void mainWaitsAndRestoresTheFlag(Runnable left) {
        Object o = new Object();
        Thread t =
                new Thread(
                        () -> {
                            synchronized (o) {
                                started = true;
                            }
                            loop();
                        });
        synchronized (o) {
            t.start();
            try {
                o.wait();
            } catch (InterruptedException e) {
                left.run();
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * The worker fails. Main joins it, reads a field for ever, and interrupts itself in a {@code
     * finally} block.
     *
     * @param failure what the worker throws
     * @param left run at the end of the {@code finally} block
     */
    public void workerFailsAndMainLoops(AssertionError failure, Runnable left) {
        Thread t =
                new Thread(
                        () -> {
                            throw failure;
                        });
        t.start();
        join(t);
        mainLoopsAndInterruptsItselfAtTheEnd(left);
    }

    /**
     * The worker is halted by an assumption that does not hold, and interrupts itself in a {@code
     * finally} block; main joins it.
     */
    public void haltedWorkerInterruptsItself() {
        Thread t =
                new Thread(
                        () -> {
                            try {
                                JmcAssume.assume(false);
                            } finally {
                                Thread.currentThread().interrupt();
                            }
                        });
        t.start();
        join(t);
    }

    /** Main interrupts the group of threads that it belongs to. */
    public void interruptsOwnGroup() {
        x = 1;
        Thread.currentThread().getThreadGroup().interrupt();
        x = 2;
    }

    /** Main interrupts the group of the worker; it asks for the group before the worker can end. */
    public void interruptsGroupOfWorker() {
        Thread t = new Thread(this::work);
        ThreadGroup group = t.getThreadGroup();
        t.start();
        group.interrupt();
        join(t);
    }

    /** Main interrupts the group that it belongs to by a method reference. */
    public void interruptsGroupByReference() {
        ThreadGroup group = Thread.currentThread().getThreadGroup();
        Runnable r = group::interrupt;
        r.run();
    }

    /** Creates a pool with one thread. */
    private static ExecutorService pool(boolean scheduled) {
        if (scheduled) {
            return Executors.newScheduledThreadPool(1);
        }
        return Executors.newFixedThreadPool(1);
    }

    /** Shuts the pool down and waits for the end of its tasks, without a look at their results. */
    private static void end(ExecutorService pool) {
        pool.shutdown();
        try {
            pool.awaitTermination(1, TimeUnit.MINUTES);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Two tasks run one after the other on the thread of a pool. The first is halted by an
     * assumption that does not hold, and can call {@code interrupt()} on what {@code
     * Thread.currentThread()} gives it in a {@code finally} block. In a pool that is an object
     * of JMC, not the thread of the pool, so the flag of that thread tells nothing about the call.
     *
     * @param scheduled whether the pool is a scheduled one
     * @param firstInterrupts whether the first task makes that call
     * @param left run by the first task at the end of the {@code finally} block
     * @param second run by the second task
     * @param interrupts whether the second task then makes the same call
     */
    public void haltedPoolTaskAndAnother(
            boolean scheduled,
            boolean firstInterrupts,
            Runnable left,
            Runnable second,
            boolean interrupts) {
        ExecutorService pool = pool(scheduled);
        pool.execute(
                () -> {
                    try {
                        JmcAssume.assume(false);
                    } finally {
                        if (firstInterrupts) {
                            Thread.currentThread().interrupt();
                        }
                        left.run();
                    }
                });
        pool.execute(
                () -> {
                    second.run();
                    if (interrupts) {
                        Thread.currentThread().interrupt();
                    }
                });
        end(pool);
    }

    /**
     * A thread fails while it holds a lock. Main joins it and then starts the worker, which waits
     * for that lock for ever and interrupts itself in a {@code finally} block; main joins it.
     *
     * @param failure what the first thread throws
     * @param left run by the worker at the end of the {@code finally} block
     */
    public void workerWaitsForLockOfFailedThread(AssertionError failure, Runnable left) {
        ReentrantLock lock = new ReentrantLock();
        Thread failing =
                new Thread(
                        () -> {
                            lock.lock();
                            throw failure;
                        });
        failing.start();
        join(failing);
        Thread waiting =
                new Thread(
                        () -> {
                            try {
                                lock.lock();
                            } finally {
                                Thread.currentThread().interrupt();
                                left.run();
                            }
                        });
        waiting.start();
        join(waiting);
    }

    /** Main uses both serializable method references on an object that is no thread. */
    public void usesSerializableReferences() {
        serializableReferenceOnObject().run();
        serializableReferenceOnArgument().accept(new SerializableBell());
    }

    /**
     * Main interrupts the worker, catches what that throws, and goes on to its end.
     *
     * @param caught run when main has caught an exception
     */
    public void mainCatches(Runnable caught) {
        Thread t = new Thread(this::work);
        t.start();
        try {
            t.interrupt();
        } catch (RuntimeException e) {
            caught.run();
        }
        join(t);
    }

    /**
     * The worker interrupts itself, catches what that throws, and goes on to its end.
     *
     * @param caught run when the worker has caught a throwable
     */
    public void workerCatches(Runnable caught) {
        Thread t =
                new Thread(
                        () -> {
                            try {
                                Thread.currentThread().interrupt();
                            } catch (Throwable e) {
                                caught.run();
                            }
                            x = 1;
                        });
        t.start();
        join(t);
    }

    /** Main starts and joins the worker; nobody is interrupted. */
    public void interruptsNobody() {
        Thread t = new Thread(this::work);
        t.start();
        join(t);
    }

    /**
     * Interrupts the object that {@code Thread.currentThread()} gives, for a call outside a
     * check. On a thread that is not one of a check, this is an object made for the call and not
     * the running thread.
     *
     * @return whether that object is interrupted afterwards
     */
    public static boolean interruptsCurrentThread() {
        Thread t = Thread.currentThread();
        t.interrupt();
        return t.isInterrupted();
    }

    /**
     * As {@link #interruptsCurrentThread}, by a method reference that gets the thread as its
     * argument.
     *
     * @return whether that object is interrupted afterwards
     */
    public static boolean interruptsCurrentThreadByReference() {
        Thread t = Thread.currentThread();
        Consumer<Thread> c = Thread::interrupt;
        c.accept(t);
        return t.isInterrupted();
    }

    /**
     * Returns a method reference of this class that interrupts the thread it gets.
     *
     * @return the method reference
     */
    static Consumer<PlainThread> interrupter() {
        return PlainThread::interrupt;
    }

    /**
     * Returns a serializable method reference, through the interface, on a {@link
     * SerializableBell}.
     *
     * @return the method reference
     */
    static Runnable serializableReferenceOnObject() {
        Stoppable bell = new SerializableBell();
        return (Runnable & Serializable) bell::interrupt;
    }

    /**
     * Returns a serializable method reference, through the interface, on its argument.
     *
     * @return the method reference
     */
    static Consumer<Stoppable> serializableReferenceOnArgument() {
        return (Consumer<Stoppable> & Serializable) Stoppable::interrupt;
    }
}
