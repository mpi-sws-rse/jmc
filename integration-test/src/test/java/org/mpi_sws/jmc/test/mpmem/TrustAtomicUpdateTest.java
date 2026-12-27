package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/** With the agent option {@code readValues}, trust explores the orders of atomic updates. */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class TrustAtomicUpdateTest {

    /** An update by main and by another thread: each of them can be the first. */
    private static Supplier<Object> update(String type) {
        switch (type) {
            case "increment":
                AtomicInteger number = new AtomicInteger();
                return number::incrementAndGet;
            case "add":
                AtomicLong sum = new AtomicLong();
                return () -> sum.getAndAdd(2);
            case "compareAndSet":
                AtomicInteger cell = new AtomicInteger();
                return () -> cell.compareAndSet(0, 1);
            case "boolean":
                AtomicBoolean flag = new AtomicBoolean();
                return () -> flag.compareAndSet(false, true);
            default:
                AtomicReference<String> reference = new AtomicReference<>("none");
                return () -> reference.getAndSet("some");
        }
    }

    @ParameterizedTest
    @CsvSource({
        "increment, FIFO", "increment, LIFO", "increment, RANDOM", "add, FIFO", "add, LIFO",
        "compareAndSet, FIFO", "compareAndSet, LIFO", "boolean, FIFO", "boolean, LIFO",
        "reference, FIFO", "reference, LIFO"
    })
    void eachUpdateCanBeTheFirst(String type, SchedulingPolicy policy) throws Exception {
        assertEquals("true", System.getProperty("jmc.agent.readValues"));
        Set<String> seen = new TreeSet<>();
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(1000)
                                .seed(1L)
                                .reportPath("build/test-results/trust-atomic-update")
                                .build())
                .check(
                        new JmcFunctionalTestTarget(
                                "update",
                                () -> {
                                    Supplier<Object> update = update(type);
                                    Thread other = new Thread(update::get);
                                    other.start();
                                    seen.add(String.valueOf(update.get()));
                                    try {
                                        other.join();
                                    } catch (InterruptedException e) {
                                        throw new IllegalStateException(e);
                                    }
                                }));
        assertEquals(2, seen.size(), seen.toString());
    }
}
