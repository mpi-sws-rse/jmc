package org.mpi_sws.jmc.test.atomic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;
import org.mpi_sws.jmc.annotations.JmcExpectExecutions;
import org.mpi_sws.jmc.annotations.strategies.JmcTrustStrategy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Atomic methods that take a function, {@code compareAndExchange} and {@code getAndSet}, under
 * trust. The expected numbers of executions are counted by hand.
 *
 * <p>Two concurrent updates by a function: 2 choices of the thread whose update comes first. The
 * other thread's first read sees that update and succeeds, or misses it and tries once more.
 */
public class AtomicMethodsTest {

    private static void both(Runnable first, Runnable second) throws InterruptedException {
        Thread a = new Thread(first);
        Thread b = new Thread(second);
        a.start();
        b.start();
        a.join();
        b.join();
    }

    /** Each of the two results belongs to one of the two orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void integerGetAndUpdate() throws InterruptedException {
        AtomicInteger x = new AtomicInteger(0);
        int[] r = new int[2];
        both(() -> r[0] = x.getAndUpdate(v -> v + 1), () -> r[1] = x.updateAndGet(v -> v + 1));
        assertEquals(2, x.get());
        assertTrue(r[0] == 0 && r[1] == 2 || r[0] == 1 && r[1] == 1);
    }

    /** A sum and a product: the value at the end shows the order. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void longAccumulate() throws InterruptedException {
        AtomicLong x = new AtomicLong(1);
        long[] r = new long[2];
        both(
                () -> r[0] = x.getAndAccumulate(2, Long::sum),
                () -> r[1] = x.accumulateAndGet(3, (v, y) -> v * y));
        assertTrue(
                r[0] == 1 && r[1] == 9 && x.get() == 9 || r[0] == 3 && r[1] == 3 && x.get() == 5);
    }

    /** Two updates that append a letter: no letter is lost. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(4)
    public void referenceUpdate() throws InterruptedException {
        AtomicReference<String> x = new AtomicReference<>("");
        both(() -> x.getAndUpdate(v -> v + "a"), () -> x.accumulateAndGet("b", String::concat));
        assertTrue(x.get().equals("ab") || x.get().equals("ba"));
    }

    /** The function may read another atomic object; a writer of that object is not blocked. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void functionReadsAnotherAtomic() throws InterruptedException {
        AtomicInteger x = new AtomicInteger(0);
        AtomicInteger y = new AtomicInteger(0);
        both(() -> x.getAndUpdate(v -> v + 1 + y.get()), () -> y.set(1));
        assertTrue(x.get() == 1 || x.get() == 2);
    }

    /** No two calls of the function in a row have the same argument. */
    private static void differ(List<?> arguments) {
        for (int i = 1; i < arguments.size(); i++) {
            assertTrue(!arguments.get(i).equals(arguments.get(i - 1)), arguments.toString());
        }
    }

    /**
     * The other thread changes the value and changes it back, so the function must not run again if
     * the update misses only the value in between. With g and u for the read and the update of the
     * one thread, 1 and 2 for the writes of the other, a prime for a further attempt and g before
     * 1: u before 1; u after 2; u between, then g' u' both between, or g' between and u' after 2
     * followed by a third attempt, or g' after 2. That is 5. With g between: u between, or u after
     * 2 and a second attempt. With g after 2: one. Together 8.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void valueChangedBackGetAndUpdate() throws InterruptedException {
        AtomicInteger x = new AtomicInteger(0);
        List<Object> arguments = new ArrayList<>();
        both(
                () -> x.getAndUpdate(v -> note(arguments, v) + 10),
                () -> {
                    x.set(1);
                    x.set(0);
                });
        differ(arguments);
    }

    /** The same for getAndAccumulate. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void valueChangedBackGetAndAccumulate() throws InterruptedException {
        AtomicInteger x = new AtomicInteger(0);
        List<Object> arguments = new ArrayList<>();
        both(
                () -> x.getAndAccumulate(10, (v, y) -> note(arguments, v) + y),
                () -> {
                    x.set(1);
                    x.set(0);
                });
        differ(arguments);
    }

    /** The same for accumulateAndGet, on a long. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void valueChangedBackAccumulateAndGet() throws InterruptedException {
        AtomicLong x = new AtomicLong(0);
        List<Object> arguments = new ArrayList<>();
        both(
                () -> x.accumulateAndGet(10, (v, y) -> note(arguments, v) + y),
                () -> {
                    x.set(1);
                    x.set(0);
                });
        differ(arguments);
    }

    /** The same for updateAndGet, on a reference. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(8)
    public void valueChangedBackUpdateAndGet() throws InterruptedException {
        AtomicReference<String> x = new AtomicReference<>("a");
        List<Object> arguments = new ArrayList<>();
        both(
                () -> x.updateAndGet(v -> note(arguments, v) + "c"),
                () -> {
                    x.set("b");
                    x.set("a");
                });
        differ(arguments);
    }

    private static <T> T note(List<Object> arguments, T value) {
        arguments.add(value);
        return value;
    }

    /** One of the two succeeds: 2 orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void compareAndExchange() throws InterruptedException {
        AtomicInteger x = new AtomicInteger(0);
        int[] r = new int[2];
        both(() -> r[0] = x.compareAndExchange(0, 1), () -> r[1] = x.compareAndExchange(0, 2));
        assertTrue(
                r[0] == 0 && r[1] == 1 && x.get() == 1 || r[0] == 2 && r[1] == 0 && x.get() == 2);
    }

    /** One of the two sees false: 2 orders. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(2)
    public void booleanGetAndSet() throws InterruptedException {
        AtomicBoolean x = new AtomicBoolean(false);
        boolean[] r = new boolean[2];
        both(() -> r[0] = x.getAndSet(true), () -> r[1] = x.getAndSet(true));
        assertTrue(r[0] != r[1] && x.get());
    }

    /** The results in one thread. */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 1000)
    @JmcTrustStrategy
    @JmcExpectExecutions(1)
    public void oneThread() {
        AtomicInteger i = new AtomicInteger(5);
        assertEquals(5, i.compareAndExchange(4, 9));
        assertEquals(5, i.getAndAccumulate(2, (v, y) -> v - y));
        assertEquals(7, i.accumulateAndGet(4, Integer::sum));
        assertEquals(7, i.intValue());
        assertEquals(7.0f, i.floatValue());
        assertEquals(7L, i.longValue());
        assertEquals(7.0, i.doubleValue());
        AtomicLong l = new AtomicLong(1L << 32);
        assertEquals(1L << 32, l.compareAndExchange(1L << 32, 3));
        assertEquals(3, l.getAndUpdate(v -> v + (1L << 32)));
        assertEquals(3, l.intValue());
        assertEquals(4, l.updateAndGet(v -> 4));
        AtomicBoolean b = new AtomicBoolean(true);
        assertTrue(b.compareAndExchange(false, false) && b.compareAndExchange(true, false));
        assertTrue(!b.get());
        Object o = new Object();
        AtomicReference<Object> r = new AtomicReference<>();
        assertEquals(null, r.compareAndExchange(null, o));
        assertEquals(o, r.updateAndGet(v -> v));
        assertEquals(o, r.getAndAccumulate(null, (v, y) -> y));
        assertEquals(null, r.get());
    }
}
