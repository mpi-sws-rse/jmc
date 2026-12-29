package org.mpi_sws.jmc.test.unmodelled;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.RandomSchedulingStrategy;
import org.mpi_sws.jmc.test.support.Recorded;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.Serializable;
import java.lang.ref.Cleaner;
import java.lang.ref.PhantomReference;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.SoftReference;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.Date;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.AtomicLongFieldUpdater;
import java.util.concurrent.atomic.AtomicMarkableReference;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.locks.StampedLock;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import java.util.function.Supplier;

/** A check ends with "not supported" and the name when the program reaches an unmodelled call. */
public class UnmodelledCallTest {

    private interface Program {
        void run() throws Exception;
    }

    private static JmcModelChecker checker(String strategy) throws JmcCheckerException {
        return new JmcModelChecker(
                new JmcCheckerConfiguration.Builder()
                        .numIterations(50)
                        .strategyType(strategy)
                        .seed(1L)
                        .reportPath("build/test-results/jmc-report")
                        .build());
    }

    private static JmcFunctionalTestTarget target(Program program) {
        return new JmcFunctionalTestTarget(
                "unmodelled",
                () -> {
                    try {
                        program.run();
                    } catch (RuntimeException e) {
                        throw e;
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                });
    }

    private static void check(String strategy, Program program) throws JmcCheckerException {
        checker(strategy).check(target(program));
    }

    private static void refused(String name, Program program) {
        for (String strategy : new String[] {"random", "trust"}) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class, () -> check(strategy, program), strategy);
            assertEquals("not supported: " + name, e.getMessage(), strategy);
        }
    }

    private static void accepted(Program program) throws JmcCheckerException {
        check("random", program);
        check("trust", program);
    }

    private static void inWorker(Runnable body) throws InterruptedException {
        Thread t = new Thread(body);
        t.start();
        t.join();
    }

    @Test
    void constructors() {
        refused("new java.util.concurrent.Semaphore(int)", () -> new Semaphore(1).acquire());
        refused("new java.util.concurrent.CountDownLatch(int)", () -> new CountDownLatch(1));
        refused(
                "new java.util.concurrent.ConcurrentLinkedQueue()",
                () -> new ConcurrentLinkedQueue<Integer>().add(1));
        refused(
                "new java.util.concurrent.locks.StampedLock()",
                () -> new StampedLock().writeLock());
    }

    /** The exception of a worker does not reach main. */
    @Test
    void inAWorker() {
        refused(
                "new java.util.concurrent.Semaphore(int)", () -> inWorker(() -> new Semaphore(1)));
    }

    @Test
    void theProgramCatchesTheException() {
        refused(
                "new java.util.concurrent.Semaphore(int)",
                () -> {
                    try {
                        new Semaphore(1).acquire();
                    } catch (Exception e) {
                        // a program can do this
                    }
                });
    }

    /** The assertion fails because the refusal has ended the worker; it is not what is reported. */
    @Test
    void aFailureCausedByTheRefusalIsNotReported() {
        refused(
                "new java.util.concurrent.Semaphore(int)",
                () -> {
                    int[] x = new int[1];
                    inWorker(
                            () -> {
                                new Semaphore(1);
                                x[0] = 1;
                            });
                    assertEquals(1, x[0]);
                });
    }

    private static class Flag {
        int set;
    }

    /** The call is reached only if the reader comes after the writer. */
    @Test
    void reachedInSomeExecutionsOnly() {
        refused(
                "new java.util.concurrent.Semaphore(int)",
                () -> {
                    Flag flag = new Flag();
                    Thread writer = new Thread(() -> flag.set = 1);
                    Thread reader =
                            new Thread(
                                    () -> {
                                        if (flag.set == 1) {
                                            new Semaphore(1);
                                        }
                                    });
                    writer.start();
                    reader.start();
                    writer.join();
                    reader.join();
                });
    }

    @Test
    void neverReached() throws Exception {
        accepted(
                () -> {
                    Flag flag = new Flag();
                    if (flag.set == 1) {
                        new Semaphore(1).acquire();
                        new ThreadPoolExecutor(
                                1, 1, 0L, TimeUnit.MILLISECONDS, new LinkedBlockingQueue<>());
                    }
                });
    }

    /** What was refused in one check is not carried into the next one. */
    @Test
    void theNextCheckIsNotAffected() throws Exception {
        refused("new java.util.concurrent.Semaphore(int)", () -> new Semaphore(1));
        accepted(() -> inWorker(() -> {}));
        assertEquals(1, new Semaphore(1).availablePermits(), "outside a check nothing is refused");
    }

    @Test
    void methodReference() {
        refused(
                "new java.util.concurrent.ConcurrentLinkedQueue()",
                () -> {
                    Supplier<Object> s = ConcurrentLinkedQueue::new;
                    s.get();
                });
    }

    /** Creating a method reference is not a call. */
    @Test
    void methodReferenceThatIsNotUsed() throws Exception {
        Supplier<Object> made = Semaphore0::make;
        accepted(
                () -> {
                    Supplier<Object> s = ConcurrentLinkedQueue::new;
                    assertEquals(false, s == null);
                });
        Supplier<Object> outside = ConcurrentLinkedQueue::new;
        assertEquals(ConcurrentLinkedQueue.class, outside.get().getClass());
        refused("new java.util.concurrent.ConcurrentLinkedQueue()", () -> outside.get());
        refused("new java.util.concurrent.Semaphore(int)", () -> made.get());
    }

    private static final class Semaphore0 {
        static Object make() {
            IntFunction<Semaphore> f = Semaphore::new;
            return f.apply(1);
        }
    }

    /** On a captured object, on an argument, and of an interface. */
    @Test
    void methodReferencesToMethods() throws Exception {
        Semaphore semaphore = new Semaphore(3);
        refused(
                "java.util.concurrent.Semaphore.tryAcquire(int)",
                () -> {
                    IntPredicate p = semaphore::tryAcquire;
                    p.test(1);
                });
        refused(
                "java.util.concurrent.Semaphore.release()",
                () -> {
                    Consumer<Semaphore> c = Semaphore::release;
                    c.accept(semaphore);
                });
        Lock lock = new StampedLock().asReadLock();
        refused(
                "java.util.concurrent.locks.Lock.lock()",
                () -> {
                    Runnable r = lock::lock;
                    r.run();
                });
        IntPredicate p = semaphore::tryAcquire;
        assertEquals(true, p.test(2));
        assertEquals(1, semaphore.availablePermits());
    }

    private static class OwnQueue extends LinkedBlockingQueue<Integer> {}

    /** The class is of the program, the code of {@code put} is of the JDK. */
    @Test
    void anObjectWithInheritedCodeOfTheJdk() {
        BlockingQueue<Integer> queue = new OwnQueue();
        refused("java.util.concurrent.BlockingQueue.put(Object)", () -> queue.put(1));
    }

    private static class OwnPut extends LinkedBlockingQueue<Integer> {
        int seen;

        @Override
        public void put(Integer x) {
            seen = x;
        }
    }

    /** The class inherits code of the JDK, but not the method that is called. */
    @Test
    void anObjectWithItsOwnMethod() throws Exception {
        OwnPut queue = new OwnPut();
        BlockingQueue<Integer> view = queue;
        accepted(
                () -> {
                    queue.seen = 0;
                    view.put(1);
                    assertEquals(1, queue.seen);
                });
        refused("java.util.concurrent.BlockingQueue.take()", () -> view.take());
    }

    private static class OwnScheduledPool extends ScheduledThreadPoolExecutor {
        OwnScheduledPool() {
            super(1);
        }
    }

    /** The JDK's shutdown, which the replacement calls, uses methods that JMC does not model. */
    @Test
    void aPoolOfTheProgram() throws Exception {
        accepted(() -> new OwnScheduledPool().shutdown());
    }

    private interface SerializableSupplier extends Supplier<Object>, Serializable {}

    /** It keeps the method that it names, which reading it back compares. */
    @Test
    void serializableMethodReference() throws Exception {
        SerializableSupplier made = ConcurrentLinkedQueue::new;
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        new ObjectOutputStream(bytes).writeObject(made);
        Object read =
                new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())).readObject();
        assertEquals(ConcurrentLinkedQueue.class, ((SerializableSupplier) read).get().getClass());
        refused(
                "new java.util.concurrent.ConcurrentLinkedQueue()",
                () -> {
                    SerializableSupplier s = ConcurrentLinkedQueue::new;
                });
    }

    private interface SerializableCallable extends Callable<Object>, Serializable {}

    /** Whether the call is modelled depends on the object. */
    @Test
    void serializableMethodReferenceToAnInterface() throws Exception {
        Future<String> future = Recorded.future("a");
        SerializableCallable outside = future::get;
        assertEquals("a", outside.call());
        refused("java.util.concurrent.Future.get()", () -> outside.call());
        refused(
                "java.util.concurrent.Future.get()",
                () -> {
                    SerializableCallable c = future::get;
                    c.call();
                });
        accepted(
                () -> {
                    SerializableCallable unused = future::get;
                });
    }

    private static class NamedLikeAnAddedMethod {
        static void jmcEquals() {
            new Semaphore(1);
        }
    }

    private interface InterfaceWithSuchAMethod {
        static boolean jmcEquals(Object other) {
            new Semaphore(1);
            return true;
        }
    }

    @Test
    void aMethodNamedLikeAnAddedOne() {
        refused(
                "new java.util.concurrent.Semaphore(int)",
                () -> InterfaceWithSuchAMethod.jmcEquals(null));
        refused(
                "new java.util.concurrent.Semaphore(int)",
                () -> NamedLikeAnAddedMethod.jmcEquals());
    }

    private static class OwnLock extends ReentrantLock {
        int queued() {
            return getQueuedThreads().size();
        }
    }

    private static class OwnAtomic extends AtomicInteger {}

    /** The call names the class of the program. */
    @Test
    void inheritedMethods() throws Exception {
        refused(
                "java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)",
                () -> new OwnLock().tryLock(1, TimeUnit.SECONDS));
        refused(
                "java.util.concurrent.locks.ReentrantLock.hasQueuedThreads()",
                () -> new OwnLock().hasQueuedThreads());
        refused(
                "java.util.concurrent.locks.ReentrantLock.getQueuedThreads()",
                () -> new OwnLock().queued());
        refused(
                "java.util.concurrent.atomic.AtomicInteger.lazySet(int)",
                () -> new OwnAtomic().lazySet(1));
        accepted(
                () -> {
                    OwnLock lock = new OwnLock();
                    lock.lock();
                    lock.unlock();
                    new OwnAtomic().incrementAndGet();
                });
    }

    /** A lock of the program, made of modelled parts. */
    private static class MyLock implements Lock {
        private final ReentrantLock lock = new ReentrantLock();

        @Override
        public void lock() {
            lock.lock();
        }

        @Override
        public void unlock() {
            lock.unlock();
        }

        @Override
        public boolean tryLock() {
            return lock.tryLock();
        }

        @Override
        public boolean tryLock(long time, TimeUnit unit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void lockInterruptibly() {
            throw new UnsupportedOperationException();
        }

        @Override
        public Condition newCondition() {
            throw new UnsupportedOperationException();
        }
    }

    @Test
    void anInterfaceThatTheProgramImplements() throws Exception {
        accepted(
                () -> {
                    Lock lock = new MyLock();
                    int[] x = new int[1];
                    Runnable body =
                            () -> {
                                lock.lock();
                                x[0]++;
                                lock.unlock();
                            };
                    Thread t = new Thread(body);
                    t.start();
                    body.run();
                    t.join();
                    assertEquals(2, x[0]);
                });
    }

    /** The objects are of the JDK although the interfaces are modelled. */
    @Test
    void objectsOfTheJdkBehindAnInterface() {
        Future<String> future = Recorded.future("a");
        refused("java.util.concurrent.Future.get()", () -> future.get());
        ExecutorService pool = Recorded.pool();
        refused("java.util.concurrent.ExecutorService.submit(Runnable)", () -> pool.submit(() -> {}));
        pool.shutdown();
    }

    @Test
    void timeUnit() throws Exception {
        refused(
                "java.util.concurrent.TimeUnit.timedWait(Object, long)",
                () -> {
                    Object o = new Object();
                    synchronized (o) {
                        TimeUnit.MILLISECONDS.timedWait(o, 10);
                    }
                });
        accepted(() -> assertEquals(1000, TimeUnit.SECONDS.toMillis(1)));
    }

    /** The class is modelled, the method is not. */
    @Test
    void missingMethodOfAReplacement() {
        refused(
                "java.util.concurrent.atomic.AtomicInteger.lazySet(int)",
                () -> new AtomicInteger(0).lazySet(1));
        refused(
                "java.util.concurrent.locks.ReentrantLock.hasQueuedThreads()",
                () -> new ReentrantLock().hasQueuedThreads());
        refused(
                "new java.lang.Thread(ThreadGroup, Runnable, String)",
                () -> new Thread(null, () -> {}, "name"));
    }

    @Test
    void timedForms() throws Exception {
        refused(
                "java.lang.Object.wait(long)",
                () -> {
                    Object o = new Object();
                    synchronized (o) {
                        o.wait(10);
                    }
                });
        refused(
                "java.lang.Object.wait(long, int)",
                () -> {
                    Object o = new Object();
                    synchronized (o) {
                        o.wait(10, 1);
                    }
                });
        refused(
                "java.util.concurrent.locks.ReentrantLock.tryLock(long, TimeUnit)",
                () -> new ReentrantLock().tryLock(1, TimeUnit.SECONDS));
    }

    private static class WaitsOnSuper {
        synchronized void timed() throws InterruptedException {
            try {
                super.wait(1);
            } catch (IllegalMonitorStateException e) {
                // the monitor is not held, because JMC replaces it
            }
        }
    }

    @Test
    void waitOfTheSuperclass() {
        refused("java.lang.Object.wait(long)", () -> new WaitsOnSuper().timed());
    }

    /** A strategy whose clean-up fails after the refusal. */
    @Test
    void aFailingCleanUpDoesNotReplaceTheRefusal() {
        for (boolean atTearDown : new boolean[] {false, true}) {
            JmcCheckerException e =
                    assertThrows(
                            JmcCheckerException.class,
                            () ->
                                    new JmcModelChecker(
                                                    new JmcCheckerConfiguration.Builder()
                                                            .numIterations(5)
                                                            .strategyConstructor(
                                                                    c -> new FailingCleanUp(atTearDown))
                                                            .reportPath("build/test-results/jmc-report")
                                                            .build())
                                            .check(target(() -> new Semaphore(1))));
            assertEquals(
                    "not supported: new java.util.concurrent.Semaphore(int)", e.getMessage());
        }
    }

    private static final class FailingCleanUp extends RandomSchedulingStrategy {
        private final boolean atTearDown;

        FailingCleanUp(boolean atTearDown) {
            super(1L, "build/test-results/jmc-report");
            this.atTearDown = atTearDown;
        }

        @Override
        public void resetIteration(int iteration) {
            if (!atTearDown) {
                throw new ExceptionInInitializerError("clean-up");
            }
            super.resetIteration(iteration);
        }

        @Override
        public void teardown(JmcModelCheckerReport report) {
            if (atTearDown) {
                throw new ExceptionInInitializerError("clean-up");
            }
            super.teardown(report);
        }
    }

    /** {@code wait(0)} has no time limit. Random only: trust does not handle a wait. */
    @Test
    void waitWithoutLimitIsAccepted() throws Exception {
        check(
                "random",
                () -> {
                    Object o = new Object();
                    boolean[] done = new boolean[1];
                    Thread t =
                            new Thread(
                                    () -> {
                                        synchronized (o) {
                                            done[0] = true;
                                            o.notify();
                                        }
                                    });
                    t.start();
                    synchronized (o) {
                        while (!done[0]) {
                            o.wait(0);
                        }
                    }
                    t.join();
                });
    }

    /** What they do depends on the garbage collector. */
    @Test
    void referenceQueuesAndCleaners() throws Exception {
        refused(
                "java.lang.ref.ReferenceQueue.remove()",
                () -> new ReferenceQueue<Object>().remove());
        refused(
                "java.lang.ref.ReferenceQueue.remove(long)",
                () -> new ReferenceQueue<Object>().remove(1));
        refused(
                "java.lang.ref.ReferenceQueue.remove()",
                () -> {
                    Callable<Object> remove = new ReferenceQueue<Object>()::remove;
                    remove.call();
                });
        refused(
                "java.lang.ref.ReferenceQueue.poll()",
                () -> new ReferenceQueue<Object>().poll());
        refused(
                "java.lang.ref.Cleaner.register(Object, Runnable)",
                () -> Cleaner.create().register(new Object(), () -> {}));
        refused("java.lang.ref.ReferenceQueue.poll()", () -> new OwnReferenceQueue().poll());
        refused("java.lang.ref.ReferenceQueue.remove()", () -> new OwnReferenceQueue().remove());
        refused(
                "java.lang.ref.ReferenceQueue.remove(long)",
                () -> new OwnReferenceQueue().remove(1));
        accepted(() -> new OwnReferenceQueue());
        accepted(Cleaner::create);
    }

    private static class OwnTimer extends Timer {
        OwnTimer() {
            super(true);
        }
    }

    private static TimerTask task(Runnable body) {
        return new TimerTask() {
            @Override
            public void run() {
                body.run();
            }
        };
    }

    /** A thread of the JDK runs the task. Here main can read 0 or 1. */
    @Test
    void timers() throws Exception {
        refused(
                "java.util.Timer.schedule(TimerTask, long)",
                () -> {
                    Flag flag = new Flag();
                    Timer timer = new Timer(true);
                    timer.schedule(task(() -> flag.set = 1), 0);
                    int seen = flag.set;
                    timer.cancel();
                });
        refused(
                "java.util.Timer.scheduleAtFixedRate(TimerTask, long, long)",
                () -> new Timer(true).scheduleAtFixedRate(task(() -> {}), 60_000, 60_000));
        refused(
                "java.util.Timer.schedule(TimerTask, Date)",
                () -> new OwnTimer().schedule(task(() -> {}), new Date(Long.MAX_VALUE)));
        accepted(() -> new Timer(true).cancel());
    }

    /** Threads of the common pool run the functions. */
    @Test
    void parallelStreams() throws Exception {
        List<Integer> numbers = new ArrayList<>(List.of(1, 2, 3));
        refused(
                "java.util.stream.IntStream.parallel()",
                () -> {
                    Flag flag = new Flag();
                    IntStream.range(0, 2).parallel().forEach(i -> flag.set++);
                });
        refused("java.util.stream.Stream.parallel()", () -> numbers.stream().parallel().count());
        refused("java.util.List.parallelStream()", () -> numbers.parallelStream().count());
        refused(
                "java.util.ArrayList.parallelStream()",
                () -> new ArrayList<>(numbers).parallelStream().count());
        refused(
                "java.util.Collection.parallelStream()",
                () -> {
                    Function<Collection<Integer>, Stream<Integer>> f = Collection::parallelStream;
                    f.apply(numbers).count();
                });
        refused(
                "java.util.stream.StreamSupport.stream(Spliterator, boolean) for a parallel stream",
                () -> StreamSupport.stream(numbers.spliterator(), true).count());
        refused(
                "java.util.Arrays.parallelSetAll(int[], IntUnaryOperator)",
                () -> Arrays.parallelSetAll(new int[2], i -> i));
        refused(
                "java.util.Arrays.parallelPrefix(int[], IntBinaryOperator)",
                () -> Arrays.parallelPrefix(new int[2], Integer::sum));
        refused(
                "java.util.Arrays.parallelSort(Object[], Comparator)",
                () -> Arrays.parallelSort(new Integer[] {2, 1}, Comparator.naturalOrder()));
        accepted(
                () -> {
                    assertEquals(3, StreamSupport.stream(numbers.spliterator(), false).count());
                    assertEquals(6, numbers.stream().mapToInt(i -> i).sum());
                });
        // outside a check it does what the JDK does
        assertEquals(6, numbers.parallelStream().mapToInt(i -> i).sum());
    }

    @Test
    void cleanersWithAThreadOfTheProgram() {
        refused(
                "java.lang.ref.Cleaner.create(ThreadFactory)",
                () -> Cleaner.create(body -> null));
    }

    private static class OwnReferenceQueue extends ReferenceQueue<Object> {}

    /** As the entries of a cache. */
    private static class Entry extends WeakReference<Object> {
        Entry(Object value) {
            super(value);
        }
    }

    private static class ClearsMore extends SoftReference<Object> {
        ClearsMore(Object value) {
            super(value);
        }

        @Override
        public void clear() {
            super.clear();
        }
    }

    /** Whether the other thread sees the object depends on the order, and trust knows no event for it. */
    @Test
    void clearedReferences() throws Exception {
        Object kept = new Object();
        refused(
                "java.lang.ref.WeakReference.clear()",
                () -> {
                    WeakReference<Object> reference = new WeakReference<>(kept);
                    Thread t = new Thread(reference::get);
                    t.start();
                    reference.clear();
                    t.join();
                });
        refused(
                "java.lang.ref.SoftReference.enqueue()",
                () -> new SoftReference<>(kept, new ReferenceQueue<>()).enqueue());
        refused(
                "java.lang.ref.Reference.clear()",
                () -> {
                    Reference<Object> reference = new PhantomReference<>(kept, null);
                    reference.clear();
                });
        refused(
                "java.lang.ref.Reference.clear()",
                () -> {
                    Reference<Object> reference = new WeakReference<>(kept);
                    Runnable clear = reference::clear;
                    clear.run();
                });
        refused("java.lang.ref.WeakReference.clear()", () -> new Entry(kept).clear());
        refused("java.lang.ref.WeakReference.enqueue()", () -> new Entry(kept).enqueue());
        refused("java.lang.ref.SoftReference.clear()", () -> new ClearsMore(kept).clear());
        accepted(
                () -> {
                    assertSame(kept, new WeakReference<>(kept).get());
                    assertSame(kept, new Entry(kept).get());
                });
        // outside a check it does what the JDK does
        Entry entry = new Entry(kept);
        entry.clear();
        assertNull(entry.get());
    }

    @Test
    void locks() {
        refused("java.util.concurrent.locks.LockSupport.park()", () -> LockSupport.park());
        Lock lock = new StampedLock().asReadLock();
        refused("java.util.concurrent.locks.Lock.lock()", () -> lock.lock());
    }

    private static class Pool extends ThreadPoolExecutor {
        Pool() {
            super(1, 1, 0L, TimeUnit.MILLISECONDS, null);
        }
    }

    @Test
    void threadPools() {
        refused(
                "java.util.concurrent.Executors.newCachedThreadPool()",
                () -> Executors.newCachedThreadPool());
        String pool = "new java.util.concurrent.ThreadPoolExecutor(int, int, long, TimeUnit, BlockingQueue)";
        refused(pool, () -> new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, null));
        refused(pool, Pool::new);
    }

    private static class Fields {
        volatile int i;
        volatile long l;
        volatile Object o;
    }

    @Test
    void atomicClassesWithoutAReplacement() {
        String atomic = "java.util.concurrent.atomic.";
        refused("new " + atomic + "AtomicIntegerArray(int)", () -> new AtomicIntegerArray(1));
        refused("new " + atomic + "AtomicLongArray(int)", () -> new AtomicLongArray(1));
        refused(
                "new " + atomic + "AtomicMarkableReference(Object, boolean)",
                () -> new AtomicMarkableReference<>("a", true));
        refused(
                atomic + "AtomicIntegerFieldUpdater.newUpdater(Class, String)",
                () -> AtomicIntegerFieldUpdater.newUpdater(Fields.class, "i"));
        refused(
                atomic + "AtomicLongFieldUpdater.newUpdater(Class, String)",
                () -> AtomicLongFieldUpdater.newUpdater(Fields.class, "l"));
        refused(
                atomic + "AtomicReferenceFieldUpdater.newUpdater(Class, Class, String)",
                () -> AtomicReferenceFieldUpdater.newUpdater(Fields.class, Object.class, "o"));
    }

    /** The recorded run fails without the call; its replay reaches the call in a worker. */
    @Test
    void inAReplay() {
        boolean[] replaying = new boolean[1];
        Program program =
                () -> {
                    if (replaying[0]) {
                        inWorker(() -> new Semaphore(1));
                    }
                    throw new AssertionError("deliberate");
                };
        assertThrows(JmcCheckerException.class, () -> check("random", program));
        replaying[0] = true;
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class, () -> checker("random").replay(target(program)));
        assertEquals("not supported: new java.util.concurrent.Semaphore(int)", e.getMessage());
    }

    /** What JMC models is not refused. */
    @Test
    void modelledCalls() throws Exception {
        accepted(
                () -> {
                    AtomicInteger x = new AtomicInteger(0);
                    ReentrantLock lock = new ReentrantLock();
                    var pool = Executors.newFixedThreadPool(2);
                    var f = pool.submit(x::incrementAndGet);
                    lock.lock();
                    lock.unlock();
                    f.get();
                    pool.shutdown();
                    pool.awaitTermination(1, TimeUnit.SECONDS);
                    assertEquals(1, x.get());
                });
    }
}
