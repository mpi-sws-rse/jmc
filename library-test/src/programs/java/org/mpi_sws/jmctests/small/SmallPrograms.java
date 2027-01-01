package org.mpi_sws.jmctests.small;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import org.mpi_sws.jmctests.libraries.Outcomes;
import org.mpi_sws.jmctests.libraries.Program;

/**
 * Small programs of two threads, one for each feature. Each reports its result to {@link Outcomes}. SmallProgramsTest
 * has the results that Java allows.
 */
public final class SmallPrograms {
    private SmallPrograms() {}

    static void two(Runnable a, Runnable b) throws InterruptedException {
        Thread t1 = new Thread(a);
        Thread t2 = new Thread(b);
        t1.start();
        t2.start();
        t1.join();
        t2.join();
    }

    /** Control: a lost update on a plain field. */
    public static final class LostUpdate implements Program {
        int x;

        public void run() throws Exception {
            two(() -> x++, () -> x++);
            Outcomes.add(x);
        }
    }

    /** A failing assertion in a worker thread. */
    public static final class WorkerAssert implements Program {
        public void run() throws Exception {
            Thread t = new Thread(() -> { throw new AssertionError("worker"); });
            t.start();
            t.join();
            Outcomes.add("joined");
        }
    }

    /** Two ReentrantLocks taken in opposite orders: two serial orders and a deadlock. */
    public static final class OppositeLocks implements Program {
        final ReentrantLock a = new ReentrantLock();
        final ReentrantLock b = new ReentrantLock();
        String log = "";

        public void run() throws Exception {
            two(
                    () -> { a.lock(); b.lock(); log += "1"; b.unlock(); a.unlock(); },
                    () -> { b.lock(); a.lock(); log += "2"; a.unlock(); b.unlock(); });
            Outcomes.add(log);
        }
    }

    /** The same with monitors. */
    public static final class OppositeMonitors implements Program {
        final Object a = new Object();
        final Object b = new Object();
        String log = "";

        public void run() throws Exception {
            two(
                    () -> { synchronized (a) { synchronized (b) { log += "1"; } } },
                    () -> { synchronized (b) { synchronized (a) { log += "2"; } } });
            Outcomes.add(log);
        }
    }

    /** Re-entrant synchronized methods; the counter is protected throughout. */
    public static final class ReentrantMonitor implements Program {
        int x;

        synchronized void outer() { inner(); x++; }

        synchronized void inner() { x++; }

        public void run() throws Exception {
            two(this::outer, this::outer);
            Outcomes.add(x);
        }
    }

    /** The inner unlock must not release the lock: x is always 4. */
    public static final class HoldCount implements Program {
        final ReentrantLock l = new ReentrantLock();
        int x;

        void f() {
            l.lock();
            l.lock();
            x++;
            l.unlock();
            x++;
            l.unlock();
        }

        public void run() throws Exception {
            two(this::f, this::f);
            Outcomes.add(x);
        }
    }

    /** Take A, take and release B, enter A again. */
    public static final class NestedReenter implements Program {
        final Object a = new Object();
        final Object b = new Object();
        int x;

        void f() {
            synchronized (a) {
                synchronized (b) { x++; }
                synchronized (a) { x++; }
            }
        }

        public void run() throws Exception {
            two(this::f, this::f);
            Outcomes.add(x);
        }
    }

    /** A synchronized method without parameters that throws must release its monitor. */
    public static final class SyncThrows implements Program {
        int x;

        synchronized void bad() { x++; throw new IllegalStateException(); }

        void call() { try { bad(); } catch (IllegalStateException e) { /* expected */ } }

        public void run() throws Exception {
            two(this::call, this::call);
            Outcomes.add(x);
        }
    }

    /** The common declaration of a lock by its interface. */
    public static final class LockInterface implements Program {
        final Lock l = new ReentrantLock();
        int x;

        void f() { l.lock(); try { x++; } finally { l.unlock(); } }

        public void run() throws Exception {
            two(this::f, this::f);
            Outcomes.add(x);
        }
    }

    public static final class WaitNotify implements Program {
        final Object m = new Object();
        boolean ready;

        public void run() throws Exception {
            two(
                    () -> {
                        synchronized (m) {
                            while (!ready) {
                                try { m.wait(); } catch (InterruptedException e) { return; }
                            }
                        }
                    },
                    () -> { synchronized (m) { ready = true; m.notifyAll(); } });
            Outcomes.add("done");
        }
    }

    public static final class ConditionAwait implements Program {
        final ReentrantLock l = new ReentrantLock();
        final Condition c = l.newCondition();
        boolean ready;

        public void run() throws Exception {
            two(
                    () -> {
                        l.lock();
                        try {
                            while (!ready) { c.await(); }
                        } catch (InterruptedException e) {
                            return;
                        } finally {
                            l.unlock();
                        }
                    },
                    () -> { l.lock(); ready = true; c.signalAll(); l.unlock(); });
            Outcomes.add("done");
        }
    }

    public static final class ReadWriteLocks implements Program {
        final ReentrantReadWriteLock l = new ReentrantReadWriteLock();
        int x;

        void f() { l.writeLock().lock(); x++; l.writeLock().unlock(); }

        public void run() throws Exception {
            two(this::f, this::f);
            Outcomes.add(x);
        }
    }

    public static final class NamedThread implements Program {
        int x;

        public void run() throws Exception {
            Thread a = new Thread(() -> x++, "a");
            Thread b = new Thread(() -> x++, "b");
            a.start(); b.start(); a.join(); b.join();
            Outcomes.add(x);
        }
    }

    public static final class GetAndUpdate implements Program {
        final AtomicInteger n = new AtomicInteger();

        public void run() throws Exception {
            two(() -> n.getAndUpdate(v -> v + 1), () -> n.getAndUpdate(v -> v + 1));
            Outcomes.add(n.get());
        }
    }

    /** A race on an array element. */
    public static final class ArrayRace implements Program {
        final int[] n = new int[1];

        public void run() throws Exception {
            two(() -> n[0]++, () -> n[0]++);
            Outcomes.add(n[0]);
        }
    }

    public static final class PoolSubmit implements Program {
        int x;

        public void run() throws Exception {
            ExecutorService e = Executors.newFixedThreadPool(2);
            Future<?> a = e.submit(() -> { x++; });
            Future<?> b = e.submit(() -> { x++; });
            a.get();
            b.get();
            e.shutdown();
            Outcomes.add(x);
        }
    }

    /** A task given to execute() fails; nobody holds a future. */
    public static final class ExecuteFails implements Program {
        public void run() throws Exception {
            ExecutorService e = Executors.newFixedThreadPool(1);
            e.execute(() -> { throw new AssertionError("task"); });
            Future<?> f = e.submit(() -> { });
            f.get();
            e.shutdown();
            Outcomes.add("done");
        }
    }

    /** A callback inside computeIfAbsent touches a shared field. */
    public static final class MapCallback implements Program {
        final ConcurrentHashMap<String, Integer> m = new ConcurrentHashMap<>();
        int calls;

        void f() { m.computeIfAbsent("k", k -> ++calls); }

        public void run() throws Exception {
            two(this::f, this::f);
            Outcomes.add(m.get("k") + "/" + calls);
        }
    }

    /** Two threads share only a list. JMC replaces CopyOnWriteArrayList, so it sees the calls. */
    public static final class ListRace implements Program {
        final java.util.List<Integer> list = new java.util.concurrent.CopyOnWriteArrayList<>();
        int seen = -1;

        public void run() throws Exception {
            two(() -> seen = list.size(), () -> list.add(1));
            Outcomes.add(seen);
        }
    }

    /** The same, with an atomic step on one more variable before each call of the list. */
    public static final class ListRaceWithSteps implements Program {
        final java.util.List<Integer> list = new java.util.concurrent.CopyOnWriteArrayList<>();
        final AtomicInteger touch = new AtomicInteger();
        int seen = -1;

        public void run() throws Exception {
            two(
                    () -> { touch.incrementAndGet(); seen = list.size(); },
                    () -> { touch.incrementAndGet(); list.add(1); });
            Outcomes.add(seen);
        }
    }

    /** A cached size that can stay without the last change of the list. */
    public static class LostInvalidation implements Program {
        final java.util.List<Integer> list = new java.util.concurrent.CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicBoolean fresh = new java.util.concurrent.atomic.AtomicBoolean();
        int copy;

        void touch() {}

        void refresh() { touch(); copy = list.size(); fresh.set(true); }

        public void run() throws Exception {
            two(() -> { if (!fresh.get()) { refresh(); } }, () -> { touch(); list.add(1); fresh.set(false); });
            if (!fresh.get()) { refresh(); }
            Outcomes.add(copy);
        }
    }

    /** The same, with an atomic step on one more variable before each call of the list. */
    public static final class LostInvalidationTouched extends LostInvalidation {
        final AtomicInteger t = new AtomicInteger();

        @Override
        void touch() { t.incrementAndGet(); }
    }

    static final class Shared {
        static int x;

        static synchronized void a() { x++; }

        static synchronized void b() { x++; }

        static void block() { synchronized (Shared.class) { x++; } }
    }

    /** Two static synchronized methods of one class exclude each other. */
    public static final class StaticSync implements Program {
        public void run() throws Exception {
            Shared.x = 0;
            two(Shared::a, Shared::b);
            Outcomes.add(Shared.x);
        }
    }

    /** A static synchronized method excludes a block on the class object. */
    public static final class StaticSyncBlock implements Program {
        public void run() throws Exception {
            Shared.x = 0;
            two(Shared::a, Shared::block);
            Outcomes.add(Shared.x);
        }
    }

    /** A JDK list is the monitor, and its content changes while it is held. */
    public static final class SyncOnList implements Program {
        int x;

        public void run() throws Exception {
            java.util.List<Integer> list = new java.util.ArrayList<>();
            Runnable r = () -> { synchronized (list) { list.add(1); x++; } };
            two(r, r);
            Outcomes.add(x);
        }
    }

    /** Two different monitors that are equal do not exclude each other. */
    public static final class EqualMonitors implements Program {
        int x;

        public void run() throws Exception {
            Object a = new java.util.ArrayList<>();
            Object b = new java.util.ArrayList<>();
            two(() -> { synchronized (a) { x++; } }, () -> { synchronized (b) { x++; } });
            Outcomes.add(x);
        }
    }

    static class Keyed {
        int key;

        @Override public int hashCode() { return key; }
    }

    static final class SubKeyed extends Keyed {}

    /** The object's class inherits a hash code that reads the shared field. */
    public static final class InheritedHash implements Program {
        public void run() throws Exception {
            SubKeyed o = new SubKeyed();
            int[] seen = new int[1];
            two(() -> o.key = 1, () -> seen[0] = o.key);
            Outcomes.add(seen[0]);
        }
    }

    /** The same with the hash code declared in the object's own class. */
    public static final class OwnHash implements Program {
        public void run() throws Exception {
            Keyed o = new Keyed();
            int[] seen = new int[1];
            two(() -> o.key = 1, () -> seen[0] = o.key);
            Outcomes.add(seen[0]);
        }
    }

    static class NamedList extends java.util.concurrent.CopyOnWriteArrayList<Integer> {
        int x;

        synchronized void addSynchronized(int i) { add(i); x++; }
    }

    /** A synchronized method of a class that extends a list changes the content. */
    public static final class SubclassMonitor implements Program {
        public void run() throws Exception {
            NamedList list = new NamedList();
            two(() -> list.addSynchronized(1), () -> list.addSynchronized(2));
            Outcomes.add(list.x);
        }
    }
}
