package org.mpi_sws.jmc.test.mpmem;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import org.mpi_sws.jmc.strategies.trust.TrustStrategy.SchedulingPolicy;

/**
 * With the agent option {@code readValues}, a read of an element of an array of objects gives the
 * value that the element had at the event of the read, not one that another thread stores after it.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ArrayElementReadTest {

    static final class Holder {
        String[] shared;
    }

    /** The other thread shows the array first and fills it then: main can find it empty. */
    private static void readWhileTheOtherThreadFills() {
        Holder holder = new Holder();
        Thread filler =
                new Thread(
                        () -> {
                            holder.shared = new String[1];
                            holder.shared[0] = "x";
                        });
        filler.start();
        String[] seen = holder.shared;
        if (seen != null && seen[0] == null) {
            throw new AssertionError("empty");
        }
        join(filler);
    }

    /** The read must not undo a store of the other thread. */
    private static void readAndLookAgain() {
        String[] array = {"before"};
        Thread writer = new Thread(() -> array[0] = "after");
        writer.start();
        String first = array[0];
        join(writer);
        String last = array[0];
        if (first == null || !"after".equals(last)) {
            throw new AssertionError(first + ", " + last);
        }
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void check(SchedulingPolicy policy, long seed, Runnable program) throws Exception {
        assertEquals("true", System.getProperty("jmc.agent.readValues"));
        new JmcModelChecker(
                        new JmcCheckerConfiguration.Builder()
                                .strategyType("trust")
                                .schedulingPolicy(policy)
                                .numIterations(100)
                                .seed(seed)
                                .reportPath("build/test-results/array-element-read")
                                .build())
                .check(new JmcFunctionalTestTarget("array", program::run));
    }

    @ParameterizedTest
    @CsvSource({"FIFO, 1", "LIFO, 1", "RANDOM, 1", "RANDOM, 2", "RANDOM, 3"})
    void trustFindsTheEmptyArray(SchedulingPolicy policy, long seed) {
        JmcCheckerException e =
                assertThrows(
                        JmcCheckerException.class,
                        () -> check(policy, seed, ArrayElementReadTest::readWhileTheOtherThreadFills));
        assertEquals(true, e.getMessage().contains("empty"), e.getMessage());
    }

    @ParameterizedTest
    @CsvSource({"FIFO, 1", "LIFO, 1", "RANDOM, 1", "RANDOM, 2", "RANDOM, 3"})
    void theStoreOfTheOtherThreadStays(SchedulingPolicy policy, long seed) throws Exception {
        check(policy, seed, ArrayElementReadTest::readAndLookAgain);
    }
}
