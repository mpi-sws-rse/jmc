package org.mpi_sws.jmc.test.spark;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.common.collect.ConcurrentHashMultiset;
import org.apache.spark.SparkException;
import org.apache.spark.storage.BlockId;
import org.apache.spark.storage.BlockInfo;
import org.apache.spark.storage.BlockInfoManager;
import org.apache.spark.storage.TestBlockId;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mpi_sws.jmc.checker.JmcCheckerConfiguration;
import org.mpi_sws.jmc.checker.JmcFunctionalTestTarget;
import org.mpi_sws.jmc.checker.JmcModelChecker;
import org.mpi_sws.jmc.checker.JmcModelCheckerReport;
import org.mpi_sws.jmc.checker.exceptions.JmcCheckerException;
import scala.Option;

/**
 * The locks on blocks in Apache Spark, when a block is removed. Spark's class {@code
 * org.apache.spark.storage.BlockInfoManager} lets the tasks of an executor lock the blocks of its storage
 * for reading or writing.
 *
 * <p><b>The race.</b> {@code lockForReading} and {@code lockForWriting} look the block up in a map, and only
 * then take the lock that protects the block's data. If another task removes the block in between, the
 * caller gets a lock on a block that is no longer there, where Spark's documentation promises {@code None}.
 * If the block has been registered again by then, the caller's {@code unlock} acts on the new block. The
 * repaired class looks into the map again once it has the lock.
 *
 * <p><b>Versions.</b> The tests are compiled against Spark 4.3.0. They run twice, with the class that Spark
 * has published and with the repaired one; the class path decides which. All of them pass with the repaired
 * class. With the published one, those in {@code expected-failures.txt} have to fail, each with the text
 * given there.
 *
 * <p>The agent has to instrument this package, {@code org.apache.spark.storage}, and the package {@code
 * util.concurrent} of Guava, whose class Striped makes the locks. Spark's jars can contain a copy of Guava
 * under {@code org.sparkproject.guava}, which the published class then uses, while the repaired one uses
 * Guava itself, {@code com.google.common}. So both have to be instrumented.
 *
 * <p>The threads are the tasks 1 and 2. Main has no task context; Spark treats it as a writer of its own.
 */
public class BlockInfoManagerTest {

    private static final int EXECUTIONS = 1000;
    private static final long FIRST = 1;
    private static final long SECOND = 2;

    /** A manager and one of its blocks, which main registers and holds for writing. */
    private static class Blocks {
        private final BlockInfoManager manager;
        private final BlockId block;

        Blocks() {
            initialise();
            manager = new BlockInfoManager(false);
            block = new TestBlockId("block");
            // There is no block yet. The call makes the manager's logger, which the threads would share.
            check(lock(false) == null, "a new manager has a block");
            manager.registerTask(FIRST);
            manager.registerTask(SECOND);
        }

        private Blocks(BlockInfoManager manager, BlockId block) {
            this.manager = manager;
            this.block = block;
        }

        /** Another block of the same manager. */
        Blocks other(BlockId block) {
            return new Blocks(manager, block);
        }

        /**
         * Initialises the instrumented classes that have a static initialiser before anything else, since
         * only the first execution of a JVM would do it at their first use.
         */
        private static void initialise() {
            try {
                Class.forName("org.apache.spark.storage.BlockInfo$");
                Class.forName("com.google.common.util.concurrent.Striped");
            } catch (ClassNotFoundException e) {
                throw new IllegalStateException(e);
            }
            try {
                // Spark's copy of Guava, which the published class can use instead.
                Class.forName("org.sparkproject.guava.util.concurrent.Striped");
            } catch (ClassNotFoundException e) {
                // There is no copy, so the manager uses the class above.
                return;
            }
        }

        private static BlockInfo orNull(Option<BlockInfo> info) {
            return info.isEmpty() ? null : info.get();
        }

        /** Registers the block. The manager only stores the storage level and the class tag, here null. */
        BlockInfo register() {
            BlockInfo info = new BlockInfo(null, null, false);
            check(register(info), "the block exists already");
            return info;
        }

        boolean register(BlockInfo info) {
            return manager.lockNewBlockForWriting(block, info, true);
        }

        /** Takes the block for reading or writing, and waits if necessary; null if there is none. */
        BlockInfo lock(boolean write) {
            return lock(write, true);
        }

        /** The same, but without {@code blocking} the call does not wait: null if the block is not free. */
        BlockInfo lock(boolean write, boolean blocking) {
            return orNull(
                    write
                            ? manager.lockForWriting(block, blocking)
                            : manager.lockForReading(block, blocking));
        }

        void unlock() {
            manager.unlock(block, Option.empty());
        }

        void remove() {
            manager.removeBlock(block);
        }

        /** What Spark calls when the task has ended. It covers all blocks of the manager. */
        void releaseAll(long task) {
            manager.releaseAllLocksForTask(task);
        }

        /** The block is registered with this information, and nobody holds a lock on it. */
        void checkFree(BlockInfo info) {
            checkNoLock(FIRST);
            checkNoLock(SECOND);
            check(orNull(manager.lockForWriting(block, false)) == info, "the block is not free");
            unlock();
        }

        void checkNoLock(long task) {
            check(manager.getTaskLockCount(task) == 0, "task " + task + " still has a lock");
        }
    }

    /** What a thread saw. Main reads it after the join. */
    private static class Seen {
        private BlockInfo info;
        private int ticket = -1;
        private boolean registered;
        private boolean ended;
    }

    /** Used by a task only while it holds the block for writing. */
    private static class Counter {
        private int value;
    }

    private static void check(boolean condition, String text) {
        if (!condition) {
            throw new AssertionError(text);
        }
    }

    private static Thread start(long task, Runnable body) {
        Thread thread =
                new Thread(
                        () -> {
                            OnlyTaskId.enter(task);
                            body.run();
                        });
        thread.start();
        return thread;
    }

    private static void join(Thread thread) {
        try {
            thread.join();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Main removes the block while task 2 asks for a lock. Main holds the block for writing until it is
     * removed. So there is no time at which task 2 can get it, and its call has to return nothing.
     */
    private static void remove(boolean write, boolean blocking) {
        Blocks blocks = new Blocks();
        blocks.register();
        Seen seen = new Seen();
        Thread asks =
                start(
                        SECOND,
                        () -> {
                            seen.info = blocks.lock(write, blocking);
                            seen.ended = true;
                        });
        blocks.remove();
        join(asks);
        check(seen.ended, "task 2 did not finish");
        check(seen.info == null, "task 2 has a lock on a removed block");
        blocks.checkNoLock(SECOND);
    }

    /**
     * Main removes the block and registers it again, while task 2 asks for a lock and gives it up. Task 2 may
     * get nothing or the new block. With the old one its unlock would take away the lock of main.
     */
    private static void removeAndRegister(boolean write) {
        Blocks blocks = new Blocks();
        final BlockInfo old = blocks.register();
        Seen seen = new Seen();
        Thread asks =
                start(
                        SECOND,
                        () -> {
                            BlockInfo info = blocks.lock(write);
                            seen.info = info;
                            if (info != null) {
                                blocks.unlock();
                            }
                            seen.ended = true;
                        });
        blocks.remove();
        final BlockInfo info = blocks.register();
        blocks.unlock();
        join(asks);
        check(seen.info != old, "task 2 has a lock on a removed block");
        check(seen.info == null || seen.info == info, "task 2 has a lock on an unknown block");
        check(seen.ended, "task 2 did not finish");
        blocks.checkFree(info);
    }

    /** Goes on after an exception of Spark, as the end of a failed task does. All others are thrown on. */
    private static void ignoreSparkException(Runnable call) {
        try {
            call.run();
        } catch (Exception e) {
            // Spark's methods do not declare it, so it cannot be caught by its name.
            if (!(e instanceof SparkException)) {
                throw e;
            }
        }
    }

    /**
     * Two ids. A task that has read locks on both gives them up in the order of a multiset, which depends on
     * the hashes of the ids. In the order of this one the first id has the prefix {@code first}.
     */
    private static BlockId[] inThisOrder(String first, String second) {
        for (int i = 0; i < 10; i++) {
            for (int j = 0; j < 10; j++) {
                BlockId a = new TestBlockId(first + i);
                BlockId b = new TestBlockId(second + j);
                // Both ways of filling it, in case the two are in the same bucket.
                if (firstOf(a, b).equals(a) && firstOf(b, a).equals(a)) {
                    return new BlockId[] {a, b};
                }
            }
        }
        throw new IllegalStateException("no two ids have this order");
    }

    private static BlockId firstOf(BlockId a, BlockId b) {
        ConcurrentHashMultiset<BlockId> blocks = ConcurrentHashMultiset.create();
        blocks.add(a);
        blocks.add(b);
        return blocks.entrySet().iterator().next().getElement();
    }

    /**
     * Task 2 has a read lock on a block that is kept, asks for a block that main removes, and ends. If it has
     * a lock on the removed block, giving it up throws, and so does the release of all locks at the end of the
     * task. The kept block has to be free afterwards.
     */
    private static void endTask(boolean write, boolean keptFirst) {
        Blocks blocks = new Blocks();
        BlockId[] ids =
                keptFirst ? inThisOrder("kept", "removed") : inThisOrder("removed", "kept");
        final Blocks kept = blocks.other(ids[keptFirst ? 0 : 1]);
        final Blocks removed = blocks.other(ids[keptFirst ? 1 : 0]);
        kept.register();
        kept.unlock();
        removed.register();
        Seen seen = new Seen();
        Thread task =
                start(
                        SECOND,
                        () -> {
                            seen.info = kept.lock(false);
                            if (removed.lock(write) != null) {
                                ignoreSparkException(removed::unlock);
                            }
                            ignoreSparkException(() -> blocks.releaseAll(SECOND));
                            seen.ended = true;
                        });
        removed.remove();
        join(task);
        check(seen.ended, "task 2 did not finish");
        check(seen.info != null, "task 2 got no lock on " + kept.block);
        check(kept.lock(true, false) != null, "task 2 has ended and " + kept.block + " is still locked");
    }

    private static void write(Blocks blocks, Counter counter, Seen seen) {
        seen.info = blocks.lock(true);
        seen.ticket = counter.value;
        counter.value = seen.ticket + 1;
        blocks.unlock();
        seen.ended = true;
    }

    /** Two writers can wait for main. Both get the block, one after the other. */
    private static void writers() {
        Blocks blocks = new Blocks();
        final BlockInfo info = blocks.register();
        Counter counter = new Counter();
        Seen seen1 = new Seen();
        Seen seen2 = new Seen();
        final Thread t1 = start(FIRST, () -> write(blocks, counter, seen1));
        final Thread t2 = start(SECOND, () -> write(blocks, counter, seen2));
        blocks.unlock();
        join(t1);
        join(t2);
        check(seen1.ended && seen2.ended, "a task did not finish");
        check(seen1.info == info && seen2.info == info, "a task got no lock");
        check(seen1.ticket + seen2.ticket == 1, "two tasks held the block for writing at once");
        blocks.checkFree(info);
    }

    /** Main removes the block while task 2 registers it. Task 2 cannot succeed before, but must afterwards. */
    private static void registerAgain() {
        Blocks blocks = new Blocks();
        blocks.register();
        final BlockInfo info = new BlockInfo(null, null, false);
        Seen seen = new Seen();
        Thread registers =
                start(
                        SECOND,
                        () -> {
                            seen.registered = blocks.register(info);
                            blocks.unlock();
                            seen.ended = true;
                        });
        blocks.remove();
        join(registers);
        check(seen.ended, "task 2 did not finish");
        check(seen.registered, "task 2 has not registered the block");
        blocks.checkFree(info);
    }

    /**
     * Checks a program. A thread that waits for ever is no failure for JMC, only a blocked execution, so the
     * report has to have none.
     *
     * @param orders the number of executions that trust needs for all orders of the threads. With the
     *     published class a program that shows the race fails before this number is compared.
     */
    private static void explore(String strategy, int orders, Runnable program) throws JmcCheckerException {
        JmcModelCheckerReport report =
                new JmcModelChecker(
                                new JmcCheckerConfiguration.Builder()
                                        .strategyType(strategy)
                                        .numIterations(EXECUTIONS)
                                        .seed(1L)
                                        .reportPath("build/test-results/block-info-manager")
                                        .build())
                        .check(new JmcFunctionalTestTarget("block-info-manager", program::run));
        assertEquals(0, report.getBlockedIterations(), "executions in which a thread waits for ever");
        if (strategy.equals("trust")) {
            assertNull(report.getIncomplete(), "trust did not come to its end");
            assertEquals(orders, report.getTotalIterations(), "executions of trust");
        } else {
            assertTrue(report.getTotalIterations() > 1, "only one order was explored");
        }
    }

    /**
     * Whether the class on the class path gives a lock on a removed block. Any other failure of the check,
     * such as a refusal by JMC, is thrown on.
     */
    private static boolean hasRace() throws JmcCheckerException {
        try {
            explore("trust", 3, () -> remove(false, true));
            return false;
        } catch (JmcCheckerException e) {
            for (Throwable cause = e; cause != null; cause = cause.getCause()) {
                String text = cause.getMessage();
                if (text != null && text.contains("has a lock on a removed block")) {
                    return true;
                }
            }
            throw e;
        }
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aReaderOfARemovedBlockGetsNothing(String strategy) throws JmcCheckerException {
        explore(strategy, 3, () -> remove(false, true));
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aWriterOfARemovedBlockGetsNothing(String strategy) throws JmcCheckerException {
        explore(strategy, 3, () -> remove(true, true));
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aReaderThatDoesNotWaitGetsNothing(String strategy) throws JmcCheckerException {
        explore(strategy, 3, () -> remove(false, false));
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aWriterThatDoesNotWaitGetsNothing(String strategy) throws JmcCheckerException {
        explore(strategy, 3, () -> remove(true, false));
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aReaderDoesNotHoldTheOldBlock(String strategy) throws JmcCheckerException {
        explore(strategy, 15, () -> removeAndRegister(false));
    }

    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aWriterDoesNotHoldTheOldBlock(String strategy) throws JmcCheckerException {
        explore(strategy, 15, () -> removeAndRegister(true));
    }

    /**
     * The removed block comes first when the task ends, so an exception there hides the kept block.
     *
     * <p>Not with random: in most seeds it does not find the failure within 1,000 executions.
     */
    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"pct", "trust"})
    public void aTaskWithAnOldReadLockGivesUpItsLocks(String strategy) throws JmcCheckerException {
        explore(strategy, 8, () -> endTask(false, false));
    }

    /**
     * The kept block comes first and is free before the exception: right even with an old lock. So this test
     * passes with both classes. The repaired one looks into the map once more, so it has more orders.
     */
    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aTaskWithAnOldReadLockGivesUpItsLocksInTheOtherOrder(String strategy)
            throws JmcCheckerException {
        int orders = strategy.equals("trust") && hasRace() ? 6 : 8;
        explore(strategy, orders, () -> endTask(false, true));
    }

    /**
     * All write locks come before the read locks, so here the order of the two blocks does not matter.
     *
     * <p>Not with random: in most seeds it does not find the failure within 1,000 executions.
     */
    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"pct", "trust"})
    public void aTaskWithAnOldWriteLockGivesUpItsLocks(String strategy) throws JmcCheckerException {
        explore(strategy, 8, () -> endTask(true, true));
    }

    /**
     * Nobody waits for main: 4 orders. One of the two waits: 2 times 7. Both wait: 2 times 14. A woken
     * thread first returns from its wait and then takes the lock again to look, and others can come between.
     */
    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void twoWritersWait(String strategy) throws JmcCheckerException {
        explore(strategy, 46, BlockInfoManagerTest::writers);
    }

    /** Task 2 comes before the removal and waits, or after it. */
    @ParameterizedTest(name = "{displayName} {0}")
    @ValueSource(strings = {"random", "pct", "trust"})
    public void aTaskRegistersARemovedBlockAgain(String strategy) throws JmcCheckerException {
        explore(strategy, 2, BlockInfoManagerTest::registerAgain);
    }
}
