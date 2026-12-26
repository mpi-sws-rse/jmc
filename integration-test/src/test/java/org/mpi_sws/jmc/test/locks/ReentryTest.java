package org.mpi_sws.jmc.test.locks;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.concurrent.locks.ReentrantLock;

/**
 * A thread that holds a monitor or a lock can take it again, and another thread stays outside until the last release.
 * The threads can change turns at each step of the counter, so also between an inner release and the last one.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ReentryTest {

    /** Counts the entries of two threads; the methods and blocks take the monitor of the object. */
    static class Counter {
        private int value;

        /** Another thread that is inside as well loses one of the two additions, or is seen between them. */
        private void step() {
            int before = value;
            value = before + 1;
            if (value != before + 1) {
                throw new AssertionError("two threads inside");
            }
        }

        synchronized void inner() {
            step();
        }

        synchronized void methodInMethod() {
            step();
            inner();
            step();
        }

        void blockInBlock() {
            synchronized (this) {
                step();
                synchronized (this) {
                    step();
                }
                step();
            }
        }

        void methodInBlock() {
            synchronized (this) {
                step();
                inner();
                step();
            }
        }

        synchronized void blockInMethod() {
            step();
            synchronized (this) {
                step();
            }
            step();
        }

        void use(String shape) {
            switch (shape) {
                case "method in method" -> methodInMethod();
                case "block in block" -> blockInBlock();
                case "method in block" -> methodInBlock();
                default -> blockInMethod();
            }
        }

        synchronized int value() {
            return value;
        }
    }

    private static void bothUse(String strategy, String shape) throws Exception {
        assertEquals(
                0,
                MonitorRulesTest.run(
                                strategy,
                                () -> {
                                    Counter counter = new Counter();
                                    MonitorRulesTest.both(() -> counter.use(shape), () -> counter.use(shape));
                                    if (counter.value() != 6) {
                                        throw new AssertionError("lost a step: " + counter.value());
                                    }
                                })
                        .getBlockedIterations(),
                "blocked executions");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aSynchronizedMethodCallsAnother(String strategy) throws Exception {
        bothUse(strategy, "method in method");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aBlockInABlock(String strategy) throws Exception {
        bothUse(strategy, "block in block");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aSynchronizedMethodInABlock(String strategy) throws Exception {
        bothUse(strategy, "method in block");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aBlockInASynchronizedMethod(String strategy) throws Exception {
        bothUse(strategy, "block in method");
    }

    @ParameterizedTest
    @ValueSource(strings = {"random", "pct", "fair-pct", "trust"})
    void aLockTakenTwiceIsHeldUntilTheSecondUnlock(String strategy) throws Exception {
        assertEquals(
                0,
                MonitorRulesTest.run(
                                strategy,
                                () -> {
                                    Counter counter = new Counter();
                                    ReentrantLock lock = new ReentrantLock();
                                    Runnable use =
                                            () -> {
                                                lock.lock();
                                                lock.lock();
                                                counter.step();
                                                lock.unlock();
                                                counter.step();
                                                counter.step();
                                                lock.unlock();
                                            };
                                    MonitorRulesTest.both(use, use);
                                    if (counter.value() != 6) {
                                        throw new AssertionError("lost a step: " + counter.value());
                                    }
                                })
                        .getBlockedIterations(),
                "blocked executions");
    }
}
