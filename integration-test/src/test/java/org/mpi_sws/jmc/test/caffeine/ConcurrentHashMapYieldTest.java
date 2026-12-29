package org.mpi_sws.jmc.test.caffeine;

import org.mpi_sws.jmc.annotations.JmcCheck;
import org.mpi_sws.jmc.annotations.JmcCheckConfiguration;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Functions that run inside a {@link ConcurrentHashMap} and make steps the strategy sees, as Caffeine
 * does when it calls a weigher inside {@code compute}. The JDK's map holds a monitor meanwhile, for
 * which JMC does not know that another thread waits; JMC's map holds a lock of JMC.
 */
public class ConcurrentHashMapYieldTest {

    /**
     * Two threads both call compute() on the same key.
     * Inside the compute function, we access an instrumented field (which triggers a yield).
     * The other thread has to wait until the function has ended.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random")
    public void testComputeOnSameKey() throws Exception {
        ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
        map.put("key", 0);

        // Shared mutable state accessed inside compute — triggers instrumented field access
        AtomicInteger sharedCounter = new AtomicInteger(0);

        Thread t1 = new Thread(() -> {
            map.compute("key", (k, v) -> {
                // This field read is instrumented and yields.
                // The map's lock is held here.
                int current = sharedCounter.get();
                return (v == null ? 0 : v) + 1;
            });
        });

        Thread t2 = new Thread(() -> {
            map.compute("key", (k, v) -> {
                int current = sharedCounter.get();
                return (v == null ? 0 : v) + 1;
            });
        });

        t1.start();
        t2.start();
        t1.join();
        t2.join();

        // Both computes should have completed; final value should be 2
        assertEquals(2, map.get("key").intValue(),
                "Both compute operations should have completed");
    }

    /**
     * One thread calls computeIfAbsent, another calls get on the same key.
     * computeIfAbsent holds the JDK bin lock while the mapping function runs.
     * A get meanwhile does not wait and finds nothing.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random")
    public void testComputeIfAbsentVsGet() throws Exception {
        ConcurrentHashMap<String, Integer> map = new ConcurrentHashMap<>();
        AtomicInteger result = new AtomicInteger(-1);

        // Shared field to force instrumented access inside the lambda
        AtomicInteger expensiveComputation = new AtomicInteger(42);

        Thread t1 = new Thread(() -> {
            map.computeIfAbsent("key", k -> {
                // Instrumented field access here triggers yield
                return expensiveComputation.get();
            });
        });

        Thread t2 = new Thread(() -> {
            Integer val = map.get("key");
            if (val != null) {
                result.set(val);
            }
        });

        t1.start();
        t2.start();
        t1.join();
        t2.join();

        // The key must exist after both threads complete
        assertNotNull(map.get("key"), "Key must be present after computeIfAbsent");
        assertEquals(42, map.get("key").intValue());
    }

    /**
     * Simpler variant: compute() with a plain field access inside (not atomic).
     * This is more realistic for Caffeine which accesses weigher results,
     * node fields, etc. inside compute lambdas.
     */
    @JmcCheck
    @JmcCheckConfiguration(numIterations = 200, strategy = "random")
    public void testComputeWithPlainFieldAccess() throws Exception {
        ConcurrentHashMap<Integer, Integer> map = new ConcurrentHashMap<>();
        for (int i = 0; i < 5; i++) {
            map.put(i, 0);
        }

        // Plain field (not atomic) — GETFIELD instrumentation will yield
        int[] weights = new int[]{1, 2, 3, 4, 5};

        Thread t1 = new Thread(() -> {
            map.compute(0, (k, v) -> {
                // Reading weights[0] triggers GETFIELD on the array ref + AALOAD
                return v + weights[0];
            });
        });

        Thread t2 = new Thread(() -> {
            map.compute(0, (k, v) -> {
                return v + weights[1];
            });
        });

        t1.start();
        t2.start();
        t1.join();
        t2.join();

        // Both computes ran on key 0, result should be weights[0] + weights[1] = 3
        int finalVal = map.get(0);
        assertEquals(3, finalVal,
                "Both compute ops should apply: 0 + 1 + 2 = 3");
    }
}
