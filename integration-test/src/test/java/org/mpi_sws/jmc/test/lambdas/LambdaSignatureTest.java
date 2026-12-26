package org.mpi_sws.jmc.test.lambdas;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcIgnoreInstrumentation;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;
import org.mpi_sws.jmc.uninstrumented.Library;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.stream.IntStream;

/**
 * Lambdas and method references whose parameters or results have a type that JMC replaces, and that
 * capture no variable of such a type.
 */
public class LambdaSignatureTest {

    private static void same(Object found, Object expected) {
        if (!expected.equals(found)) {
            throw new AssertionError(found + ", expected " + expected);
        }
    }

    /** An interface of the program: its method is rewritten too. */
    private interface Make {
        AtomicLong from(AtomicInteger i, Thread t);
    }

    private record Pair(AtomicInteger left, ReentrantLock right) {}

    private static AtomicLong twice(AtomicInteger i) {
        return new AtomicLong(2L * i.get());
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void atomicResult() throws Exception {
        IntFunction<AtomicLong> make = i -> new AtomicLong(i);
        AtomicLong[] all = IntStream.range(0, 3).mapToObj(make).toArray(AtomicLong[]::new);
        same(all[2].get(), 2L);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void atomicParameter() throws Exception {
        Function<AtomicInteger, Integer> read = i -> i.incrementAndGet();
        same(read.apply(new AtomicInteger(4)), 5);
        Function<AtomicInteger, AtomicLong> twice = LambdaSignatureTest::twice;
        same(twice.apply(new AtomicInteger(4)).get(), 8L);
        Function<AtomicInteger, Integer> method = AtomicInteger::getAndIncrement;
        same(method.apply(new AtomicInteger(4)), 4);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void lock() throws Exception {
        Supplier<ReentrantLock> make = () -> new ReentrantLock();
        Function<ReentrantLock, Boolean> use =
                l -> {
                    l.lock();
                    l.unlock();
                    return true;
                };
        same(use.apply(make.get()), true);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void ownInterface() throws Exception {
        Make make = (i, t) -> new AtomicLong(t == null ? i.get() : 0);
        same(make.from(new AtomicInteger(3), null).get(), 3L);
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void thread() throws Exception {
        AtomicInteger count = new AtomicInteger();
        Function<Runnable, Thread> make = r -> new Thread(r);
        Function<Thread, String> name = t -> t.getName();
        Thread thread = make.apply(() -> count.incrementAndGet());
        thread.start();
        thread.join();
        same(count.get(), 1);
        same(name.apply(new Thread(() -> {}, "x")), "x");
    }

    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void hashMap() throws Exception {
        BiFunction<ConcurrentHashMap<Integer, Integer>, Integer, Integer> get = (m, k) -> m.get(k);
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        map.put(1, 2);
        same(get.apply(map, 1), 2);
    }

    /** An interface of the JDK keeps the signature of its method. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void threadFactory() throws Exception {
        ThreadFactory factory = r -> new Thread(r);
        ExecutorService pool = Executors.newFixedThreadPool(1, factory);
        same(pool.submit(() -> 3).get(), 3);
        pool.shutdown();
    }

    /** Not lambdas, but made by the same instruction: string concatenation and records. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void text() throws Exception {
        AtomicInteger i = new AtomicInteger(3);
        same(("i = " + i + ";").startsWith("i = "), true);
        Pair pair = new Pair(i, new ReentrantLock());
        same(pair.equals(new Pair(i, pair.right())), true);
        same(pair.toString().startsWith("Pair[left="), true);
    }

    /** An interface of the program whose method is declared, and called, by the library. */
    private interface OwnMakesThread extends Library.MakesThread {}

    /** In a package of the agent's scope, but left as it is. */
    @JmcIgnoreInstrumentation
    private interface Ignored {
        Thread make(Runnable r);

        static Object call(Ignored i, Runnable r) {
            return i.make(r);
        }
    }

    private static void runs(Object thread, AtomicInteger count) throws InterruptedException {
        Thread t = (Thread) thread;
        int before = count.get();
        t.start();
        t.join();
        same(count.get(), before + 1);
    }

    /** The interface keeps its types if the agent does not instrument it, whatever its package. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void interfaceThatIsNotInstrumented() throws Exception {
        AtomicInteger count = new AtomicInteger();
        Runnable increment = () -> count.incrementAndGet();
        runs(Library.make(r -> new Thread(r), increment), count);
        runs(Library.make(Thread::new, increment), count);
        OwnMakesThread own = r -> new Thread(r);
        runs(Library.make(own, increment), count);
        runs(Ignored.call(r -> new Thread(r), increment), count);
    }

    /** Lambdas with a marker interface, and with a second signature of the method. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void bridgesAndMarkers() throws Exception {
        AtomicInteger count = new AtomicInteger();
        Runnable increment = () -> count.incrementAndGet();
        Library.MakesBoth both = r -> new Thread(r);
        runs(Library.make(both, increment), count);
        runs(Library.makeAny(both, increment), count);
        Library.MakesBothReversed reversed = r -> new Thread(r);
        runs(Library.make(reversed, increment), count);
        runs(Library.makeAny(reversed, increment), count);
        var serializable = (Library.MakesThread & Serializable) r -> new Thread(r);
        runs(Library.make(serializable, increment), count);
        ThreadFactory factory = (ThreadFactory & Serializable) r -> new Thread(r);
        ExecutorService pool = Executors.newFixedThreadPool(1, factory);
        same(pool.submit(() -> 3).get(), 3);
        pool.shutdown();
        same(factory instanceof Serializable, true);
    }

    /** The parameter is cast to JMC's thread class, which a thread of the library is not. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void interfaceThatTakesAThread() {
        Library.TakesThread name = t -> t.getName();
        same(Library.of(name, new Thread(() -> {}, "x")), "x");
        List<String> seen = new ArrayList<>();
        Thread.UncaughtExceptionHandler handler = (t, e) -> seen.add(t.getName());
        Library.handle(handler, new Thread(() -> {}, "y"));
        same(seen, List.of("y"));
        try {
            Library.of(name, Library.plainThread());
        } catch (ClassCastException e) {
            return;
        }
        throw new AssertionError("a thread of the JDK's class was accepted");
    }

    /** JMC's class does not extend the JDK's, so no object could be passed: refused at the creation. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 20)
    @JmcTrustStrategy
    public void interfaceThatTakesAnAtomic() {
        try {
            Library.TakesAtomic f = i -> i.get();
            throw new AssertionError("created " + (f != null));
        } catch (BootstrapMethodError e) {
            same(e.getCause().getClass().getSimpleName(), "LambdaConversionException");
        }
    }
}
